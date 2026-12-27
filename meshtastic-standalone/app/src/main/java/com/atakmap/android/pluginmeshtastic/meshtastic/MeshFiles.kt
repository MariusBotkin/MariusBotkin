package com.atakmap.android.pluginmeshtastic.meshtastic

import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * Photos and small files in the Chat tab: what may be sent and where, how it shows in the
 * conversation, and where it is kept. [FileTransfers] does the moving.
 */
class MeshFiles(private val chat: MeshChat, private val radio: Radio, private val loop: FileTransfers.Loop,
                private val atak: MeshChat.Atak, private val folder: File,
                private val clock: () -> Long = System::currentTimeMillis) {
    interface Radio : FileTransfers.Radio {
        /** Share of the last hour this radio spent transmitting, null when it did not say. */
        fun airUsedPercent(): Float?
    }

    private val store get() = chat.store
    private val transfers = FileTransfers(radio, loop, Shown())

    val photoLimit: Int get() = radio.pace().photoLimit
    val fileLimit: Int get() = radio.pace().fileLimit

    /** Roughly how long sending [bytes] there takes when all goes well, in seconds. */
    fun secondsFor(conversation: String, bytes: Int): Int =
        radio.pace().secondsFor(bytes, radio.relays(), MeshChat.channelOf(conversation) != null)

    // ---- Sending --------------------------------------------------------------------

    /** Why this cannot be sent there now, or null. */
    fun problem(conversation: String, file: SharedFile): String? = problem(conversation, file.pack().size)

    /** Why nothing can be sent there, whatever its size, or null. */
    fun refusal(conversation: String): String? =
        if (!radio.isReady()) "La radio n'est pas connectée." else chat.fileRefusal(conversation)

    private fun problem(conversation: String, size: Int): String? {
        refusal(conversation)?.let { return it }
        val pace = radio.pace()
        if (size > pace.fileLimit + SPARE) return "Trop gros pour la radio : ${kilobytes(size)}, alors que ce mode radio " +
            "permet ${kilobytes(pace.fileLimit)} au plus."
        val used = radio.airUsedPercent() ?: 0f
        if (pace.dutyPercent < 100 && used + pace.hourPercent(size) * 1.15f > pace.dutyPercent) {
            return "Ta radio approche de la limite légale d'émission (${pace.dutyPercent.toInt()} % de chaque heure). " +
                "Réessaie plus tard, ou envoie quelque chose de plus petit."
        }
        return null
    }

    /** Send [file]. Returns why it cannot leave, or null. */
    fun send(conversation: String, file: SharedFile): String? {
        val blob = file.pack()
        problem(conversation, blob.size)?.let { return it }
        val saved = save(file) ?: return "Impossible d'enregistrer le fichier sur le téléphone."
        val id = Random.nextInt()
        store.add(ChatMessage(key(radio.myNode() ?: 0u, id), conversation, "", SharedFile.cleanName(file.name), clock(),
            mine = true, status = ChatStatus.WAITING, detail = "0 %", file = saved.path, photo = file.photo))
        start(id, blob, conversation)
        return null
    }

    /** Try again; whoever already has some pieces only gets the others. */
    fun resend(message: ChatMessage): String? {
        val bytes = try {
            File(message.file).readBytes()
        } catch (_: IOException) {
            return "Le fichier n'est plus sur ce téléphone."
        }
        val blob = SharedFile(message.text, message.photo, bytes).pack()
        problem(message.conversation, blob.size)?.let { return it }
        store.update(message.key) { it.copy(status = ChatStatus.WAITING, detail = "0 %") }
        start(idOf(message), blob, message.conversation)
        return null
    }

    private val received = ConcurrentHashMap<String, BooleanArray>()

    /** Which pieces of a file that is coming in are here; null when it is complete or not known any more. */
    fun pieces(message: ChatMessage): BooleanArray? = received[message.key]

    fun cancel(message: ChatMessage) = loop.after(0) { transfers.cancel(idOf(message)) }

    private fun start(id: Int, blob: ByteArray, conversation: String) {
        val node = ChatText.nodeFromId(conversation)
        val channel = if (node != null) chat.channelFor(node) else MeshChat.channelOf(conversation) ?: 0
        loop.after(0) { transfers.send(id, blob, node, channel) }
    }

    // ---- Receiving ------------------------------------------------------------------

    fun onPacket(from: UInt, direct: Boolean, channel: Int, bytes: ByteArray) =
        loop.after(0) { transfers.onPacket(from, direct, channel, bytes) }

    /** What the transfers do, told in the conversation. */
    private inner class Shown : FileTransfers.Events {
        private fun mine(id: Int) = key(radio.myNode() ?: 0u, id)

        override fun onSending(id: Int, percent: Int) =
            store.update(mine(id), save = false) { it.copy(status = ChatStatus.WAITING, detail = "$percent %") }

        override fun onSendEnd(id: Int, end: FileTransfers.End) = store.update(mine(id)) {
            val people = "reçu par ${end.receivers} personne" + if (end.receivers > 1) "s" else ""
            when {
                end.ok -> it.copy(status = ChatStatus.DELIVERED, detail = if (MeshChat.channelOf(it.conversation) != null) people else "")
                end.receivers > 0 -> it.copy(status = ChatStatus.FAILED, detail = "${end.reason}, $people")
                end.reason == FileTransfers.NO_ANSWER -> it.copy(status = ChatStatus.FAILED,
                    detail = "${end.reason} : hors de portée, ou sans cette version du plugin")
                else -> it.copy(status = ChatStatus.FAILED, detail = end.reason)
            }
        }

        override fun onReceiving(from: UInt, id: Int, direct: Boolean, channel: Int, have: BooleanArray) {
            val key = key(from, id)
            received[key] = have
            val here = have.count { it }
            store.add(ChatMessage(key, if (direct) ChatText.nodeId(from) else MeshChat.channelConversation(channel),
                chat.nameOfSender(from), "Fichier", clock(), mine = false, status = ChatStatus.RECEIVING))
            store.update(key, save = false) { it.copy(status = ChatStatus.RECEIVING,
                detail = "$here morceau${if (here > 1) "x" else ""} sur ${have.size}") }
        }

        override fun onReceived(from: UInt, id: Int, direct: Boolean, channel: Int, blob: ByteArray): Boolean {
            val file = SharedFile.unpack(blob) ?: return false
            received.remove(key(from, id))
            val saved = save(file)
            store.update(key(from, id)) {
                if (saved == null) it.copy(status = ChatStatus.FAILED, text = file.name, detail = "impossible d'enregistrer le fichier sur le téléphone")
                else it.copy(status = ChatStatus.RECEIVED, text = file.name, detail = "", file = saved.path, photo = file.photo, time = clock())
            }
            val conversation = if (direct) ChatText.nodeId(from) else MeshChat.channelConversation(channel)
            if (saved != null && store.visible != conversation) {
                atak.notifyMessage(conversation, chat.nameOfSender(from) + if (direct) "" else " · ${chat.channelName(channel)}",
                    if (file.photo) "a envoyé une photo" else "a envoyé le fichier ${file.name}")
            }
            return true
        }

        override fun onReceiveStopped(from: UInt, id: Int, reason: String) =
            store.update(key(from, id)) { it.copy(status = ChatStatus.FAILED, detail = reason) }
    }

    /** Written under its own name, or a numbered one: nothing is ever overwritten. */
    @Synchronized
    private fun save(file: SharedFile): File? {
        val name = SharedFile.cleanName(file.name)
        val stem = name.substringBeforeLast('.', name)
        val extension = name.removePrefix(stem)
        return try {
            folder.mkdirs()
            generateSequence(1) { it + 1 }.map { File(folder, if (it == 1) name else "$stem ($it)$extension") }
                .first { it.createNewFile() }.also { it.writeBytes(file.bytes) }
        } catch (_: IOException) {
            null
        }
    }

    private fun key(from: UInt, id: Int) = "f" + ChatText.nodeId(from) + "-" + id.toUInt().toString(16)
    private fun idOf(message: ChatMessage): Int = message.key.substringAfterLast('-').toUInt(16).toInt()

    companion object {
        /** The name and checksum come on top of the content. */
        private const val SPARE = 70

        fun duration(seconds: Int): String = when {
            seconds < 55 -> "environ ${(seconds + 9) / 10 * 10} secondes"
            seconds < 90 -> "environ 1 minute"
            else -> "environ ${(seconds + 30) / 60} minutes"
        }

        fun kilobytes(bytes: Int): String = if (bytes < 1024) "$bytes octets" else "${(bytes + 512) / 1024} Ko"
    }
}
