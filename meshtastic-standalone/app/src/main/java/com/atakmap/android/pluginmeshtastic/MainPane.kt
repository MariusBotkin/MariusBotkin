package com.atakmap.android.pluginmeshtastic

import android.content.Context
import android.graphics.drawable.InsetDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.atakmap.android.maps.MapView
import com.atakmap.android.pluginmeshtastic.meshtastic.AtakMap
import com.atakmap.android.pluginmeshtastic.meshtastic.AtakMeshtasticBridge
import com.atakmap.android.pluginmeshtastic.meshtastic.MeshNodes
import com.atakmap.android.pluginmeshtastic.meshtastic.MeshtasticManager.ConnectionState

/** One tab of the panel. */
interface Page {
    val view: View
    /** The tab came to the front of a visible panel, or left it. */
    fun setShown(shown: Boolean)
    /** Called twice a second while shown. */
    fun refresh()
}

/** The whole panel: the tabs, the state of the radio next to them, and one page below. */
class MainPane(plugin: Context, map: MapView, private val bridge: AtakMeshtasticBridge) {
    private val ui = PaneViews(plugin, map.context)
    private val handler = Handler(Looper.getMainLooper())
    private val lockdown = LockdownPane(ui, map.context, bridge)
    private val chat = ChatPane(ui, map.context, bridge) { count -> tabs[CHAT].say(if (count == 0) "Chat" else "Chat ($count)") }
    private val radio = RadioPane(ui, map.context, bridge)
    private val pages: List<Page> = listOf(
        chat,
        NodesPane(ui, bridge, AtakMap(map)) { openConversation(it) },
        radio,
        RadioSettingsPane(ui, map.context, bridge, lockdown) { map.deviceCallsign }
    )
    private val tabs: List<TextView> = listOf("Chat", "Nœuds", "Radio", "Réglages").mapIndexed { i, name -> tab(name, i) }
    private val status = ui.label("", 13f, PaneViews.SOFT)
    val view: View = build()

    private var visible = false
    /** The page in front, -1 until the panel is first opened. */
    private var current = -1

    private val tick = object : Runnable {
        override fun run() {
            drawStatus()
            pages[current].refresh()
            handler.postDelayed(this, 500)
        }
    }

    private fun build(): View {
        val page = ui.column()
        page.setBackgroundColor(PaneViews.BACK)
        // Taps that miss a line must not reach the map underneath.
        page.isClickable = true
        val bar = ui.line()
        bar.setBackgroundColor(PaneViews.BAR)
        // With the room around each word, the first one lines up with the page below.
        bar.setPadding(ui.dp(3), 0, 0, 0)
        tabs.forEach { bar.addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, MATCH_PARENT)) }
        status.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        status.isSingleLine = true
        status.setPadding(0, 0, 0, 0)
        status.compoundDrawablePadding = ui.dp(7)
        val side = FrameLayout(ui.context)
        side.addView(status, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = ui.dp(PaneViews.SIDE) })
        bar.addView(side, ui.share(1f, MATCH_PARENT))
        page.addView(bar, ui.across(ui.dp(44)))
        val body = FrameLayout(ui.context)
        pages.forEach {
            it.view.show(false)
            body.addView(it.view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        page.addView(body, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        return page
    }

    private fun tab(name: String, index: Int): TextView = ui.label(name, 14f, PaneViews.DIM).apply {
        gravity = Gravity.CENTER
        isSingleLine = true
        mark(this, false)
        setOnClickListener { select(index) }
    }

    private fun mark(tab: TextView, active: Boolean) {
        val line = if (active) InsetDrawable(Ruled(PaneViews.BAR, PaneViews.TEXT, ui.dp(3)), ui.dp(9), 0, ui.dp(9), 0) else null
        tab.background = ui.touchable(line)
        tab.setPadding(ui.dp(9), 0, ui.dp(9), 0)
        tab.typeface = if (active) ui.bold else ui.regular
        tab.setTextColor(if (active) PaneViews.WHITE else PaneViews.DIM)
        tab.isSelected = active
    }

    /** The chat is created anew each time the plugin starts. */
    fun start() {
        chat.attach()
        lockdown.start()
    }

    fun stop() {
        setVisible(false)
        lockdown.stop()
        radio.stop()
    }

    fun setVisible(value: Boolean) {
        if (value == visible) return
        visible = value
        handler.removeCallbacks(tick)
        // Without a radio there is nothing to read or write yet: start where one is chosen.
        if (current < 0) select(if (bridge.isLinked() || bridge.expectsRadio()) CHAT else RADIO)
        else pages[current].setShown(value)
        if (value) tick.run()
    }

    fun openConversation(id: String) {
        chat.choose(id)
        select(CHAT)
    }

    private fun select(index: Int) {
        if (index != current) {
            if (current >= 0) {
                mark(tabs[current], false)
                pages[current].view.show(false)
                if (visible) pages[current].setShown(false)
            }
            current = index
            mark(tabs[index], true)
            pages[index].view.show(true)
        }
        if (visible) pages[index].setShown(true)
    }

    private fun drawStatus() {
        val battery = bridge.getCurrentDeviceMetrics()?.let { MeshNodes.batteryOf(it) }
        val state = bridge.getConnectionState()
        when {
            state == ConnectionState.DISCONNECTED -> status("pas de radio", PaneViews.BAD)
            state == ConnectionState.CONNECTING -> status("connexion…", PaneViews.SOFT)
            bridge.isLockdownGated() -> status("verrouillée", PaneViews.WARNING)
            !bridge.isRadioReady() -> status("connexion…", PaneViews.SOFT)
            battery == null -> status("connectée", PaneViews.SOFT)
            battery > 100 -> status("sur secteur", PaneViews.SOFT)
            else -> status("$battery %", if (battery <= 15) PaneViews.WARNING else PaneViews.SOFT, battery)
        }
    }

    private fun status(text: String, color: Int, battery: Int? = null) {
        if (status.text.toString() == text) return
        status.text = text
        status.setTextColor(color)
        val glyph = battery?.let { BatteryGlyph(ui.context.resources.displayMetrics.density, it, color) }
        status.setCompoundDrawables(glyph, null, null, null)
        status.contentDescription = if (battery == null) text else "Batterie de la radio : $text"
    }

    private companion object {
        const val CHAT = 0
        const val RADIO = 2
    }
}
