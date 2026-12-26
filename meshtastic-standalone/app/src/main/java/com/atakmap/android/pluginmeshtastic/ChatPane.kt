package com.atakmap.android.pluginmeshtastic

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import com.atakmap.android.pluginmeshtastic.meshtastic.AtakMeshtasticBridge
import com.atakmap.android.pluginmeshtastic.meshtastic.ChatMessage
import com.atakmap.android.pluginmeshtastic.meshtastic.ChatStatus
import com.atakmap.android.pluginmeshtastic.meshtastic.ChatStore
import com.atakmap.android.pluginmeshtastic.meshtastic.ChatText
import com.atakmap.android.pluginmeshtastic.meshtastic.MeshChat
import com.atakmap.android.pluginmeshtastic.plugin.R
import com.geeksville.mesh.ChannelProtos.Channel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The Chat tab. */
class ChatPane(root: View, dialogContext: Context, private val bridge: AtakMeshtasticBridge,
               private val onUnread: Unread) : ChatStore.Listener {
    fun interface Unread { fun onUnread(count: Int) }

    private val ui = PaneViews(root.context, dialogContext)
    private val handler = Handler(Looper.getMainLooper())
    private val picker: Button = root.part(R.id.chat_conversation)
    private val hint: TextView = root.part(R.id.chat_hint)
    private val list: ListView = root.part(R.id.chat_messages)
    private val input: EditText = root.part(R.id.chat_input)
    private val adapter = Messages()

    private var conversation = MeshChat.channelConversation(bridge.chatOptions.gatewayChannel())
    private var shown = false
    private val refresh = Runnable { refresh() }

    init {
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ -> onMessageTapped(adapter.getItem(position)) }
        picker.setOnClickListener { pickConversation() }
        root.part<Button>(R.id.chat_send).setOnClickListener { send() }
    }

    /** The chat exists only while the plugin runs; called each time it starts. */
    fun attach() {
        bridge.chat?.store?.listener = this
        onChatChanged()
    }

    fun setShown(value: Boolean) {
        shown = value
        bridge.chat?.store?.visible = if (value) conversation else null
        if (value) {
            bridge.clearChatNotification(conversation)
            refresh()
        }
    }

    fun open(id: String) {
        conversation = id
        setShown(true)
    }

    override fun onChatChanged() {
        handler.removeCallbacks(refresh)
        handler.post(refresh)
    }

    fun refresh() {
        val chat = bridge.chat ?: return
        onUnread.onUnread(chat.store.unreadTotal())
        if (!shown) return
        val others = chat.store.unreadTotal() - chat.store.unread(conversation)
        picker.text = nameOf(conversation) + "  ▾" + if (others > 0) "   ($others non lus ailleurs)" else ""
        hint.text = hintFor(chat)
        adapter.update(chat.store.conversation(conversation))
    }

    private fun nameOf(id: String): String {
        val chat = bridge.chat ?: return id
        val channel = MeshChat.channelOf(id) ?: return ChatText.nodeFromId(id)?.let { chat.nodeName(it) } ?: id
        return "Canal ${chat.channelName(channel)}"
    }

    private fun hintFor(chat: MeshChat): String {
        if (!bridge.isRadioReady()) return "Radio non connectée. Tu peux lire, pas envoyer."
        val channel = MeshChat.channelOf(conversation) ?: return "Message privé, d'une radio à l'autre."
        if (channel != chat.gatewayChannel) return "Lu par toutes les radios qui ont ce canal. Non relié au chat d'ATAK."
        return when (bridge.chatOptions.mode()) {
            MeshChat.Mode.BOTH -> "Relié au chat « All Chat Rooms » d'ATAK. Lu par les utilisateurs d'ATAK et par ceux qui n'ont qu'une radio."
            MeshChat.Mode.TEXT -> "Relié à ATAK. Les messages partent en texte simple, lisible par toutes les radios."
            MeshChat.Mode.TAK -> "Relié à ATAK. Seuls les utilisateurs d'ATAK lisent tes messages (choix fait dans Réglages)."
        }
    }

    private fun send() {
        val chat = bridge.chat ?: return
        val problem = chat.sendFromTab(conversation, input.text.toString())
        if (problem == null) input.setText("") else input.error = problem
    }

    private fun pickConversation() {
        val chat = bridge.chat ?: return
        val channels = bridge.getChannels().filter { it.role != Channel.Role.DISABLED }
            .map { MeshChat.channelConversation(it.index) }
        val known = chat.store.conversations()
        val ids = (channels + known.filter { MeshChat.channelOf(it) != null } + known).distinct()
        val items = ids.map { id ->
            val unread = chat.store.unread(id)
            val linked = MeshChat.channelOf(id) == chat.gatewayChannel
            (nameOf(id) + (if (linked) "  (relié à ATAK)" else "") + (if (unread > 0) "  • $unread" else "")) to { open(id) }
        }
        ui.menu("Conversations", items + ("Écrire à quelqu'un…" to { pickPerson() }) +
            ("Effacer « ${nameOf(conversation)} »" to { confirmClear() }))
    }

    private fun pickPerson() {
        val me = bridge.getMyNodeInfo()?.myNodeNum
        val people = bridge.getNodes().filter { it.id != me && it.user?.isUnmessagable != true }
            .sortedByDescending { it.lastHeard }
        if (people.isEmpty()) {
            ui.inform("Écrire à quelqu'un", "Aucune autre radio n'a encore été entendue.")
            return
        }
        ui.menu("Écrire à…", people.map { node ->
            val name = node.longName.ifBlank { ChatText.nodeId(node.id) }
            "$name  (${node.shortName.ifBlank { "?" }})" to { open(ChatText.nodeId(node.id)) }
        })
    }

    private fun confirmClear() = ui.confirm("Effacer la conversation ?",
        "Les messages de « ${nameOf(conversation)} » seront effacés de cet appareil seulement.", "Effacer") {
        bridge.chat?.store?.clear(conversation)
    }

    private fun onMessageTapped(message: ChatMessage) {
        val actions = mutableListOf<Pair<String, () -> Unit>>("Copier le texte" to { ui.copy("Message", message.text) })
        if (message.mine && message.status in listOf(ChatStatus.FAILED, ChatStatus.UNHEARD, ChatStatus.UNKNOWN)) {
            actions.add(0, "Renvoyer" to {
                bridge.chat?.sendFromTab(message.conversation, message.text)?.let { ui.inform("Message non envoyé", it) }
                Unit
            })
        }
        ui.menu("Message", actions)
    }

    private inner class Messages : BaseAdapter() {
        private var items: List<ChatMessage> = emptyList()

        fun update(messages: List<ChatMessage>) {
            if (messages == items) return
            val added = messages.size > items.size
            items = messages
            notifyDataSetChanged()
            if (added) list.post { list.setSelection(items.size - 1) }
        }

        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = convertView as? LinearLayout ?: newRow()
            val bubble = row.getChildAt(0) as LinearLayout
            val message = items[position]
            row.gravity = if (message.mine) Gravity.END else Gravity.START
            bubble.setBackgroundColor(if (message.mine) 0xFF0B3D6B.toInt() else PaneViews.CARD)
            (bubble.getChildAt(0) as TextView).text = message.text
            val foot = bubble.getChildAt(1) as TextView
            foot.text = footer(message)
            foot.setTextColor(when (message.status) {
                ChatStatus.FAILED -> PaneViews.RED
                ChatStatus.UNHEARD -> PaneViews.ORANGE
                ChatStatus.DELIVERED, ChatStatus.RELAYED -> PaneViews.GREEN
                else -> PaneViews.GREY
            })
            return row
        }

        private fun newRow(): LinearLayout {
            val row = LinearLayout(ui.context)
            row.setPadding(0, ui.dp(3), 0, ui.dp(3))
            val bubble = LinearLayout(ui.context)
            bubble.orientation = LinearLayout.VERTICAL
            bubble.setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(2))
            ui.text(bubble, "", 15f, PaneViews.WHITE).setPadding(0, 0, 0, ui.dp(2))
            ui.text(bubble, "", 11f)
            row.addView(bubble, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            return row
        }
    }

    private val time = SimpleDateFormat("HH:mm", Locale.FRANCE)
    private val dayAndTime = SimpleDateFormat("dd/MM HH:mm", Locale.FRANCE)

    private fun footer(message: ChatMessage): String {
        val date = Date(message.time)
        val sameDay = System.currentTimeMillis() - message.time < 12 * 3600 * 1000L
        val at = (if (sameDay) time else dayAndTime).format(date)
        if (!message.mine) return "${message.author} · $at"
        val state = when (message.status) {
            ChatStatus.WAITING -> "envoi…"
            ChatStatus.SENT -> "envoyé"
            ChatStatus.RELAYED -> if (MeshChat.channelOf(message.conversation) != null) "entendu par une autre radio"
                else "relayé, réception pas encore confirmée"
            ChatStatus.DELIVERED -> "reçu"
            ChatStatus.UNHEARD -> "aucune autre radio entendue"
            ChatStatus.FAILED -> "échec : ${message.detail}"
            ChatStatus.UNKNOWN, ChatStatus.RECEIVED -> "état inconnu"
        }
        return "$at · $state"
    }
}
