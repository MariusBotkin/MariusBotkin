package com.atakmap.android.pluginmeshtastic

import android.content.Context
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.atakmap.android.pluginmeshtastic.meshtastic.AtakMeshtasticBridge
import com.atakmap.android.pluginmeshtastic.meshtastic.ChatText
import com.atakmap.android.pluginmeshtastic.meshtastic.MeshNodes
import com.atakmap.android.pluginmeshtastic.meshtastic.MeshtasticBleScanner
import com.atakmap.android.pluginmeshtastic.meshtastic.NodeText
import com.atakmap.android.pluginmeshtastic.meshtastic.RadioOptions
import com.atakmap.android.pluginmeshtastic.meshtastic.RadioPace
import com.atakmap.android.pluginmeshtastic.meshtastic.RadioText
import java.util.Locale

/** The Radio tab: find one's radio, then see how it is doing. */
class RadioPane(private val ui: PaneViews, atak: Context, private val bridge: AtakMeshtasticBridge) : Page {
    private val scanner = MeshtasticBleScanner(atak)
    private val search = Search()
    private val state = State()
    override val view: View = FrameLayout(ui.context).apply {
        addView(search.view)
        addView(state.view)
    }

    override fun setShown(shown: Boolean) {
        if (shown) refresh() else scanner.stopScan()
    }

    /** The plugin stops. */
    fun stop() = scanner.stopScan()

    override fun refresh() {
        val linked = bridge.isLinked()
        search.view.show(!linked)
        state.view.show(linked)
        if (linked) state.draw() else search.draw()
    }

    // ---- Finding one ----------------------------------------------------------------

    private inner class Search {
        private val page = ui.column()
        val view = ui.scroll(page)
        private val trying = ui.line()
        private val tryingName = ui.label("", 15f, PaneViews.TEXT, true)
        private val tryingHelp = ui.label("", 12.5f, PaneViews.DIM)
        private val scan = ui.primary("") { if (scanner.scanningState.value) scanner.stopScan() else start(); refresh() }
        private val note = ui.label("", 13f, PaneViews.DIM)
        private val radios = ui.column()
        private val others = ui.column()
        private val rows = HashMap<String, Row>()
        private var asked = false

        init {
            trying.background = ui.ruled(PaneViews.STRONG_RULE)
            trying.setPadding(ui.dp(PaneViews.SIDE), ui.dp(10), ui.dp(PaneViews.SIDE), ui.dp(11))
            val words = ui.column()
            words.addView(tryingName, ui.across())
            words.addView(tryingHelp, ui.across().apply { topMargin = ui.dp(2) })
            trying.addView(words, ui.share(1f))
            trying.addView(ui.secondary("Arrêter") { bridge.disconnect(); refresh() }, ui.wrap().apply { leftMargin = ui.dp(12) })
            page.addView(trying, ui.across())
            val choice = ui.column()
            choice.setPadding(ui.dp(PaneViews.SIDE), ui.dp(14), ui.dp(PaneViews.SIDE), ui.dp(14))
            ui.buttons(choice, scan to 1.3f, ui.secondary("Câble USB") { connectUsb() } to 1f)
            page.addView(choice, ui.across())
            note.background = ui.ruled()
            note.setPadding(ui.dp(PaneViews.SIDE), 0, ui.dp(PaneViews.SIDE), ui.dp(12))
            page.addView(note, ui.across())
            page.addView(radios, ui.across())
            page.addView(others, ui.across())
        }

        private fun start() {
            if (!scanner.hasRequiredPermissions()) {
                ui.inform("Autorisation nécessaire", "Pour trouver les radios, ATAK a besoin de l'autorisation Bluetooth " +
                    "(Appareils à proximité). Donne-la dans les paramètres Android d'ATAK.")
                return
            }
            asked = true
            rows.clear()
            radios.removeAllViews()
            others.removeAllViews()
            scanner.startScan()
        }

        fun draw() {
            trying.show(bridge.expectsRadio())
            tryingName.say(if (bridge.usesUsb()) "Connexion par le câble USB…" else "Connexion à ${bridge.radioName() ?: "ta radio"}…")
            tryingHelp.say(if (bridge.usesUsb()) "Prends un câble de données et accepte la demande d'accès USB."
                else "Elle doit être allumée, à quelques mètres, et libre : une radio ne parle qu'à un téléphone à la fois.")

            for (device in scanner.discoveredDevices.value.values) {
                val row = rows.getOrPut(device.address) { Row(device.address) }
                row.draw(device)
            }
            val scanning = scanner.scanningState.value
            scan.say(if (scanning) "Arrêter la recherche" else "Chercher en Bluetooth")
            val found = radios.childCount
            val error = scanner.scanError.value
            note.setTextColor(if (error != null) PaneViews.BAD else PaneViews.DIM)
            note.say(when {
                error != null -> error
                found == 1 -> "Une radio autour de toi. Touche-la pour t'y connecter."
                found > 1 -> "$found radios autour de toi. Touche la tienne."
                scanning -> "Recherche des radios Meshtastic…"
                asked -> "Aucune radio trouvée. Allume-la, approche-toi, et vérifie qu'aucun autre téléphone n'y est connecté."
                else -> "Allume ta radio, puis cherche-la."
            })
        }

        /** Rows stay where they are while the search goes on: they must not move under a finger. */
        private inner class Row(private val address: String) {
            private val name = ui.label("", 16f)
            private val bars = ImageView(ui.context)
            private val row = ui.line().apply {
                background = ui.touchable(ui.ruled())
                minimumHeight = ui.dp(52)
                setPadding(ui.dp(PaneViews.SIDE), ui.dp(8), ui.dp(PaneViews.SIDE), ui.dp(9))
                addView(name, ui.share(1f))
                addView(bars, ui.wrap())
                setOnClickListener { connect(address, name.text.toString()) }
            }
            private var strength = -1

            fun draw(device: MeshtasticBleScanner.MeshtasticDevice) {
                val home = if (device.isMeshtastic) radios else others
                if (row.parent !== home) {
                    (row.parent as? LinearLayout)?.removeView(row)
                    if (home === others && others.childCount == 0) {
                        ui.section(others, "Autres appareils Bluetooth")
                        ui.note(others, "Seulement si ta radio n'est pas dans la liste du haut.")
                    }
                    home.addView(row, ui.across())
                    strength = -1
                }
                name.say(device.name ?: device.address)
                name.typeface = if (device.isMeshtastic) ui.bold else ui.regular
                val color = if (device.isMeshtastic) PaneViews.TEXT else PaneViews.DIM
                name.setTextColor(color)
                val count = RadioText.bluetoothBars(device.rssi)
                if (count == strength) return
                strength = count
                bars.setImageDrawable(SignalBars(ui.context.resources.displayMetrics.density, count, color))
                bars.contentDescription = "Signal $count sur 4"
            }
        }
    }

    private fun connect(address: String, name: String) {
        scanner.stopScan()
        bridge.rememberName(address, name)
        bridge.connectBluetooth(address)
        refresh()
    }

    private fun connectUsb() {
        scanner.stopScan()
        bridge.connectUsb("")
        refresh()
    }

    // ---- How it is doing ------------------------------------------------------------

    private inner class State {
        private val page = ui.column()
        val view = ui.scroll(page)
        private val name = ui.label("", 21f, PaneViews.WHITE, true)
        private val link = ui.label("", 14f, PaneViews.SOFT)
        private val note = ui.label("", 13f)
        private val air: PaneViews.Gauge
        private val channel: PaneViews.Gauge
        private val battery: PaneViews.Fact
        private val uptime: PaneViews.Fact
        private val messages: PaneViews.Fact
        private val setting: PaneViews.Fact
        private val role: PaneViews.Fact
        private val model: PaneViews.Fact
        private val id: PaneViews.Fact
        private val address: PaneViews.Fact
        private var bars = -1
        private var askedPower = 0L

        init {
            val head = ui.line()
            head.background = ui.ruled(PaneViews.STRONG_RULE)
            head.setPadding(ui.dp(PaneViews.SIDE), ui.dp(12), ui.dp(PaneViews.SIDE), ui.dp(13))
            val words = ui.column()
            words.addView(name, ui.across())
            link.compoundDrawablePadding = ui.dp(8)
            words.addView(link, ui.across().apply { topMargin = ui.dp(4) })
            head.addView(words, ui.share(1f))
            head.addView(ui.secondary("Déconnecter") { bridge.disconnect(); refresh() }, ui.wrap().apply { leftMargin = ui.dp(12) })
            page.addView(head, ui.across())
            note.background = ui.ruled()
            note.setPadding(ui.dp(PaneViews.SIDE), ui.dp(10), ui.dp(PaneViews.SIDE), ui.dp(11))
            page.addView(note, ui.across())
            air = ui.gauge(page, "Temps d'émission", Ruler(ui.context, ui))
            channel = ui.gauge(page, "Canal occupé", Ruler(ui.context, ui).apply { scale(0f, 100f, 25, 5, " %") })
            battery = ui.fact(page, "Batterie")
            uptime = ui.fact(page, "Allumée depuis")
            messages = ui.fact(page, "Messages")
            setting = ui.fact(page, "Réglée sur")
            role = ui.fact(page, "Rôle")
            model = ui.fact(page, "Modèle")
            id = ui.fact(page, "Identifiant")
            address = ui.fact(page, "Adresse Bluetooth")
        }

        fun draw() {
            name.say(bridge.radioName() ?: "Radio")
            drawLink()
            val metrics = bridge.getCurrentDeviceMetrics()
            val metadata = bridge.getDeviceMetadata()
            val lora = bridge.getLoraConfig()
            val locked = bridge.isLockdownGated()
            note.show(locked || metadata == null || lora == null)
            note.say(if (locked) "La radio est verrouillée. Déverrouille-la en bas de l'onglet Réglages." else "Lecture de la radio…")
            note.setTextColor(if (locked) PaneViews.WARNING else PaneViews.DIM)

            val legal = RadioPace.of(lora).dutyPercent
            val used = metrics?.let { if (it.hasAirUtilTx()) it.airUtilTx else null }
            air.ruler.scale(0f, legal, 25, 5, " %")
            air.set(used, used?.let { RadioText.percent(it) + if (legal < 100) " sur ${NodeText.decimal(legal.toDouble())} permis" else "" } ?: "")
            val busy = metrics?.let { if (it.hasChannelUtilization()) it.channelUtilization else null }
            channel.set(busy, busy?.let { RadioText.percent(it) } ?: "")
            battery.set(metrics?.let { m ->
                listOfNotNull(MeshNodes.batteryOf(m)?.let { NodeText.battery(it) },
                    MeshNodes.voltageOf(m)?.let { String.format(Locale.FRANCE, "%.2f V", it) }).joinToString(", ")
            })
            uptime.set(metrics?.let { if (it.hasUptimeSeconds()) RadioText.uptime(it.uptimeSeconds) else null })
            val stats = bridge.getDetailedMessageStats()
            messages.set("${stats.first} envoyé${if (stats.first > 1) "s" else ""}, ${stats.third} reçu${if (stats.third > 1) "s" else ""}")
            setting.set(lora?.let {
                RadioOptions.regionLabel(it.region) + ", " +
                    if (it.usePreset) RadioOptions.presetLabel(it.modemPreset).substringBefore(" :") else "mode personnalisé"
            })
            role.set(metadata?.let { RadioOptions.roleLabel(it.role) + if (it.positionFlags > 0) ", avec GPS" else ", sans GPS" })
            model.set(metadata?.let { m ->
                listOfNotNull(NodeText.hardware(m.hwModel.name), m.firmwareVersion.takeIf { it.isNotEmpty() }?.let { "logiciel $it" })
                    .joinToString(", ")
            })
            id.set(bridge.getMyNodeInfo()?.let { ChatText.nodeId(it.myNodeNum) })
            address.set(bridge.radioAddress())
        }

        private fun drawLink() {
            val usb = bridge.usesUsb()
            val now = System.currentTimeMillis()
            if (!usb && now - askedPower > POWER_EVERY_MS) {
                askedPower = now
                bridge.requestRssi()
            }
            val dbm = if (usb) 0 else bridge.getCurrentRssi()
            link.say(if (usb) "Câble USB" else if (dbm < 0) "Bluetooth, ${NodeText.power(dbm)}" else "Bluetooth")
            val count = RadioText.bluetoothBars(dbm)
            if (count == bars) return
            bars = count
            link.setCompoundDrawables(if (count == 0) null else
                SignalBars(ui.context.resources.displayMetrics.density, count, PaneViews.TEXT), null, null, null)
        }
    }

    private companion object {
        const val POWER_EVERY_MS = 5000L
    }
}
