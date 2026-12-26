package com.atakmap.android.pluginmeshtastic.meshtastic

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/** A photo or a file on its way from one person to another. */
class SharedFile(val name: String, val photo: Boolean, val bytes: ByteArray) {

    /** Version, checksum of the rest, flags, name, content. Content that shrinks travels compressed. */
    fun pack(): ByteArray {
        val label = cleanName(name).toByteArray(Charsets.UTF_8)
        val small = deflate(bytes).takeIf { it.size < bytes.size }
        val flags = (if (photo) PHOTO else 0) or (if (small != null) DEFLATED else 0)
        val rest = byteArrayOf(flags.toByte(), label.size.toByte()) + label + (small ?: bytes)
        return ByteBuffer.allocate(HEAD + rest.size).put(VERSION).putInt(checksum(rest)).put(rest).array()
    }

    companion object {
        /** No file unpacks to more than this: a few kilobytes could otherwise fill the memory. */
        const val MAX_UNPACKED = 2 * 1024 * 1024
        private const val MAX_NAME = 60
        private const val VERSION: Byte = 1
        private const val HEAD = 5
        private const val PHOTO = 1
        private const val DEFLATED = 2

        /** Null when it is damaged or not understood. */
        fun unpack(blob: ByteArray): SharedFile? {
            if (blob.size < HEAD + 2 || blob[0] != VERSION) return null
            val rest = blob.copyOfRange(HEAD, blob.size)
            if (ByteBuffer.wrap(blob, 1, 4).getInt() != checksum(rest)) return null
            val flags = rest[0].toInt()
            val start = 2 + (rest[1].toInt() and 0xff)
            if (start > rest.size) return null
            val name = cleanName(String(rest, 2, start - 2, Charsets.UTF_8))
            val content = rest.copyOfRange(start, rest.size)
            val bytes = if (flags and DEFLATED != 0) inflate(content) ?: return null else content
            return SharedFile(name, flags and PHOTO != 0, bytes)
        }

        /** A plain file name: no folder, nothing a file system refuses, not too long. */
        fun cleanName(name: String): String {
            val last = name.substringAfterLast('/').substringAfterLast('\\')
            val safe = last.map { if (it.isISOControl() || it in "<>:\"|?*") '_' else it }.joinToString("").trim(' ', '.')
            if (safe.isEmpty()) return "fichier"
            val extension = safe.substringAfterLast('.', "").takeIf { it.length in 1..8 }?.let { ".$it" } ?: ""
            var stem = safe.removeSuffix(extension)
            while ((stem + extension).toByteArray(Charsets.UTF_8).size > MAX_NAME) {
                stem = stem.substring(0, stem.offsetByCodePoints(stem.length, -1))
            }
            return stem + extension
        }

        private fun checksum(bytes: ByteArray): Int = CRC32().apply { update(bytes) }.value.toInt()

        private fun deflate(bytes: ByteArray): ByteArray {
            val deflater = Deflater(Deflater.BEST_COMPRESSION)
            try {
                deflater.setInput(bytes)
                deflater.finish()
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
                return out.toByteArray()
            } finally {
                deflater.end()
            }
        }

        private fun inflate(bytes: ByteArray): ByteArray? {
            val inflater = Inflater()
            try {
                inflater.setInput(bytes)
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (!inflater.finished()) {
                    val n = inflater.inflate(buffer)
                    if (n == 0) return null
                    out.write(buffer, 0, n)
                    if (out.size() > MAX_UNPACKED) return null
                }
                return out.toByteArray()
            } catch (_: DataFormatException) {
                return null
            } finally {
                inflater.end()
            }
        }
    }
}
