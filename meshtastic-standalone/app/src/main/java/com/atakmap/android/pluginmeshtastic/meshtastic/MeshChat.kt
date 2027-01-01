package com.atakmap.android.pluginmeshtastic.meshtastic

import com.geeksville.mesh.ChannelProtos

/** Somebody whose ATAK was heard by radio. [heardAt] in seconds. */
class AtakUser(val uid: String, val callsign: String, val team: String?, val place: Place?, val heardAt: Long)

/**
 * Text chat over the mesh, and the gateway between ATAK's chat and people who only have a
 * Meshtastic radio. Everything here is plain logic: the radio and ATAK sit behind interfaces.
 */
class MeshChat(
    private val radio: Radio,
    private val atak: Atak,
    private val options: Options,
    val store: ChatStore,
    private val clock: () -> Long = System::currentTimeMillis
) {
    interface Radio {
        fun isReady(): Boolean
        fun myNode(): UInt?
        fun nodeName(node: UInt): String?
        /** Channel on which this node was last heard. */
        fun nodeChannel(node: UInt): Int
        /** Whether private messages to this node can be encrypted for it alone. */
        fun hasKey(node: UInt): Boolean
        /** False for the roles that hardly ever tell the others their name (TAK, hidden). */
        fun announcesName(): Boolean
        fun channels(): List<ChannelProtos.Channel>
        fun nextPacketId(): UInt
        fun sendText(id: UInt, text: String, to: UInt?, channel: Int, onStatus: (ChatStatus, String) -> Unit)
    }

    interface Atak {
        fun callsign(): String
        /** Show a message in ATAK's All Chat Rooms. */
        fun showRoom(senderUid: String, senderCallsign: String, text: String, messageId: String)
        /** Show a private message to this device in ATAK. */
        fun showDirect(senderUid: String, senderCallsign: String, text: String, messageId: String)
        /** Send a message typed in the Chat tab to the ATAK users of the mesh. */
        fun sendGeoChat(text: String, done: (Boolean) -> Unit)
        /** Tell the user about a message that ATAK's own chat does not show. */
        fun notifyMessage(conversation: String, title: String, text: String)
        fun warn(text: String)
    }

    enum class Mode { BOTH, TEXT, TAK }

    interface Options {
        /** Who gets what is written in ATAK's chat. */
        fun mode(): Mode
        /** Channel linked with ATAK's All Chat Rooms. */
        fun gatewayChannel(): Int
        fun showInAtak(): Boolean
        fun allowPublic(): Boolean
    }

    fun interface TakSender { fun send(done: (Boolean) -> Unit) }

    private val twins = ChatTwins(clock)
    /** ATAK users heard through each radio. Several when that radio relays a TAK Server. */
    private val usersByNode = HashMap<UInt, LinkedHashMap<String, AtakUser>>()
    private val nodeByUser = HashMap<String, UInt>()

    companion object {
        const val ALL_CHAT = "All Chat Rooms"
        fun channelConversation(index: Int) = "c$index"
        fun channelOf(conversation: String): Int? =
            if (conversation.startsWith("c")) conversation.substring(1).toIntOrNull() else null
    }

    // ---- Who is who -----------------------------------------------------------------

    /** An ATAK user was heard through [node]. Only a position report tells the team and the place. */
    @Synchronized
    fun onAtakUser(node: UInt?, uid: String?, callsign: String?, team: String? = null, place: Place? = null) {
        if (node == null || uid.isNullOrEmpty() || callsign.isNullOrEmpty() || uid.startsWith("!")) return
        val users = usersByNode.getOrPut(node) { LinkedHashMap() }
        val old = users[uid]
        users[uid] = AtakUser(uid, callsign, team?.takeIf { it.isNotBlank() } ?: old?.team, place ?: old?.place, clock() / 1000)
        nodeByUser[uid] = node
    }

    /** Who uses ATAK behind this radio; null when nobody does, or several through a server. */
    @Synchronized
    fun atakUser(node: UInt): AtakUser? = usersByNode[node]?.values?.singleOrNull()

    /** Team of an ATAK user heard by radio, by callsign. */
    @Synchronized
    fun teamOf(callsign: String): String? =
        usersByNode.values.firstNotNullOfOrNull { users -> users.values.firstOrNull { it.callsign == callsign && it.team != null }?.team }

    /** Radio through which this ATAK contact is reached; null when it was never heard by radio. */
    @Synchronized
    fun nodeOfContact(uid: String?): UInt? = ChatText.nodeFromId(uid) ?: nodeByUser[uid]

    fun knowsNode(node: UInt): Boolean = radio.nodeName(node) != null

    fun nodeName(node: UInt): String =
        radio.nodeName(node)?.takeIf { it.isNotBlank() } ?: ChatText.nodeId(node)

    /** The ATAK callsign behind a radio when there is only one, otherwise the radio's own name. */
    fun nameOfSender(node: UInt): String = atakUser(node)?.callsign ?: nodeName(node)

    private class Author(val uid: String, val callsign: String, val text: String)

    /** Who wrote a plain text, and the text without the callsign the gateway put in front. */
    @Synchronized
    private fun authorOf(node: UInt, text: String): Author {
        val users = usersByNode[node]?.values.orEmpty()
        users.firstOrNull { text.startsWith(ChatText.prefix(it.callsign)) }?.let {
            return Author(it.uid, it.callsign, text.removePrefix(ChatText.prefix(it.callsign)))
        }
        val name = nodeName(node)
        users.firstOrNull { it.callsign == name }?.let { return Author(it.uid, it.callsign, text) }
        return Author(ChatText.nodeId(node), name, text)
    }

    // ---- Receiving ------------------------------------------------------------------

    /** A plain Meshtastic text message. */
    fun onText(from: UInt, to: UInt, id: UInt, channel: Int, text: String) {
        val me = radio.myNode()
        val direct = to != MeshProtos.ID_BROADCAST
        val key = key(from, id)
        if (text.isBlank()) return

        if (from == me) {
            // Written on the radio itself. What this plugin sent is already in the history.
            store.add(ChatMessage(key, if (direct) ChatText.nodeId(to) else channelConversation(channel),
                "", text, clock(), mine = true, status = ChatStatus.SENT))
            return
        }
        if (direct && to != me) return

        val author = authorOf(from, text)
        val messageId = id.toString(16).padStart(8, '0')
        if (direct) {
            val conversation = ChatText.nodeId(from)
            if (!store.add(received(key, conversation, author))) return
            if (options.showInAtak()) atak.showDirect(author.uid, author.callsign, author.text, messageId)
            else notify(conversation, author.callsign, author.text)
            return
        }

        val conversation = channelConversation(channel)
        val gateway = channel == options.gatewayChannel()
        if (gateway && twins.textIsRepeat(from, text)) return
        if (!store.add(received(key, conversation, author))) return
        if (gateway && options.showInAtak()) atak.showRoom(author.uid, author.callsign, author.text, messageId)
        else notify(conversation, "${author.callsign} · ${channelName(channel)}", author.text)
    }

    /**
     * An ATAK chat message to All Chat Rooms came over the mesh in TAK format.
     * Returns false when its text form was already shown, so ATAK must not show it again.
     */
    fun onTakRoomChat(node: UInt?, senderUid: String, callsign: String, text: String): Boolean {
        if (node == null) return true
        onAtakUser(node, senderUid, callsign)
        if (twins.takIsRepeat(node, callsign, text)) return false
        // ATAK shows this one itself; the Chat tab only keeps it for its history.
        store.add(received("t" + node + "-" + clock() + "-" + text.hashCode(),
            channelConversation(options.gatewayChannel()), Author(senderUid, callsign, text)))
        return true
    }

    private fun received(key: String, conversation: String, author: Author) = ChatMessage(
        key, conversation, author.callsign, author.text, clock(), mine = false, status = ChatStatus.RECEIVED)

    private fun notify(conversation: String, title: String, text: String) {
        if (store.visible != conversation) atak.notifyMessage(conversation, title, text)
    }

    // ---- Sending --------------------------------------------------------------------

    /** Send what was typed in the Chat tab. Returns why it cannot leave, or null. */
    fun sendFromTab(conversation: String, text: String): String? {
        refusal(text)?.let { return it }
        val node = ChatText.nodeFromId(conversation)
        if (node != null) {
            sendParts(conversation, ChatText.split(text), node, radio.nodeChannel(node))
            return null
        }
        val channel = channelOf(conversation) ?: return "Choisis un canal ou une personne."
        if (channel != options.gatewayChannel()) {
            sendParts(conversation, ChatText.split(text), null, channel)
            return null
        }
        // On the gateway channel the ATAK users get it in their own chat as well. Writing on a
        // public channel here is the user's explicit choice, so only the TAK half is checked.
        val tak = options.mode() != Mode.TEXT && takAllowed()
        if (tak && options.mode() == Mode.TAK) {
            val key = addMine(conversation, text)
            atak.sendGeoChat(text) { ok -> takDone(key, ok) }
            return null
        }
        if (tak) atak.sendGeoChat(text) { }
        sendParts(conversation, signedParts(atak.callsign(), text), null, channel)
        return null
    }

    /**
     * Put a message from ATAK's All Chat Rooms on the mesh.
     * [relayedFrom] is the callsign of a TAK Server user this device relays, null for its own user.
     */
    fun sendRoomFromAtak(text: String, relayedFrom: String?, tak: TakSender) {
        refusal(text)?.let {
            if (relayedFrom == null) atak.warn("Chat non envoyé par radio : $it")
            return
        }
        val mode = options.mode()
        val channel = options.gatewayChannel()
        val takOk = mode != Mode.TEXT && takAllowed()
        val textOk = mode != Mode.TAK && textAllowed(channel)
        val conversation = channelConversation(channel)

        if (!takOk && !textOk) {
            if (relayedFrom == null) atak.warn(PUBLIC_CHANNEL)
            return
        }
        if (relayedFrom != null) {
            store.add(ChatMessage("s" + clock() + "-" + text.hashCode(), conversation, relayedFrom, text,
                clock(), mine = false, status = ChatStatus.RECEIVED))
            if (takOk) tak.send { }
            if (textOk) ChatText.signed(relayedFrom, false, text).forEach {
                radio.sendText(radio.nextPacketId(), it, null, channel) { _, _ -> }
            }
            return
        }
        if (!textOk) {
            val key = addMine(conversation, text)
            tak.send { ok -> takDone(key, ok) }
            if (mode == Mode.BOTH) atak.warn("Envoyé aux utilisateurs d'ATAK seulement : le canal " +
                "« ${channelName(channel)} » est public. Mets-lui une clé dans Réglages.")
            return
        }
        if (takOk) tak.send { }
        sendParts(conversation, signedParts(atak.callsign(), text), null, channel)
    }

    /** Private message written in ATAK to somebody who only has a Meshtastic radio. */
    fun sendDirectFromAtak(node: UInt, text: String) {
        refusal(text)?.let {
            atak.warn("Message privé non envoyé : $it")
            return
        }
        sendParts(ChatText.nodeId(node), ChatText.split(text), node, radio.nodeChannel(node))
    }

    private fun refusal(text: String): String? = when {
        text.isBlank() -> "le message est vide."
        !radio.isReady() -> "la radio n'est pas connectée."
        ChatText.split(text).size > ChatText.MAX_PARTS -> "il est trop long pour la radio (environ 900 caractères au plus)."
        else -> null
    }

    private fun takDone(key: String, ok: Boolean) =
        store.setStatus(key, if (ok) ChatStatus.RELAYED else ChatStatus.UNHEARD)

    private fun signedParts(callsign: String, text: String): List<String> {
        val me = radio.myNode()
        val shown = me != null && radio.announcesName() && radio.nodeName(me) == callsign
        return ChatText.signed(callsign, shown, text)
    }

    private fun sendParts(conversation: String, parts: List<String>, to: UInt?, channel: Int) {
        val prefix = ChatText.prefix(atak.callsign())
        for (part in parts) {
            val id = radio.nextPacketId()
            val key = key(radio.myNode() ?: 0u, id)
            // The history shows what was typed; the callsign is only for the others.
            val shown = if (to == null) part.removePrefix(prefix) else part
            store.add(ChatMessage(key, conversation, "", shown, clock(), mine = true, status = ChatStatus.WAITING))
            radio.sendText(id, part, to, channel) { status, detail -> store.setStatus(key, status, detail) }
        }
    }

    private fun addMine(conversation: String, text: String): String {
        val key = "a" + radio.nextPacketId().toString(16)
        store.add(ChatMessage(key, conversation, "", text, clock(), mine = true, status = ChatStatus.WAITING))
        return key
    }

    // ---- Channels -------------------------------------------------------------------

    val gatewayChannel: Int get() = options.gatewayChannel()

    /** TAK traffic goes out on the primary channel: it must have a key of its own. */
    fun takAllowed(): Boolean =
        options.allowPublic() || radio.channels().firstOrNull { it.role == ChannelProtos.Channel.Role.PRIMARY }
            ?.let { ChannelKeys.protection(it, radio.channels()) == ChannelKeys.Protection.PRIVATE } ?: false

    private fun textAllowed(channel: Int): Boolean =
        options.allowPublic() || radio.channels().firstOrNull { it.index == channel }
            ?.let { ChannelKeys.protection(it, radio.channels()) == ChannelKeys.Protection.PRIVATE } ?: false

    /**
     * Whether TAK data comes from the team. On a channel that everybody can read, anybody could put
     * people and markers on the map, under any name. A private message says nothing about a channel:
     * what counts is where its sender was met.
     */
    fun takTrusted(from: UInt, channel: Int, privately: Boolean): Boolean = options.allowPublic() ||
        if (privately) radio.hasKey(from) && textAllowed(radio.nodeChannel(from)) else textAllowed(channel)

    /** Channel on which to reach one radio. */
    fun channelFor(node: UInt): Int = radio.nodeChannel(node)

    /** Why photos and files must not go to this conversation, or null. */
    fun fileRefusal(conversation: String): String? {
        val node = ChatText.nodeFromId(conversation)
        val channel = if (node != null) radio.nodeChannel(node) else channelOf(conversation) ?: return "Choisis un canal ou une personne."
        return when {
            node != null && radio.hasKey(node) || textAllowed(channel) -> null
            node != null -> "Les deux radios n'ont pas encore échangé leurs clés, et leur canal est public : tout le monde " +
                "pourrait le lire. Réessaie quand la personne aura été entendue."
            else -> "Le canal « ${channelName(channel)} » est public : tout le monde pourrait le lire. " +
                "Mets-lui une clé dans l'onglet Réglages."
        }
    }

    fun channelName(index: Int): String =
        radio.channels().firstOrNull { it.index == index }?.let { ChannelKeys.displayName(it) } ?: "Canal $index"

    private fun key(from: UInt, id: UInt) = ChatText.nodeId(from) + "-" + id.toString(16)
}

/** Shown whenever something is held back because everybody could read it. */
const val PUBLIC_CHANNEL = "Rien n'est parti par radio : le canal principal est public, tout le monde peut le lire. " +
    "Mets-lui une clé dans l'onglet Réglages, ou autorise TAK sur un canal public."

/** Shown once when TAK data comes from people outside the team. */
const val STRANGER_IGNORED = "Points TAK ignorés : ils arrivent par un canal public, où n'importe qui peut en envoyer. " +
    "Mets une clé au canal dans l'onglet Réglages, ou autorise TAK sur un canal public."
