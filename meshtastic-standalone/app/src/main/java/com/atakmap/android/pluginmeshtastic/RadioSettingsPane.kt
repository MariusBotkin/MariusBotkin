package com.atakmap.android.pluginmeshtastic

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.preference.PreferenceManager
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout
import com.atakmap.android.pluginmeshtastic.meshtastic.AtakMeshtasticBridge
import com.atakmap.android.pluginmeshtastic.meshtastic.ChannelKeys
import com.atakmap.android.pluginmeshtastic.meshtastic.ChannelLink
import com.atakmap.android.pluginmeshtastic.meshtastic.ChatText
import com.atakmap.android.pluginmeshtastic.meshtastic.MeshChat
import com.atakmap.android.pluginmeshtastic.meshtastic.RadioOptions
import com.atakmap.android.pluginmeshtastic.meshtastic.RadioSettings
import com.geeksville.mesh.ChannelProtos.Channel
import com.geeksville.mesh.ChannelProtos.ChannelSettings
import com.google.protobuf.ByteString

/**
 * The Settings tab. Everything the user changes about the radio stays in [draft] until
 * "Appliquer"; until then the radio is untouched. The bar at the bottom tells what is waiting.
 */
class RadioSettingsPane(private val ui: PaneViews, atak: Context, private val bridge: AtakMeshtasticBridge,
                        private val lockdown: LockdownPane, private val callsign: () -> String) : Page {
    private val handler = Handler(Looper.getMainLooper())
    @Suppress("DEPRECATION")
    private val atakPreferences = PreferenceManager.getDefaultSharedPreferences(atak)
    private val container = ui.column()
    private val bar = ui.line().apply {
        setBackgroundColor(PaneViews.TEXT)
        setPadding(ui.dp(PaneViews.SIDE), ui.dp(8), ui.dp(8), ui.dp(8))
        minimumHeight = ui.dp(60)
    }
    override val view: View = ui.column().apply {
        addView(ui.scroll(container), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        addView(bar, ui.across())
    }

    private var radio: RadioSettings? = null
    private var draft: RadioSettings? = null
    private var busy = false
    private var message = ""
    private var ready = false

    override fun setShown(shown: Boolean) {
        if (!shown) return
        readRadio()
        rebuild()
    }

    override fun refresh() {
        if (readRadio()) rebuild()
    }

    /** The radio may have sent its settings, or the link come up or gone down. True when something changed. */
    private fun readRadio(): Boolean {
        val read = bridge.readRadioSettings()
        if ((read == null || read == radio) && bridge.isRadioReady() == ready) return false
        if (read != null) {
            val edited = draft?.let { d -> radio?.let { d.changesFrom(it).isNotEmpty() } } ?: false
            val sameRadio = radio?.owner?.id == read.owner.id
            if (!edited || !sameRadio) draft = read
            radio = read
        }
        return true
    }

    private fun rebuild() {
        ready = bridge.isRadioReady()
        container.removeAllViews()
        val old = radio
        val new = draft
        if (busy || !ready || old == null || new == null) {
            ui.section(container, "Radio", if (ready && !busy) "Relire la radio" else null) { read() }
            ui.note(container, when {
                busy -> "Les réglages reviennent dès que la radio a redémarré."
                bridge.isLockdownGated() -> "La radio est verrouillée. Déverrouille-la en bas de cette page."
                ready -> "Lecture des réglages de la radio…"
                else -> "Connecte ta radio dans l'onglet Radio pour voir et changer ses réglages."
            })
        } else {
            radioRows(old, new)
            channelRows(old, new)
        }
        chatRows()
        serverRows()
        ui.section(container, "Verrouillage")
        (lockdown.view.parent as? ViewGroup)?.removeView(lockdown.view)
        container.addView(lockdown.view, ui.across().apply { bottomMargin = ui.dp(16) })
        drawBar(old, new)
    }

    private fun edit(change: (RadioSettings) -> RadioSettings) {
        draft = draft?.let(change)
        message = ""
        rebuild()
    }

    private fun read() {
        message = ""
        draft = radio
        bridge.refreshRadioSettings()
        rebuild()
    }

    // ---- Radio ----------------------------------------------------------------------

    private fun radioRows(old: RadioSettings, new: RadioSettings) {
        val recent = bridge.hasRecentFirmware()
        profileRow()
        ui.section(container, "Radio", "Relire la radio") { read() }

        /** [text] tells the value; the one the radio still has is shown struck through. */
        fun row(name: String, text: (RadioSettings) -> String, onClick: () -> Unit) {
            val before = text(old)
            val now = text(new)
            ui.row(container, name, now, before.takeIf { it != now }, onClick)
        }
        row("Région", { RadioOptions.regionLabel(it.lora.region) }) {
            val choices = RadioOptions.regions(recent)
            ui.choose("Région", choices.map { it.label }, choices.indexOfFirst { it.value == new.lora.region }) { i ->
                edit { it.withRegion(choices[i].value, recent) }
            }
        }
        row("Mode", { if (it.lora.usePreset) RadioOptions.presetLabel(it.lora.modemPreset).substringBefore(" :") else "personnalisé" }) {
            val choices = RadioOptions.presets(new.lora.region, recent)
            ui.choose("Mode radio", choices.map { it.label },
                if (new.lora.usePreset) choices.indexOfFirst { it.value == new.lora.modemPreset } else -1) { i ->
                edit { it.withPreset(choices[i].value) }
            }
        }
        row("Portée", { RadioOptions.hopsLabel(it.lora.hopLimit) }) {
            ui.choose("Combien de radios peuvent relayer un message ?", RadioOptions.hops.map { it.label },
                RadioOptions.hops.indexOfFirst { it.value == new.lora.hopLimit }) { i ->
                edit { it.withLora { hopLimit = RadioOptions.hops[i].value } }
            }
        }
        row("Puissance", { RadioOptions.powerLabel(it.lora.txPower) }) {
            ui.choose("Puissance d'émission", RadioOptions.powers.map { it.label },
                RadioOptions.powers.indexOfFirst { it.value == new.lora.txPower }) { i ->
                edit { it.withLora { txPower = RadioOptions.powers[i].value } }
            }
        }
        row("Rôle", { RadioOptions.roleLabel(it.device.role) }) {
            ui.choose("Rôle de la radio", RadioOptions.roles.map { it.label },
                RadioOptions.roles.indexOfFirst { it.value == new.device.role }) { i ->
                edit { it.withDevice { role = RadioOptions.roles[i].value } }
            }
        }
        row("Relaie", { RadioOptions.rebroadcastLabel(it.device.rebroadcastMode) }) {
            ui.choose("Relayer les messages de", RadioOptions.rebroadcasts.map { it.label },
                RadioOptions.rebroadcasts.indexOfFirst { it.value == new.device.rebroadcastMode }) { i ->
                edit { it.withDevice { rebroadcastMode = RadioOptions.rebroadcasts[i].value } }
            }
        }
        row("Nom", { it.owner.longName }) {
            askName("Nom de la radio", "Le nom que voient les autres.", new.owner.longName, RadioSettings.MAX_LONG_NAME) {
                    name -> edit { it.withOwner { longName = name } }
            }
        }
        row("Nom court", { it.owner.shortName }) {
            askName("Nom court", "4 lettres ou chiffres au plus, affichés sur l'écran des radios.", new.owner.shortName,
                RadioSettings.MAX_SHORT_NAME) { name -> edit { it.withOwner { shortName = name } } }
        }
        RadioOptions.dutyCycle(new.lora.region)?.let {
            ui.note(container, "Dans cette région, la loi limite chaque radio à $it du temps en émission. La radio s'arrête d'elle-même à la limite.")
        }
        if (new.lora.overrideDutyCycle) {
            ui.note(container, "Attention : cette radio ignore la limite légale de temps d'émission.", PaneViews.WARNING)
            action("Respecter la limite légale") { edit { it.withLora { overrideDutyCycle = false } } }
        }
        if (!new.lora.txEnabled) {
            ui.note(container, "L'émission est coupée : cette radio ne peut qu'écouter.", PaneViews.WARNING)
            action("Activer l'émission") { edit { it.withLora { txEnabled = true } } }
        }
    }

    private fun profileRow() {
        val row = ui.line()
        row.background = ui.ruled()
        row.setPadding(ui.dp(PaneViews.SIDE), ui.dp(10), ui.dp(PaneViews.SIDE), ui.dp(11))
        val words = ui.column()
        words.addView(ui.label("Profil équipe", 14.5f, PaneViews.TEXT, true), ui.across())
        words.addView(ui.label("Les réglages conseillés avec ATAK", 12.5f, PaneViews.DIM), ui.across().apply { topMargin = ui.dp(2) })
        row.addView(words, ui.share(1f))
        row.addView(ui.secondary("Préparer") { confirmProfile() }, ui.wrap().apply { leftMargin = ui.dp(12) })
        container.addView(row, ui.across())
    }

    /** Buttons below the lines they belong to. */
    private fun action(vararg actions: Pair<String, () -> Unit>) {
        val block = ui.column()
        block.setPadding(ui.dp(PaneViews.SIDE), ui.dp(10), ui.dp(PaneViews.SIDE), ui.dp(4))
        ui.buttons(block, *actions.map { (name, onClick) -> ui.secondary(name) { onClick() } to 0f }.toTypedArray())
        container.addView(block, ui.across())
    }

    private fun action(name: String, onClick: () -> Unit) = action(name to onClick)

    private fun askName(title: String, note: String, current: String, max: Int, onName: (String) -> Unit) =
        ui.ask(title, note, current) { typed ->
            val name = typed.trim()
            when {
                name.isEmpty() -> "Écris un nom."
                ChatText.bytes(name) > max -> "Trop long."
                else -> {
                    onName(name)
                    null
                }
            }
        }

    private fun confirmProfile() = ui.confirm("Profil équipe",
        "Prépare les réglages conseillés avec ATAK : Europe 868 MHz si la région n'est pas réglée, mode Short Fast, " +
            "3 relais, rôle TAK, et ton indicatif ATAK comme nom.\n\nRien n'est envoyé à la radio avant « Appliquer ».", "Préparer") {
        edit { it.withTeamProfile(callsign(), bridge.hasRecentFirmware()) }
    }

    // ---- Channels -------------------------------------------------------------------

    private fun channelRows(old: RadioSettings, new: RadioSettings) {
        ui.section(container, "Canaux")
        for (channel in new.channels) {
            if (channel.role == Channel.Role.DISABLED) continue
            val protection = ChannelKeys.protection(channel, new.channels)
            val before = old.channels.first { it.index == channel.index }
            val change = when {
                RadioSettings.sameChannel(before, channel) -> null
                before.role == Channel.Role.DISABLED -> "nouveau, "
                before.settings.psk != channel.settings.psk -> "changée, "
                else -> "renommé, "
            }
            ui.row(container, ChannelKeys.displayName(channel) + if (channel.role == Channel.Role.PRIMARY) ", principal" else "",
                (change ?: "") + if (protection == ChannelKeys.Protection.PRIVATE) "clé privée" else "public") {
                channelMenu(channel, protection)
            }
        }
        val primary = new.primary
        if (primary != null && ChannelKeys.protection(primary, new.channels) != ChannelKeys.Protection.PRIVATE) {
            ui.note(container, "Le canal principal est public. Le plugin n'y envoie ni ta position ni ton chat ATAK : " +
                "touche-le pour lui mettre une clé.", PaneViews.WARNING)
        }
        ui.note(container, "Pour s'entendre, toutes les radios du groupe doivent avoir le même nom de canal et la même clé.")
        action("Ajouter" to { addChannel() }, "Partager" to { shareLink() }, "Importer un lien" to { importLink() })
    }

    private fun channelMenu(channel: Channel, protection: ChannelKeys.Protection) {
        val items = mutableListOf<Pair<String, () -> Unit>>(
            "Clé à partir d'un mot de passe d'équipe" to { askPassword(channel) },
            "Nouvelle clé au hasard" to { setKey(channel, ChannelKeys.random()) },
            "Coller une clé" to { askKey(channel) },
            "Renommer" to { askChannelName(channel) }
        )
        if (protection == ChannelKeys.Protection.PRIVATE && !channel.settings.psk.isEmpty) {
            items.add("Copier la clé" to { ui.copySecret("Clé du canal", ChannelKeys.format(channel.settings.psk)) })
        }
        if (channel.role == Channel.Role.SECONDARY) {
            items.add("Supprimer ce canal" to { edit { it.withoutChannel(channel.index) } })
        }
        ui.menu("${ChannelKeys.displayName(channel)} (${protection.label})", items)
    }

    private fun change(channel: Channel, edit: ChannelSettings.Builder.() -> Unit) = edit {
        it.withChannel(channel.toBuilder().setSettings(channel.settings.toBuilder().apply(edit)).build())
    }

    private fun setKey(channel: Channel, key: ByteString) = change(channel) { psk = key }

    private fun askPassword(channel: Channel) = ui.ask("Mot de passe d'équipe",
        "Tape le même sur chaque appareil du groupe : la clé en est tirée. " +
            (if (channel.role == Channel.Role.PRIMARY) "Le canal prend le nom TAK, comme avec le plugin Meshtastic officiel. " else "") +
            "Prends un mot de passe long, au moins 12 caractères.", "") { typed ->
        val password = typed.trim()
        ChannelKeys.passwordProblem(password) ?: run {
            change(channel) {
                psk = ChannelKeys.fromPassword(password)
                if (channel.role == Channel.Role.PRIMARY) name = "TAK"
            }
            null
        }
    }

    private fun askKey(channel: Channel) = ui.ask("Coller une clé",
        "La clé telle que l'affiche l'application Meshtastic (texte en base64).", "") { typed ->
        val key = ChannelKeys.parse(typed)
        if (key == null || key.size() < 16) "Ce n'est pas une clé Meshtastic valide."
        else {
            setKey(channel, key)
            null
        }
    }

    private fun askChannelName(channel: Channel) = ui.ask("Nom du canal",
        "11 lettres au plus. Le nom doit être identique sur toutes les radios du groupe.", channel.settings.name) { typed ->
        val name = typed.trim()
        if (ChatText.bytes(name) > ChannelKeys.MAX_NAME_BYTES) "Trop long."
        else {
            change(channel) { this.name = name }
            null
        }
    }

    private fun addChannel() {
        val slot = draft?.freeSlot
        if (slot == null) {
            ui.inform("Ajouter un canal", "Les 8 canaux de la radio sont déjà utilisés.")
            return
        }
        ui.ask("Nouveau canal", "Son nom, 11 lettres au plus. Il reçoit une clé au hasard : partage ensuite tes canaux avec le groupe.", "") { typed ->
            val name = typed.trim()
            when {
                name.isEmpty() -> "Écris un nom."
                ChatText.bytes(name) > ChannelKeys.MAX_NAME_BYTES -> "Trop long."
                else -> {
                    val settings = ChannelSettings.newBuilder().setName(name).setPsk(ChannelKeys.random())
                    edit { it.withChannel(Channel.newBuilder().setIndex(slot).setRole(Channel.Role.SECONDARY).setSettings(settings).build()) }
                    null
                }
            }
        }
    }

    private fun shareLink() {
        val current = draft ?: return
        val link = ChannelLink.encode(current.channels, current.lora)
        ui.menuOf("Partager les canaux", listOf(
            Choice("Envoyer le lien…") { ui.share("Canaux Meshtastic", link) },
            Choice("Copier le lien") { ui.copySecret("Canaux Meshtastic", link) }
        ), "Ce lien contient tes clés : envoie-le seulement aux personnes du groupe.")
    }

    private fun importLink() = ui.ask("Importer un lien",
        "Colle un lien https://meshtastic.org/e/#… reçu d'un autre membre du groupe. Il remplace les canaux de cette radio, " +
            "sauf si le lien dit seulement d'en ajouter.", "", multiline = true) { typed ->
        val link = ChannelLink.decode(typed)
        val result = link?.let { draft?.withImport(it) }
        when {
            link == null -> "Ce lien n'est pas un lien de canaux Meshtastic."
            result == null -> "Il n'y a plus assez de place parmi les 8 canaux."
            else -> {
                edit { result }
                null
            }
        }
    }

    // ---- Applying -------------------------------------------------------------------

    private fun drawBar(old: RadioSettings?, new: RadioSettings?) {
        val changes = if (busy || !ready || old == null || new == null) emptyList() else new.changesFrom(old)
        bar.removeAllViews()
        bar.show(changes.isNotEmpty() || message.isNotEmpty())
        if (changes.isEmpty() && message.isEmpty()) return
        val words = ui.column()
        if (changes.isNotEmpty()) words.addView(ui.label("${changes.size} changement" + if (changes.size > 1) "s" else "",
            14f, PaneViews.BAR, true), ui.across())
        words.addView(ui.label(message.ifEmpty { "La radio va redémarrer" }, 13f, PaneViews.BAR), ui.across())
        bar.addView(words, ui.share(1f))
        if (changes.isNotEmpty() && old != null && new != null) {
            bar.addView(ui.onLight("Annuler", false) { edit { old } }, ui.wrap())
            bar.addView(ui.onLight("Appliquer", true) { confirmApply(old, new, changes) }, ui.wrap().apply { leftMargin = ui.dp(4) })
        } else if (!busy) {
            bar.addView(ui.onLight("OK", true) { message = ""; rebuild() }, ui.wrap().apply { leftMargin = ui.dp(8) })
        }
    }

    private fun confirmApply(old: RadioSettings, new: RadioSettings, changes: List<String>) {
        val shared = old.lora.region != new.lora.region || old.lora.modemPreset != new.lora.modemPreset ||
            old.lora.usePreset != new.lora.usePreset || old.channels != new.channels
        ui.confirm("Appliquer à la radio ?", changes.joinToString("\n") +
            "\n\nLa radio redémarre, compte environ une minute." +
            (if (shared) "\n\nLes autres radios du groupe doivent avoir la même région, le même mode radio, le même nom " +
                "de canal et la même clé. Sinon elles ne t'entendent plus." else ""), "Appliquer") { apply(old, new) }
    }

    private fun apply(old: RadioSettings, new: RadioSettings) {
        busy = true
        message = "Écriture dans la radio…"
        rebuild()
        bridge.applyRadioSettings(old, new) { text, done ->
            handler.post {
                message = text
                if (done) {
                    busy = false
                    // Show what the radio really holds now, and keep what it did not take as a draft.
                    bridge.readRadioSettings()?.let {
                        radio = it
                        draft = new.settledIn(it)
                    }
                }
                rebuild()
            }
        }
    }

    // ---- Chat gateway ---------------------------------------------------------------

    private fun chatRows() {
        val options = bridge.chatOptions
        ui.section(container, "Chat d'ATAK")
        val modes = listOf(
            MeshChat.Mode.BOTH to "Tout le monde : les utilisateurs d'ATAK et ceux qui n'ont qu'une radio",
            MeshChat.Mode.TEXT to "Tout le monde, en texte simple : une seule version de chaque message",
            MeshChat.Mode.TAK to "ATAK seulement : ceux qui n'ont qu'une radio ne reçoivent rien"
        )
        val short = mapOf(MeshChat.Mode.BOTH to "tout le monde", MeshChat.Mode.TEXT to "tout le monde, en texte simple",
            MeshChat.Mode.TAK to "ATAK seulement")
        ui.row(container, "Envoyé à", short.getValue(options.mode())) {
            ui.choose("Envoyer le chat d'ATAK à", modes.map { it.second }, modes.indexOfFirst { it.first == options.mode() }) { i ->
                bridge.setChatOption(AtakMeshtasticBridge.PREF_CHAT_MODE, modes[i].first.name)
                rebuild()
            }
        }
        val channels = bridge.getChannels().filter { it.role != Channel.Role.DISABLED }
        val name = channels.firstOrNull { it.index == options.gatewayChannel() }?.let { ChannelKeys.displayName(it) }
            ?: "canal ${options.gatewayChannel()}"
        ui.row(container, "Canal relié", name) {
            if (channels.isEmpty()) ui.inform("Canal relié à ATAK", "Connecte d'abord une radio.")
            else ui.choose("Canal relié à « All Chat Rooms »", channels.map { ChannelKeys.displayName(it) },
                channels.indexOfFirst { it.index == options.gatewayChannel() }) { i ->
                bridge.setChatOption(AtakMeshtasticBridge.PREF_CHAT_CHANNEL, channels[i].index)
                rebuild()
            }
        }
        ui.toggle(container, "Montrer les messages radio dans ATAK",
            "Ceux des gens sans ATAK arrivent dans « All Chat Rooms », leurs messages privés dans tes contacts.",
            options.showInAtak()) { bridge.setChatOption(AtakMeshtasticBridge.PREF_CHAT_IN_ATAK, it) }
        ui.toggle(container, "TAK sur un canal public",
            "Déconseillé : n'importe qui à portée pourrait lire ta position et tes messages, ou mettre de faux points sur ta carte.",
            options.allowPublic(), PaneViews.WARNING) { bridge.setChatOption(AtakMeshtasticBridge.PREF_ALLOW_PUBLIC, it) }
    }

    // ---- TAK Server -----------------------------------------------------------------

    private fun serverRows() {
        ui.section(container, "TAK Server")
        fun relay(name: String, note: String, key: String) =
            ui.toggle(container, name, note, atakPreferences.getBoolean(key, false)) { atakPreferences.edit().putBoolean(key, it).apply() }
        relay("De la radio vers le serveur", "Envoie à tous les TAK Servers connectés ce qui arrive par radio.",
            MeshtasticDropDownReceiver.PREF_RELAY_TO_SERVER)
        relay("Du serveur vers la radio", "Envoie par radio ce qui arrive des TAK Servers. Un serveur chargé peut saturer le réseau radio.",
            MeshtasticDropDownReceiver.PREF_RELAY_FROM_SERVER)
    }
}
