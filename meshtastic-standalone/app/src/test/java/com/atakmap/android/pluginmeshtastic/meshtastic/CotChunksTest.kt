package com.atakmap.android.pluginmeshtastic.meshtastic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Random
import java.util.zip.GZIPOutputStream

class CotChunksTest {
    private var now = 1_000L
    private val chunks = CotChunks { now }

    private fun zip(bytes: ByteArray) = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()
    private fun packets(packed: ByteArray, each: Int = 180): List<ByteArray> {
        val pieces = packed.toList().chunked(each)
        return listOf("CHK_${pieces.size}_${packed.size}".toByteArray()) +
            pieces.mapIndexed { i, piece -> "${i}_".toByteArray() + piece.toByteArray() } + listOf("END".toByteArray())
    }
    private fun event(seed: Long, size: Int = 900): ByteArray {
        val random = Random(seed)
        return ("<event>" + (0 until size).map { 'a' + random.nextInt(26) }.joinToString("") + "</event>").toByteArray()
    }
    private fun receive(from: String, packets: List<ByteArray>) = packets.mapNotNull { chunks.onPacket(from, it) }.map { String(it) }

    @Test fun anEventInPiecesArrivesOnce() =
        assertEquals(listOf(String(event(1))), receive("2", packets(zip(event(1)))))

    @Test fun piecesMayComeInAnyOrderAndTwice() {
        val all = packets(zip(event(1)))
        val pieces = all.drop(1).dropLast(1)
        assertEquals(listOf(String(event(1))), receive("2", listOf(all[0]) + pieces.reversed().flatMap { if (it === pieces[0]) listOf(it) else listOf(it, it) }))
    }

    @Test fun twoPeopleAtOnceDoNotMix() {
        val a = packets(zip(event(1))); val b = packets(zip(event(2)))
        val got = a.indices.flatMap { i -> receive("2", listOf(a[i])) + receive("3", listOf(b[i])) }
        assertEquals(listOf(String(event(1)), String(event(2))), got)
    }

    @Test fun aSmallTransferCannotFillTheMemory() {
        val bomb = packets(zip(ByteArray(40 * 1024 * 1024)))
        assertEquals(emptyList<String>(), receive("2", bomb))
        assertNull(CotChunks.gunzip(zip(ByteArray(CotChunks.MAX_UNPACKED + 1))))
        assertEquals(CotChunks.MAX_UNPACKED, CotChunks.gunzip(zip(ByteArray(CotChunks.MAX_UNPACKED)))?.size)
    }

    @Test fun aTransferThatIsTooBigIsNotStarted() {
        val huge = event(1, 200_000)
        assertEquals(emptyList<String>(), receive("2", packets(zip(huge))))
    }

    @Test fun nonsenseIsIgnored() {
        for (header in listOf("CHK_", "CHK_1", "CHK_x_y", "CHK_0_0", "CHK_-1_5", "CHK_5_2", "CHK_2147483647_2147483647", "CHK_99999999999_1", "CHK_1_2_3"))
            assertEquals(header, emptyList<String>(), receive("2", listOf(header, "0_a", "END").map { it.toByteArray() }))
        receive("2", listOf("CHK_2_40".toByteArray()))
        for (piece in listOf("", "_", "x_a", "-1_a", "2_a", "99999999999_a", "abc"))
            assertNull(piece, chunks.onPacket("2", piece.toByteArray()))
        assertNull(CotChunks.gunzip("not compressed".toByteArray()))
        assertNull(CotChunks.gunzip(ByteArray(0)))
        assertNull(CotChunks.gunzip(zip(event(1)).copyOf(200)))
    }

    @Test fun piecesLargerThanAnnouncedEndTheTransfer() {
        val packed = zip(event(1))
        val lie = packets(packed).toMutableList().also { it[0] = "CHK_${it.size - 2}_${it.size}".toByteArray() }
        assertEquals(emptyList<String>(), receive("2", lie))
    }

    @Test fun anAbandonedTransferIsForgotten() {
        val all = packets(zip(event(1)))
        receive("2", all.take(2))
        now += CotChunks.SILENCE_MS + 1
        assertEquals("too late", emptyList<String>(), receive("2", all.drop(2)))
        assertEquals(listOf(String(event(1))), receive("2", all))
    }

    @Test fun manySendersDoNotAddUp() {
        for (i in 0 until 500) receive("$i", packets(zip(event(i.toLong()))).take(3))
        assertEquals(CotChunks.MAX_SENDERS, chunks.pending)
        assertEquals("the last ones go on", listOf(String(event(499))), receive("499", packets(zip(event(499))).drop(3)))
    }
}
