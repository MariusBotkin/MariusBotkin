package com.atakmap.android.pluginmeshtastic.meshtastic

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilePacketTest {
    private inline fun <reified T : FilePacket> again(packet: T): T = FilePacket.decode(packet.encode()) as T

    @Test fun everyKindSurvivesTheTrip() {
        val piece = ByteArray(FilePacket.CHUNK) { it.toByte() }
        val data = again(FilePacket.Data(-5, 254, 255, piece))
        assertEquals(-5, data.id)
        assertEquals(254, data.index)
        assertEquals(255, data.count)
        assertArrayEquals(piece, data.bytes)

        val ask = again(FilePacket.Ask(7, 12, listOf(0xa1b2c3d4u, 1u)))
        assertEquals(12, ask.count)
        assertEquals(listOf(0xa1b2c3d4u, 1u), ask.done)

        val need = again(FilePacket.Need(7, 255, setOf(0, 7, 8, 254)))
        assertEquals(setOf(0, 7, 8, 254), need.missing)
        assertEquals(9, again(FilePacket.Done(9)).id)
        assertEquals(9, again(FilePacket.Cancel(9)).id)
    }

    @Test fun everyPacketFitsInARadioFrame() {
        val biggest = listOf(
            FilePacket.Data(1, 0, 255, ByteArray(FilePacket.CHUNK)),
            FilePacket.Ask(1, 255, (1u..200u).toList()),
            FilePacket.Need(1, 255, (0..254).toSet())
        )
        biggest.forEach { assertTrue("${it.encode().size} bytes", it.encode().size <= 210) }
    }

    @Test fun anythingElseIsIgnored() {
        assertNull(FilePacket.decode(ByteArray(0)))
        assertNull(FilePacket.decode("bonjour tout le monde".toByteArray()))
        val good = FilePacket.Data(1, 0, 2, ByteArray(10)).encode()
        for (size in 0 until 8) assertNull("cut at $size", FilePacket.decode(good.copyOf(size)))
        assertNull("piece out of range", FilePacket.decode(FilePacket.Data(1, 5, 2, ByteArray(10)).encode()))
        assertNull("no piece at all", FilePacket.decode(FilePacket.Data(1, 0, 0, ByteArray(10)).encode()))
        assertNull("short list", FilePacket.decode(FilePacket.Need(1, 200, setOf(3)).encode().copyOf(10)))
    }
}
