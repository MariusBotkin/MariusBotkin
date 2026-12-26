package com.atakmap.android.pluginmeshtastic.meshtastic

import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Where a message stands. [code] is what the history file holds, [rank] orders the progress. */
enum class ChatStatus(val code: Char, private val rank: Int) {
    RECEIVED('r', 9),
    /** A file whose pieces are still coming in. */
    RECEIVING('i', 0),
    /** Handed to the radio, no news yet. */
    WAITING('w', 0),
    /** The radio has queued it for transmission. */
    SENT('s', 1),
    /** Nobody was heard relaying a message sent to a whole channel. Not a failure as such. */
    UNHEARD('u', 2),
    FAILED('f', 2),
    /** Another radio was heard repeating it. */
    RELAYED('m', 3),
    /** The recipient's radio confirmed it. */
    DELIVERED('d', 4),
    /** ATAK was closed before an answer came. */
    UNKNOWN('?', 1);

    fun canBecome(next: ChatStatus): Boolean = this != RECEIVED && next.rank > rank

    companion object {
        fun of(code: Char): ChatStatus = entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}

data class ChatMessage(
    /** Unique: sender node and packet id. */
    val key: String,
    val conversation: String,
    val author: String,
    val text: String,
    val time: Long,
    val mine: Boolean,
    val status: ChatStatus,
    val detail: String = "",
    /** Path of the photo or file this message is about, empty for a plain text. */
    val file: String = "",
    val photo: Boolean = false
)

/**
 * Message history, kept in one small text file so it survives an ATAK restart.
 * Conversations are "c0".."c7" for channels and "!a1b2c3d4" for one radio.
 */
class ChatStore(private val file: File?, private val limit: Int = 500) {
    fun interface Listener { fun onChatChanged() }

    private val messages = ArrayList<ChatMessage>()
    private val unread = HashMap<String, Int>()
    private val writer = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "meshtastic-chat").apply { isDaemon = true }
    }
    private var saveQueued = false

    @Volatile var listener: Listener? = null

    /** The conversation on screen: its messages are read as they arrive. */
    @Volatile var visible: String? = null
        set(value) {
            field = value
            if (value != null) markRead(value)
        }

    init {
        load()
    }

    /** Add a message; false when it is already there. */
    fun add(message: ChatMessage): Boolean {
        synchronized(this) {
            if (messages.any { it.key == message.key }) return false
            messages.add(message)
            while (messages.size > limit) messages.removeAt(0)
            if (!message.mine && message.conversation != visible) {
                unread[message.conversation] = (unread[message.conversation] ?: 0) + 1
            }
            queueSave()
        }
        listener?.onChatChanged()
        return true
    }

    fun setStatus(key: String, status: ChatStatus, detail: String = "") {
        synchronized(this) {
            val at = messages.indexOfLast { it.key == key }
            if (at < 0 || !messages[at].status.canBecome(status)) return
            messages[at] = messages[at].copy(status = status, detail = detail)
            queueSave()
        }
        listener?.onChatChanged()
    }

    /** Replace a message, if it is still there. Progress need not be written to the file each time. */
    fun update(key: String, save: Boolean = true, change: (ChatMessage) -> ChatMessage) {
        synchronized(this) {
            val at = messages.indexOfLast { it.key == key }
            if (at < 0) return
            val new = change(messages[at])
            if (new == messages[at]) return
            messages[at] = new
            if (save) queueSave()
        }
        listener?.onChatChanged()
    }

    @Synchronized
    fun conversation(id: String): List<ChatMessage> = messages.filter { it.conversation == id }

    /** Every conversation with messages, the most recent first. */
    @Synchronized
    fun conversations(): List<String> = messages.asReversed().map { it.conversation }.distinct()

    @Synchronized
    fun unread(id: String): Int = unread[id] ?: 0

    @Synchronized
    fun unreadTotal(): Int = unread.values.sum()

    fun markRead(id: String) {
        val changed = synchronized(this) { unread.remove(id) != null }
        if (changed) listener?.onChatChanged()
    }

    fun clear(id: String) {
        synchronized(this) {
            messages.removeAll { it.conversation == id }
            unread.remove(id)
            queueSave()
        }
        listener?.onChatChanged()
    }

    /** Write what is pending and stop. */
    fun close() {
        listener = null
        writer.shutdownNow()
        save()
    }

    private fun queueSave() {
        if (file == null || saveQueued || writer.isShutdown) return
        saveQueued = true
        writer.schedule({ save() }, 1, TimeUnit.SECONDS)
    }

    private fun save() {
        val target = file ?: return
        val lines = synchronized(this) {
            saveQueued = false
            messages.joinToString("\n") { encode(it) }
        }
        try {
            // Written aside first: a crash half way must not lose the history.
            val temporary = File(target.path + ".tmp")
            temporary.writeText(lines, Charsets.UTF_8)
            if (!temporary.renameTo(target)) {
                target.writeText(lines, Charsets.UTF_8)
                temporary.delete()
            }
        } catch (_: Exception) {
            // The conversation stays usable in memory.
        }
    }

    private fun load() {
        try {
            val source = file ?: return
            if (!source.isFile) return
            source.readLines(Charsets.UTF_8).mapNotNull { decode(it) }.takeLast(limit).forEach { messages.add(it) }
        } catch (_: Exception) {
            messages.clear()
        }
    }

    private fun encode(m: ChatMessage): String = listOf(
        m.key, m.conversation, m.time.toString(), if (m.mine) "1" else "0", m.status.code.toString(),
        m.author, m.text, m.detail, m.file, if (m.photo) "1" else "0"
    ).joinToString("\t") { escape(it) }

    private fun decode(line: String): ChatMessage? {
        val f = line.split('\t').map { unescape(it) }
        if (f.size != 10 && f.size != 8) return null // 8 until version 2.2
        val time = f[2].toLongOrNull() ?: return null
        val status = ChatStatus.of(f[4].firstOrNull() ?: '?')
        val message = ChatMessage(key = f[0], conversation = f[1], time = time, mine = f[3] == "1", status = status,
            author = f[5], text = f[6], detail = f[7], file = f.getOrElse(8) { "" }, photo = f.getOrNull(9) == "1")
        return when (status) {
            // Nobody is waiting for its answer any more, and the pieces of a file are gone.
            ChatStatus.WAITING -> message.copy(status = ChatStatus.UNKNOWN)
            ChatStatus.RECEIVING -> message.copy(status = ChatStatus.FAILED, detail = FileTransfers.INTERRUPTED)
            else -> message
        }
    }

    private fun escape(s: String) =
        s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r")

    private fun unescape(s: String): String {
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i++]
            if (c != '\\' || i >= s.length) {
                out.append(c)
                continue
            }
            when (val e = s[i++]) {
                't' -> out.append('\t')
                'n' -> out.append('\n')
                'r' -> out.append('\r')
                else -> out.append(e)
            }
        }
        return out.toString()
    }
}
