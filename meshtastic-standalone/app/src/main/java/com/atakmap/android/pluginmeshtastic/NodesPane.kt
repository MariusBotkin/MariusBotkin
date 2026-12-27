package com.atakmap.android.pluginmeshtastic

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import com.atakmap.android.pluginmeshtastic.meshtastic.AtakMap
import com.atakmap.android.pluginmeshtastic.meshtastic.AtakMeshtasticBridge
import com.atakmap.android.pluginmeshtastic.meshtastic.ChatText
import com.atakmap.android.pluginmeshtastic.meshtastic.NodeLine
import com.atakmap.android.pluginmeshtastic.meshtastic.NodeList
import com.atakmap.android.pluginmeshtastic.meshtastic.NodeOrder
import com.atakmap.android.pluginmeshtastic.meshtastic.NodeText
import com.atakmap.android.pluginmeshtastic.meshtastic.Place
import com.atakmap.android.pluginmeshtastic.meshtastic.RadioOptions
import com.atakmap.android.pluginmeshtastic.meshtastic.RadioPace
import com.atakmap.android.pluginmeshtastic.meshtastic.TeamColors
import com.atakmap.android.pluginmeshtastic.plugin.R
import java.util.Locale

/** Everybody else on the mesh. */
internal fun AtakMeshtasticBridge.people(order: NodeOrder = NodeOrder.HEARD, here: Place? = null): List<NodeLine> =
    NodeList.of(getNodes(), getMyNodeInfo()?.myNodeNum, order, System.currentTimeMillis() / 1000, here) { chat?.atakUser(it) }

/** The Nodes tab: who is on the mesh and how well they are heard. */
class NodesPane(private val ui: PaneViews, private val bridge: AtakMeshtasticBridge, private val map: AtakMap,
                private val onWrite: (String) -> Unit) : Page {
    private val count = ui.label("", 13f, PaneViews.SOFT)
    private val sort = ui.label("", 13f)
    private val empty = ui.label("", 14f, PaneViews.DIM)
    private val adapter = Nodes()
    private val list = ui.column()
    private val detail = Detail()
    override val view: View = build()

    private var order = NodeOrder.HEARD
    /** The node whose page is open. */
    private var open: UInt? = null

    private fun build(): View {
        val head = ui.line()
        head.background = ui.ruled(PaneViews.STRONG_RULE)
        head.setPadding(ui.dp(PaneViews.SIDE), 0, 0, 0)
        count.setPadding(0, 0, 0, 0)
        head.addView(count, ui.share(1f))
        sort.gravity = Gravity.CENTER_VERTICAL
        sort.compoundDrawablePadding = ui.dp(5)
        sort.setCompoundDrawables(null, null, ui.icon(R.drawable.ic_down), null)
        sort.background = ui.touchable(null)
        sort.setPadding(ui.dp(PaneViews.SIDE), 0, ui.dp(PaneViews.SIDE), 0)
        sort.setOnClickListener {
            ui.choose("Ranger par", NodeOrder.entries.map { it.label }, order.ordinal) {
                order = NodeOrder.entries[it]
                refresh()
            }
        }
        head.addView(sort, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, MATCH_PARENT))
        list.addView(head, ui.across(ui.dp(38)))
        empty.setPadding(ui.dp(PaneViews.SIDE), ui.dp(14), ui.dp(PaneViews.SIDE), ui.dp(14))
        list.addView(empty, ui.across())
        val lines = ListView(ui.context)
        lines.divider = null
        lines.dividerHeight = 0
        lines.selector = ui.touchable(null)
        lines.isDrawSelectorOnTop = true
        lines.adapter = adapter
        lines.setOnItemClickListener { _, _, position, _ ->
            open = adapter.getItem(position).id
            detail.view.scrollTo(0, 0)
            refresh()
        }
        list.addView(lines, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        val page = FrameLayout(ui.context)
        page.addView(list)
        page.addView(detail.view)
        return page
    }

    override fun setShown(shown: Boolean) {
        if (shown) refresh()
    }

    override fun refresh() {
        // Without a position from ATAK, the radio's own is good enough.
        val here = map.here() ?: bridge.getMyNodeInfo()?.let { me -> bridge.getNodes().firstOrNull { it.id == me.myNodeNum }?.place }
        val lines = bridge.people(order, here)
        val chosen = open?.let { id -> lines.firstOrNull { it.id == id } }
        list.show(chosen == null)
        detail.view.show(chosen != null)
        if (chosen != null) {
            detail.draw(chosen)
            return
        }
        open = null
        sort.say(order.label)
        count.say(if (lines.isEmpty() && !bridge.isLinked()) "Pas de radio" else NodeList.count(lines))
        empty.show(lines.isEmpty())
        empty.say(if (bridge.isLinked()) "Une radio apparaît ici dès que la tienne l'a entendue, directement ou par un relais."
            else "Connecte ta radio dans l'onglet Radio pour voir qui est autour de toi.")
        adapter.update(lines, RadioPace.of(bridge.getLoraConfig()).snrLimit)
    }

    /** Name in the colour of the ATAK team; dim when it was not heard lately. */
    private fun colorOf(line: NodeLine) = when {
        !line.recent -> PaneViews.DIM
        line.user != null -> TeamColors.of(line.team)
        else -> PaneViews.WHITE
    }

    private inner class Nodes : BaseAdapter() {
        private var items: List<NodeLine> = emptyList()
        private var limit = 0f
        private var drawn: List<Any?> = emptyList()

        fun update(lines: List<NodeLine>, limit: Float) {
            items = lines
            this.limit = limit
            // Most of the time nothing that shows has changed.
            val now = lines.map { listOf(it.id, it.name, it.summary(), it.link, it.info.rssi, colorOf(it), it.quality(limit)?.bars) }
            if (now == drawn) return
            drawn = now
            notifyDataSetChanged()
        }

        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = items[position].id.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View =
            (convertView as? Row ?: Row()).also { it.draw(items[position], limit) }
    }

    private inner class Row : LinearLayout(ui.context) {
        private val name = ui.label("", 15f)
        private val summary = ui.label("", 12.5f, PaneViews.DIM)
        private val link = ui.label("", 15f)
        private val power = ui.label("", 12.5f, PaneViews.DIM)

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ui.ruled()
            minimumHeight = ui.dp(51)
            setPadding(ui.dp(PaneViews.SIDE), ui.dp(6), ui.dp(PaneViews.SIDE), ui.dp(7))
            val left = ui.column()
            left.addView(name, ui.across())
            left.addView(summary, ui.across().apply { topMargin = ui.dp(1) })
            addView(left, ui.share(1f))
            val right = ui.column()
            right.gravity = Gravity.END
            link.compoundDrawablePadding = ui.dp(8)
            right.addView(link, ui.wrap().apply { gravity = Gravity.END })
            right.addView(power, ui.wrap().apply { gravity = Gravity.END; topMargin = ui.dp(1) })
            addView(right, ui.wrap().apply { leftMargin = ui.dp(10) })
        }

        fun draw(line: NodeLine, limit: Float) {
            name.text = line.name
            name.typeface = if (line.recent) ui.bold else ui.regular
            name.setTextColor(colorOf(line))
            summary.text = line.summary()
            link.text = line.link
            link.setTextColor(if (line.recent) PaneViews.TEXT else PaneViews.DIM)
            val quality = line.quality(limit)
            link.setCompoundDrawables(null, null, quality?.let {
                SignalBars(resources.displayMetrics.density, it.bars, if (line.recent) PaneViews.TEXT else PaneViews.DIM)
            }, null)
            val dbm = line.info.rssi
            power.show(dbm != null)
            if (dbm != null) power.text = NodeText.power(dbm)
        }
    }

    /** All that is known about one node. */
    private inner class Detail {
        private val page = ui.column()
        val view = ui.scroll(page)
        private val name = ui.label("", 21f, PaneViews.WHITE, true)
        private val heard = ui.label("", 14f, PaneViews.SOFT)
        private val write = ui.primary("Lui écrire") { open?.let { onWrite(ChatText.nodeId(it)) } }
        private val look = ui.secondary("Voir sur la carte") { showOnMap() }
        private val signal: PaneViews.Gauge
        private val noSignal: PaneViews.Fact
        private val noSignalNote: View
        private val power: PaneViews.Fact
        private val distance: PaneViews.Fact
        private val battery: PaneViews.Fact
        private val model: PaneViews.Fact
        private val role: PaneViews.Fact
        private val radioName: PaneViews.Fact
        private val id: PaneViews.Fact
        private var line: NodeLine? = null

        init {
            val back = ui.label("Nœuds", 14f, PaneViews.SOFT)
            back.gravity = Gravity.CENTER_VERTICAL
            back.setCompoundDrawables(ui.icon(R.drawable.ic_left), null, null, null)
            back.compoundDrawablePadding = ui.dp(6)
            back.background = ui.touchable(ui.ruled(PaneViews.STRONG_RULE))
            back.setPadding(ui.dp(PaneViews.SIDE), 0, ui.dp(PaneViews.SIDE), 0)
            back.contentDescription = "Revenir à la liste des nœuds"
            back.setOnClickListener {
                open = null
                refresh()
            }
            page.addView(back, ui.across(ui.dp(38)))
            val head = ui.column()
            head.background = ui.ruled(PaneViews.STRONG_RULE)
            head.setPadding(ui.dp(PaneViews.SIDE), ui.dp(13), ui.dp(PaneViews.SIDE), ui.dp(14))
            head.addView(name, ui.across())
            head.addView(heard, ui.across().apply { topMargin = ui.dp(3); bottomMargin = ui.dp(12) })
            ui.buttons(head, write to 1f, look to 1f)
            page.addView(head, ui.across())
            signal = ui.gauge(page, "Signal", Ruler(ui.context, ui).apply { scale(-20f, 12f, 32, 5) })
            noSignal = ui.fact(page, "Signal")
            noSignalNote = ui.note(page, "La force du signal se mesure seulement quand ta radio l'entend sans relais.")
            power = ui.fact(page, "Puissance reçue")
            distance = ui.fact(page, "Distance")
            battery = ui.fact(page, "Batterie")
            model = ui.fact(page, "Modèle")
            role = ui.fact(page, "Rôle")
            radioName = ui.fact(page, "Nom de la radio")
            id = ui.fact(page, "Identifiant")
        }

        fun draw(line: NodeLine) {
            this.line = line
            val info = line.info
            name.say(line.name)
            name.setTextColor(if (line.user != null) TeamColors.of(line.team) else PaneViews.WHITE)
            heard.say(line.howHeard())
            write.show(info.user?.isUnmessagable != true)
            look.show(line.place != null)

            val lora = bridge.getLoraConfig()
            val limit = RadioPace.of(lora).snrLimit
            val quality = line.quality(limit)
            signal.ruler.limit = limit
            val mode = if (lora?.usePreset == true) "du mode " + RadioOptions.presetLabel(lora.modemPreset).substringBefore(" :")
                else "de ce mode radio"
            signal.set(info.snr, "${line.link}, ${quality?.word}", "En rouge, la limite $mode. Marge : ${quality?.margin}.")
            noSignal.set(if (info.snr == null) line.link.ifEmpty { "inconnu" } else null)
            noSignalNote.show(info.snr == null && !info.viaInternet)
            power.set(info.rssi?.let { NodeText.power(it) })
            distance.set(line.meters?.let {
                NodeText.distance(it, line.place?.exact == true) + if (it < 10) "" else " " + NodeText.direction(line.bearing ?: 0.0)
            })
            battery.set(info.battery?.let { level ->
                NodeText.battery(level) + (info.voltage?.let { ", " + String.format(Locale.FRANCE, "%.2f V", it) } ?: "")
            })
            model.set(NodeText.hardware(info.hwModel))
            role.set(info.user?.let { RadioOptions.roleLabel(it.role) })
            radioName.set(if (line.radioName != line.name) line.radioName else null)
            id.set(ChatText.nodeId(line.id))
        }

        private fun showOnMap() {
            val line = line ?: return
            map.show(line.user?.uid, ChatText.nodeId(line.id), line.name, line.place ?: return)
        }
    }
}
