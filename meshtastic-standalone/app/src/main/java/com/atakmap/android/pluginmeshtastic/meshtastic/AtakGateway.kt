package com.atakmap.android.pluginmeshtastic.meshtastic

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.atakmap.android.contact.Contacts
import com.atakmap.android.contact.IndividualContact
import com.atakmap.android.contact.PluginConnector
import com.atakmap.android.cot.CotMapComponent
import com.atakmap.android.ipc.AtakBroadcast
import com.atakmap.android.maps.MapView
import com.atakmap.android.pluginmeshtastic.MeshtasticDropDownReceiver
import com.atakmap.android.util.NotificationUtil
import com.atakmap.comms.CommsLogger
import com.atakmap.comms.CommsMapComponent
import com.atakmap.coremap.cot.event.CotDetail
import com.atakmap.coremap.cot.event.CotEvent
import com.atakmap.coremap.cot.event.CotPoint
import com.atakmap.coremap.maps.time.CoordinatedTime
import java.util.UUID

/**
 * The ATAK side of the chat gateway: hears what ATAK sends, and shows in ATAK what the mesh
 * brings. The rules themselves are in [MeshChat].
 */
class AtakGateway(private val map: MapView, private val output: Output) : MeshChat.Atak, CommsLogger {

    fun interface Sent { fun onSent(ok: Boolean) }

    /** What the plugin does with a CoT event once this class has decided where it goes. */
    interface Output {
        fun isReady(): Boolean
        /** A radio is supposed to be there, so its absence is worth telling. */
        fun expectsRadio(): Boolean
        /** Put an event on the mesh, for everybody or for one radio. */
        fun sendToMesh(event: CotEvent, node: Int?, sent: Sent)
        /** Show an event in ATAK and pass it to the TAK Server when that relay is on. */
        fun deliver(event: CotEvent)
        fun relaysToServer(): Boolean
        /** This plugin just moved the event between the mesh and a TAK Server. */
        fun wasRelayed(uid: String?): Boolean
        fun markRelayed(uid: String?)
    }

    lateinit var chat: MeshChat

    private val handler = Handler(Looper.getMainLooper())
    private val notifications = HashMap<String, Int>()
    private val myContacts = HashSet<String>()

    /** Messages already put on the mesh; ATAK announces the same one several times. */
    private val handled = object : LinkedHashMap<String, Boolean>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > 300
    }

    private val chatHook = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val message = intent?.getBundleExtra("MESSAGE") ?: return
            val text = message.getString("message") ?: return
            if (intent.action == SEND_DIRECT) {
                sendDirect(message.getString("conversationId"), text)
                return
            }
            // ATAK normally sends the message itself right after this. When it has no network
            // to send on it may not, so step in if nothing was seen.
            val id = message.getString("messageId") ?: return
            handler.postDelayed({
                if (output.isReady() && firstTime(id)) sendRoom(chatEvent(MapView.getDeviceUid(), callsign(),
                    text, MeshChat.ALL_CHAT, MeshChat.ALL_CHAT, id), text)
            }, FALLBACK_MS)
        }
    }

    fun start() {
        val filter = AtakBroadcast.DocumentedIntentFilter()
        filter.addAction(CHAT_ALL, "Message sent to All Chat Rooms")
        filter.addAction(SEND_DIRECT, "Private message to a Meshtastic radio")
        AtakBroadcast.getInstance().registerReceiver(chatHook, filter)
        CommsMapComponent.getInstance().registerCommsLogger(this)
    }

    fun stop() {
        CommsMapComponent.getInstance().unregisterCommsLogger(this)
        AtakBroadcast.getInstance().unregisterReceiver(chatHook)
        handler.removeCallbacksAndMessages(null)
        synchronized(myContacts) {
            myContacts.forEach { Contacts.getInstance().removeContactByUuid(it) }
            myContacts.clear()
        }
    }

    override fun dispose() {}

    // ---- ATAK to mesh ---------------------------------------------------------------

    override fun logSend(event: CotEvent?, destination: String?) {
        if (event != null && destination == "broadcast") onAtakSends(event, null)
    }

    override fun logSend(event: CotEvent?, toUIDs: Array<String>?) {
        if (event != null && toUIDs != null) onAtakSends(event, toUIDs)
    }

    override fun logReceive(event: CotEvent?, rxid: String?, server: String?) {}

    private fun onAtakSends(event: CotEvent, contacts: Array<String>?) {
        try {
            if (output.wasRelayed(event.uid)) return
            if (event.type == CHAT) {
                onAtakChat(event, contacts)
                return
            }
            if (event.type?.startsWith(CHAT) == true) return // delivered and read receipts
            if (!output.isReady()) return
            // Something meant for given people goes on air only if one of them is out there.
            if (contacts != null && contacts.none { chat.nodeOfContact(it) != null }) return
            output.sendToMesh(event, null) {}
        } catch (e: Exception) {
            Log.e(TAG, "Outgoing event failed", e)
        }
    }

    private fun onAtakChat(event: CotEvent, contacts: Array<String>?) {
        val message = Chat.of(event) ?: return
        val known = contacts?.filter { chat.nodeOfContact(it) != null }
        // People reached by network only: nothing for the radio.
        if (known != null && known.isEmpty()) return
        if (!output.isReady()) {
            if (output.expectsRadio() && firstTime(message.id)) {
                warn("Chat non envoyé par radio : la radio n'est pas connectée.")
            }
            return
        }
        if (!firstTime(message.id)) return
        if (message.isRoom) {
            sendRoom(event, message.text)
            return
        }
        if (!chat.takAllowed()) {
            warn(PUBLIC_CHANNEL)
            return
        }
        val recipient = message.room.takeIf { room -> known?.contains(room) == true }
        if (recipient == null) output.sendToMesh(event, null) {} // a group: one transmission for all
        else sendPrivate(event, recipient)
    }

    private fun sendRoom(event: CotEvent, text: String) =
        chat.sendRoomFromAtak(text, null) { done -> output.sendToMesh(event, null) { done(it) } }

    private fun sendPrivate(event: CotEvent, recipient: String) {
        val node = chat.nodeOfContact(recipient) ?: return
        output.sendToMesh(event, node.toInt()) { ok ->
            if (!ok) {
                val name = Contacts.getInstance().getContactByUuid(recipient)?.name ?: chat.nodeName(node)
                warn("Message privé à $name : sa radio n'a pas confirmé la réception.")
            }
        }
    }

    /** Private message typed in ATAK to a contact this plugin added for a plain radio. */
    private fun sendDirect(uid: String?, text: String) {
        val node = ChatText.nodeFromId(uid)
        if (node == null) warn("Cette personne n'a qu'une radio Meshtastic : écris-lui en message privé, pas dans un groupe.")
        else chat.sendDirectFromAtak(node, text)
    }

    /** A chat message came from a TAK Server; put it on the mesh when it concerns somebody there. */
    fun relayChatFromServer(event: CotEvent) {
        val message = Chat.of(event) ?: return
        if (message.sender == MapView.getDeviceUid() || message.room == MapView.getDeviceUid()) return
        // Heard on the same mesh by another gateway: everybody here already has it.
        ChatText.nodeFromId(message.sender)?.let { if (chat.knowsNode(it)) return }
        if (!firstTime(message.id)) return
        output.markRelayed(event.uid)
        if (message.isRoom) {
            chat.sendRoomFromAtak(message.text, message.callsign) { done -> output.sendToMesh(event, null) { done(it) } }
            return
        }
        if (!isPerson(message.room)) {
            output.sendToMesh(event, null) {}
            return
        }
        val node = chat.nodeOfContact(message.room) ?: return
        if (message.room.startsWith("!")) chat.sendDirectFromAtak(node, ChatText.prefix(message.callsign) + message.text)
        else output.sendToMesh(event, node.toInt()) {}
    }

    @Synchronized
    private fun firstTime(id: String): Boolean = handled.put(id, true) == null

    // ---- Mesh to ATAK ---------------------------------------------------------------

    /** An event in TAK format arrived from the mesh. [node] is the radio it came from. */
    fun onMeshEvent(event: CotEvent, node: Int?) = receive(event, node?.toUInt())

    private fun receive(event: CotEvent, node: UInt?) {
        if (MeshEvents.refused(event.type, event.uid, MapView.getDeviceUid())) {
            Log.w(TAG, "Refused an event of type ${event.type}")
            return
        }
        if (event.type?.startsWith(CHAT) != true) {
            val callsign = event.detail?.getFirstChildByName(0, "contact")?.getAttribute("callsign")
            if (event.type?.startsWith("a-f-") == true) {
                chat.onAtakUser(node, event.uid, callsign, event.detail?.getFirstChildByName(0, "__group")?.getAttribute("name"),
                    event.cotPoint?.let { Place.of(it.lat, it.lon) })
            }
            output.deliver(event)
            return
        }
        val message = if (event.type == CHAT) Chat.of(event) else null
        if (message == null) {
            CotMapComponent.getInternalDispatcher().dispatch(event)
            return
        }
        if (message.sender == MapView.getDeviceUid()) return
        if (message.isRoom) {
            if (!chat.onTakRoomChat(node, message.sender, message.callsign, message.text)) return
            show(message.sender, message.callsign) { output.deliver(event) }
            return
        }
        chat.onAtakUser(node, message.sender, message.callsign)
        if (message.room == MapView.getDeviceUid() || message.room == callsign()) {
            // Only for this device: it must not reach the TAK Server relay.
            show(message.sender, message.callsign) { CotMapComponent.getInternalDispatcher().dispatch(event) }
        } else if (!isPerson(message.room)) {
            output.deliver(event)
        } else if (output.relaysToServer()) {
            // A private message between two other people: pass it on, never show it.
            val contact = Contacts.getInstance().getContactByUuid(message.room) ?: return
            output.markRelayed(event.uid)
            CotMapComponent.getExternalDispatcher().dispatchToContact(event, contact)
        }
    }

    /** The same for the older TAK format, which only carries the fields of a message. */
    fun onMeshChat(sender: String, senderCallsign: String, to: String?, text: String, node: Int?) {
        val room = to?.takeIf { it.isNotBlank() } ?: MeshChat.ALL_CHAT
        onMeshEvent(chatEvent(sender, senderCallsign, text, room, room, UUID.randomUUID().toString()), node)
    }

    private fun isPerson(room: String): Boolean = room.startsWith("ANDROID-") || room.startsWith("!") ||
        Contacts.getInstance().getContactByUuid(room) is IndividualContact

    override fun callsign(): String = map.deviceCallsign ?: ""

    override fun showRoom(senderUid: String, senderCallsign: String, text: String, messageId: String) =
        show(senderUid, senderCallsign) {
            output.deliver(chatEvent(senderUid, senderCallsign, text, MeshChat.ALL_CHAT, MeshChat.ALL_CHAT, messageId))
        }

    override fun showDirect(senderUid: String, senderCallsign: String, text: String, messageId: String) =
        show(senderUid, senderCallsign) {
            CotMapComponent.getInternalDispatcher().dispatch(
                chatEvent(senderUid, senderCallsign, text, MapView.getDeviceUid(), callsign(), messageId))
        }

    /**
     * ATAK can only answer somebody it has as a contact. ATAK users become one through their
     * position reports; for somebody with just a radio, add one whose replies come back here.
     */
    private fun show(uid: String, callsign: String, deliver: () -> Unit) {
        map.post {
            try {
                if (uid.startsWith("!")) {
                    val contacts = Contacts.getInstance()
                    val known = contacts.getContactByUuid(uid)
                    if (known == null) {
                        val contact = IndividualContact(callsign, uid, map.rootGroup.deepFindUID(uid))
                        contact.addConnector(PluginConnector(SEND_DIRECT))
                        contacts.addContact(contact)
                        synchronized(myContacts) { myContacts.add(uid) }
                    } else if (known is IndividualContact && known.getConnector(PluginConnector.CONNECTOR_TYPE) == null) {
                        known.addConnector(PluginConnector(SEND_DIRECT))
                    }
                }
                deliver()
            } catch (e: Exception) {
                Log.e(TAG, "Could not show a message in ATAK", e)
            }
        }
    }

    override fun sendGeoChat(text: String, done: (Boolean) -> Unit) {
        val id = UUID.randomUUID().toString()
        firstTime(id)
        output.sendToMesh(chatEvent(MapView.getDeviceUid(), callsign(), text, MeshChat.ALL_CHAT, MeshChat.ALL_CHAT, id),
            null) { done(it) }
    }

    override fun notifyMessage(conversation: String, title: String, text: String) {
        map.post {
            try {
                val id = notifications.getOrPut(conversation) { NotificationUtil.getInstance().reserveNotifyId() }
                val open = Intent(MeshtasticDropDownReceiver.SHOW_MESHTASTIC)
                    .putExtra(MeshtasticDropDownReceiver.EXTRA_CONVERSATION, conversation)
                NotificationUtil.getInstance().postNotification(id, NotificationUtil.GeneralIcon.CHAT.id,
                    title, "$title : $text", text, open, true)
            } catch (e: Exception) {
                Log.e(TAG, "Could not post a notification", e)
            }
        }
    }

    /** The conversation was opened. */
    fun clearNotification(conversation: String) {
        notifications.remove(conversation)?.let { NotificationUtil.getInstance().clearNotification(it) }
    }

    override fun warn(text: String) {
        map.post { Toast.makeText(map.context, text, Toast.LENGTH_LONG).show() }
    }

    // ---- GeoChat events -------------------------------------------------------------

    /** The parts of a GeoChat event this gateway needs. */
    class Chat private constructor(val sender: String, val callsign: String, val room: String,
                                   val text: String, val id: String) {
        val isRoom get() = room == MeshChat.ALL_CHAT || room == "All Streaming"

        companion object {
            fun of(event: CotEvent): Chat? {
                val detail = event.detail ?: return null
                val chat = detail.getFirstChildByName(0, "__chat") ?: return null
                val text = detail.getFirstChildByName(0, "remarks")?.innerText ?: return null
                val sender = detail.getFirstChildByName(0, "link")?.getAttribute("uid")
                    ?: chat.getFirstChildByName(0, "chatgrp")?.getAttribute("uid0")
                    ?: event.uid?.split('.')?.getOrNull(1) ?: return null
                val room = chat.getAttribute("id")?.takeIf { it.isNotEmpty() }
                    ?: chat.getAttribute("chatroom") ?: return null
                return Chat(sender, chat.getAttribute("senderCallsign")?.takeIf { it.isNotEmpty() } ?: sender, room, text,
                    chat.getAttribute("messageId")?.takeIf { it.isNotEmpty() } ?: event.uid ?: return null)
            }
        }
    }

    companion object {
        private const val TAG = "AtakGateway"
        private const val CHAT = "b-t-f"
        private const val CHAT_ALL = "com.atakmap.android.chat.SEND_MESSAGE_ALL_CHAT_ROOMS"
        private const val SEND_DIRECT = "com.atakmap.android.pluginmeshtastic.SEND_DIRECT"
        private const val FALLBACK_MS = 1500L

        fun chatEvent(sender: String, senderCallsign: String, text: String, room: String, roomName: String,
                      messageId: String): CotEvent {
            val now = CoordinatedTime()
            val detail = CotDetail("detail")
            fun CotDetail.child(name: String, vararg attributes: Pair<String, String>) = CotDetail(name).also { child ->
                attributes.forEach { (key, value) -> child.setAttribute(key, value) }
                addChild(child)
            }
            detail.child("__chat", "parent" to "RootContactGroup", "groupOwner" to "false", "messageId" to messageId,
                "chatroom" to roomName, "id" to room, "senderCallsign" to senderCallsign)
                .child("chatgrp", "uid0" to sender, "uid1" to room, "id" to room)
            detail.child("link", "uid" to sender, "type" to "a-f-G-U-C", "relation" to "p-p")
            detail.child("remarks", "source" to "BAO.F.ATAK.$sender", "to" to room, "time" to now.toString()).innerText = text
            return CotEvent().apply {
                uid = "GeoChat.$sender.$room.$messageId"
                type = CHAT
                how = "h-g-i-g-o"
                time = now
                start = now
                stale = now.addDays(1)
                setPoint(CotPoint(0.0, 0.0, CotPoint.UNKNOWN, CotPoint.UNKNOWN, CotPoint.UNKNOWN))
                setDetail(detail)
            }
        }
    }
}
