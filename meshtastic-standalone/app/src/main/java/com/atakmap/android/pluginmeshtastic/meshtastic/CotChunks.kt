package com.atakmap.android.pluginmeshtastic.meshtastic

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPInputStream

/**
 * Events the older plugins send in numbered pieces: "CHK_count_size", "index_data"..., "END".
 * Each sender has a place of its own, and none can take more than a fixed amount of memory.
 */
class CotChunks(private val clock: () -> Long = System::currentTimeMillis) {
    private class Transfer(count: Int, val size: Int, var lastAt: Long) {
        val pieces = arrayOfNulls<ByteArray>(count)
        val received get() = pieces.sumOf { it?.size ?: 0 }
    }

    private val transfers = HashMap<String, Transfer>()

    val pending: Int @Synchronized get() = transfers.size

    /** The whole event, unpacked, once its last piece is here; null otherwise. */
    @Synchronized
    fun onPacket(from: String?, data: ByteArray): ByteArray? {
        val sender = from ?: ""
        val now = clock()
        transfers.values.removeAll { now - it.lastAt > SILENCE_MS }
        when {
            data.size < HEADER_LIMIT && String(data, Charsets.UTF_8).startsWith(HEADER) -> start(sender, String(data, Charsets.UTF_8), now)
            data.contentEquals(END) -> transfers.remove(sender)
            else -> return piece(sender, data, now)
        }
        return null
    }

    private fun start(sender: String, header: String, now: Long) {
        transfers.remove(sender)
        val numbers = header.removePrefix(HEADER).split('_').map { it.toIntOrNull() ?: return }
        if (numbers.size != 2) return
        val (count, size) = numbers
        if (size !in 1..MAX_PACKED || count !in 1..size) return
        if (transfers.size >= MAX_SENDERS) transfers.entries.minByOrNull { it.value.lastAt }?.let { transfers.remove(it.key) }
        transfers[sender] = Transfer(count, size, now)
    }

    private fun piece(sender: String, data: ByteArray, now: Long): ByteArray? {
        val transfer = transfers[sender] ?: return null
        val mark = data.take(INDEX_LIMIT).indexOf('_'.code.toByte())
        if (mark < 1) return null
        val index = String(data, 0, mark, Charsets.UTF_8).toIntOrNull() ?: return null
        if (index !in transfer.pieces.indices) return null
        transfer.pieces[index] = data.copyOfRange(mark + 1, data.size)
        transfer.lastAt = now
        if (transfer.received > transfer.size) {
            transfers.remove(sender)
            return null
        }
        if (transfer.pieces.any { it == null }) return null
        transfers.remove(sender)
        if (transfer.received != transfer.size) return null
        val packed = ByteArrayOutputStream(transfer.size)
        transfer.pieces.forEach { packed.write(it!!) }
        return gunzip(packed.toByteArray())
    }

    companion object {
        /** Compressed: some 360 packets on the air. */
        const val MAX_PACKED = 64 * 1024
        /** A few kilobytes can unpack to a thousand times their size. */
        const val MAX_UNPACKED = 1024 * 1024
        const val MAX_SENDERS = 8
        const val SILENCE_MS = 120_000L
        private const val HEADER = "CHK_"
        private const val HEADER_LIMIT = 50
        private const val INDEX_LIMIT = 10
        private val END = "END".toByteArray()

        /** Null when it is damaged, or larger than any event. */
        fun gunzip(bytes: ByteArray): ByteArray? = try {
            GZIPInputStream(ByteArrayInputStream(bytes)).use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    if (out.size() > MAX_UNPACKED) return null
                }
                out.toByteArray()
            }
        } catch (_: IOException) {
            null
        }
    }
}
