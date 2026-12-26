package com.atakmap.android.pluginmeshtastic.meshtastic

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import kotlin.random.Random

class SharedFileTest {
    @Test fun aPhotoComesOutAsItWentIn() {
        val bytes = Random(1).nextBytes(9000)
        val back = SharedFile.unpack(SharedFile("Repère é.webp", true, bytes).pack())!!
        assertEquals("Repère é.webp", back.name)
        assertTrue(back.photo)
        assertArrayEquals(bytes, back.bytes)
    }

    @Test fun textFilesAreCompressed() {
        val gpx = (1..2000).joinToString("\n") { "<trkpt lat=\"48.${it}\" lon=\"2.${it * 7}\"/>" }.toByteArray()
        val packed = SharedFile("trace.gpx", false, gpx).pack()
        assertTrue("${gpx.size} -> ${packed.size}", packed.size < gpx.size / 3)
        val back = SharedFile.unpack(packed)!!
        assertFalse(back.photo)
        assertArrayEquals(gpx, back.bytes)
    }

    @Test fun damageIsNoticed() {
        val packed = SharedFile("a.txt", false, Random(2).nextBytes(500)).pack()
        for (at in listOf(0, 1, 2, 5, 12, packed.size - 1)) {
            val broken = packed.clone()
            broken[at] = (broken[at] + 1).toByte()
            assertNull("byte $at", SharedFile.unpack(broken))
        }
        assertNull(SharedFile.unpack(packed.copyOf(packed.size - 1)))
        assertNull(SharedFile.unpack(ByteArray(0)))
    }

    /** A name from the air must not choose where the file is written. */
    @Test fun namesCannotLeaveTheirFolder() {
        assertEquals("passwd", SharedFile.cleanName("../../etc/passwd"))
        assertEquals("b.txt", SharedFile.cleanName("a\\b.txt"))
        assertEquals("fichier", SharedFile.cleanName(".."))
        assertEquals("fichier", SharedFile.cleanName(""))
        assertEquals("a_b_.txt", SharedFile.cleanName("a:b\u0000.txt"))
        val long = SharedFile.cleanName("é".repeat(200) + ".gpx")
        assertTrue(long, long.endsWith(".gpx") && long.toByteArray().size <= 60)
        assertEquals("passwd", SharedFile.unpack(SharedFile("../../passwd", false, ByteArray(3)).pack())!!.name)
    }

    /** A few kilobytes that unpack into gigabytes would freeze ATAK. */
    @Test fun aCompressionBombIsRefused() {
        val zeros = ByteArray(SharedFile.MAX_UNPACKED + 1)
        val body = ByteArrayOutputStream().also { out -> DeflaterOutputStream(out).use { it.write(zeros) } }.toByteArray()
        val name = "x".toByteArray()
        val tail = byteArrayOf(2, name.size.toByte()) + name + body
        val crc = CRC32().apply { update(tail) }.value.toInt()
        val blob = byteArrayOf(1, (crc ushr 24).toByte(), (crc ushr 16).toByte(), (crc ushr 8).toByte(), crc.toByte()) + tail
        assertNull(SharedFile.unpack(blob))
    }
}
