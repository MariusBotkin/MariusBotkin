package com.atakmap.android.pluginmeshtastic.meshtastic

import java.nio.BufferUnderflowException
import java.nio.ByteBuffer

/**
 * What two plugins say to each other to move a file over the mesh, on Meshtastic's port for
 * private applications (256). Every packet fits in one radio frame, with room for encryption.
 */
sealed class FilePacket(private val kind: Int) {
    /** Chosen by the sender; the same one again resumes a transfer. */
    abstract val id: Int

    /** One piece of the file. */
    class Data(override val id: Int, val index: Int, val count: Int, val bytes: ByteArray) : FilePacket(1)
    /** The sender wants to know what is missing. The radios in [done] need not answer. */
    class Ask(override val id: Int, val count: Int, val done: List<UInt>) : FilePacket(2)
    /** A receiver lists the pieces it does not have. */
    class Need(override val id: Int, val count: Int, val missing: Set<Int>) : FilePacket(3)
    /** A receiver has the whole file. */
    class Done(override val id: Int) : FilePacket(4)
    /** The sender gives up. */
    class Cancel(override val id: Int) : FilePacket(5)

    fun encode(): ByteArray {
        val out = ByteBuffer.allocate(LIMIT)
        out.put(MARK).put((VERSION shl 4 or kind).toByte()).putInt(id)
        when (this) {
            is Data -> out.put(index.toByte()).put(count.toByte()).put(bytes)
            is Ask -> {
                out.put(count.toByte())
                done.take(MAX_NAMED).forEach { out.putInt(it.toInt()) }
            }
            is Need -> {
                val bits = ByteArray((count + 7) / 8)
                missing.forEach { bits[it / 8] = (bits[it / 8].toInt() or (1 shl it % 8)).toByte() }
                out.put(count.toByte()).put(bits)
            }
            is Done, is Cancel -> {}
        }
        return out.array().copyOf(out.position())
    }

    companion object {
        /** Bytes of the file in one packet. */
        const val CHUNK = 200
        const val MAX_COUNT = 255
        private const val LIMIT = CHUNK + 8
        private const val MAX_NAMED = (LIMIT - 7) / 4
        private const val MARK = 0xAF.toByte()
        private const val VERSION = 1

        /** Null for anything that is not one of these packets. */
        fun decode(bytes: ByteArray): FilePacket? {
            if (bytes.size > LIMIT) return null
            val input = ByteBuffer.wrap(bytes)
            return try {
                if (input.get() != MARK) return null
                val head = input.get().toInt() and 0xff
                if (head shr 4 != VERSION) return null
                val id = input.getInt()
                when (head and 15) {
                    1 -> {
                        val index = input.byte()
                        val count = input.byte()
                        val piece = ByteArray(input.remaining()).also { input.get(it) }
                        if (index < count && piece.isNotEmpty()) Data(id, index, count, piece) else null
                    }
                    2 -> {
                        val count = input.byte()
                        val done = ArrayList<UInt>()
                        while (input.remaining() >= 4) done.add(input.getInt().toUInt())
                        if (count > 0) Ask(id, count, done) else null
                    }
                    3 -> {
                        val count = input.byte()
                        val bits = ByteArray((count + 7) / 8).also { input.get(it) }
                        Need(id, count, (0 until count).filterTo(HashSet()) { bits[it / 8].toInt() shr it % 8 and 1 == 1 })
                    }
                    4 -> Done(id)
                    5 -> Cancel(id)
                    else -> null
                }
            } catch (_: BufferUnderflowException) {
                null
            }
        }

        private fun ByteBuffer.byte(): Int = get().toInt() and 0xff
    }
}
