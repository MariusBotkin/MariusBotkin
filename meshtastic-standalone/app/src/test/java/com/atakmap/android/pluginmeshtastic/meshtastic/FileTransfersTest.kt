package com.atakmap.android.pluginmeshtastic.meshtastic

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Several plugins on a simulated mesh that loses packets, in simulated time. */
class FileTransfersTest {
    private class Station(air: SimulatedAir, node: UInt) : SimulatedAir.Port(air, node), FileTransfers.Events {
        var badCopies = 0
        val progress = ArrayList<Int>()
        val ends = ArrayList<FileTransfers.End>()
        val received = ArrayList<ByteArray>()
        val problems = ArrayList<String>()
        val transfers = FileTransfers(this, this, this, Random(node.toInt()))

        override fun deliver(from: UInt, direct: Boolean, channel: Int, bytes: ByteArray) =
            transfers.onPacket(from, direct, channel, bytes)
        override fun onSending(id: Int, percent: Int) { progress.add(percent) }
        override fun onSendEnd(id: Int, end: FileTransfers.End) { ends.add(end) }
        override fun onReceiving(from: UInt, id: Int, direct: Boolean, channel: Int, have: BooleanArray) {
            progress.add(100 * have.count { it } / have.size)
        }
        override fun onReceived(from: UInt, id: Int, direct: Boolean, channel: Int, blob: ByteArray): Boolean =
            if (badCopies-- > 0) false else received.add(blob)
        override fun onReceiveStopped(from: UInt, id: Int, reason: String) { problems.add(reason) }
    }

    private fun SimulatedAir.station(node: UInt) = Station(this, node)

    private val photo = Random(9).nextBytes(10_000)
    private val pieces = 50

    @Test fun oneToOne() {
        val air = SimulatedAir(); val a = air.station(1u); val b = air.station(2u)
        a.transfers.send(77, photo, 2u, 0)
        air.run()
        assertArrayEquals(photo, b.received.single())
        assertEquals(FileTransfers.End(true, 1, ""), a.ends.single())
        assertEquals("nothing sent twice", pieces, air.data())
        assertEquals(a.progress.sorted(), a.progress)
        assertTrue("${b.progress}", b.progress.last() == 100 && b.progress.sorted() == b.progress)
    }

    @Test fun lostPiecesAreSentAgain() {
        for (seed in 1..40) {
            val air = SimulatedAir(seed).apply { loss(0.3) }
            val a = air.station(1u); val b = air.station(2u)
            a.transfers.send(77, photo, 2u, 0)
            air.run()
            assertArrayEquals("seed $seed", photo, b.received.single())
            assertTrue("seed $seed ${a.ends}", a.ends.single().ok)
            assertTrue("seed $seed: ${air.data()} pieces", air.data() < pieces * 2)
        }
    }

    /** Somebody without this plugin, or out of reach, must not cost half a minute of airtime. */
    @Test fun nobodyThereMeansAlmostNothingOnSimulatedAir() {
        val air = SimulatedAir(); val a = air.station(1u)
        a.transfers.send(77, photo, 2u, 0)
        a.transfers.send(78, photo, null, 0)
        air.run()
        assertEquals(2, a.ends.size)
        a.ends.forEach { assertTrue("$it", !it.ok && it.reason.contains("pas de réponse")) }
        assertEquals("only the first piece of each", 2, air.data())
        assertTrue("${air.onAir.size}", air.onAir.size <= 12)
    }

    @Test fun aWholeTeamGetsIt() {
        for (seed in 1..30) {
            val air = SimulatedAir(seed).apply { loss(0.2) }
            val a = air.station(1u)
            val team = (2u..6u).map { air.station(it) }
            a.transfers.send(77, photo, null, 3)
            air.run()
            team.forEach { assertArrayEquals("seed $seed node ${it.node}", photo, it.received.single()) }
            assertTrue("seed $seed ${a.ends}", a.ends.single().ok && a.ends.single().receivers == 5)
            assertTrue("seed $seed: ${air.data()} pieces", air.data() < pieces * 3)
        }
    }

    @Test fun somebodyWhoMissedTheStartCatchesUp() {
        val air = SimulatedAir(); val a = air.station(1u); air.station(2u); val late = air.station(3u)
        air.heard = { _, to, _ -> to != 3u || air.now > 8000 }
        a.transfers.send(77, photo, null, 0)
        air.run()
        assertArrayEquals(photo, late.received.single())
        assertEquals(2, a.ends.single().receivers)
    }

    @Test fun somebodyWhoLeavesDoesNotBlockTheOthers() {
        val air = SimulatedAir(); val a = air.station(1u); val b = air.station(2u); val gone = air.station(3u)
        air.heard = { from, to, _ -> (from != 3u && to != 3u) || air.now < 8000 }
        a.transfers.send(77, photo, null, 0)
        air.run()
        assertArrayEquals(photo, b.received.single())
        assertEquals(FileTransfers.End(true, 1, ""), a.ends.single())
        assertEquals(listOf("interrompu"), gone.problems)
    }

    @Test fun theLegalLimitStopsTheTransferAndItResumesLater() {
        val air = SimulatedAir(); val a = air.station(1u); val b = air.station(2u)
        a.transfers.send(77, photo, 2u, 0)
        air.after(9000) { a.refuse = "limite légale" }
        air.run(600)
        assertEquals(FileTransfers.End(false, 0, "limite légale"), a.ends.single())
        val before = air.data()
        assertTrue("$before", before in 5..45)
        a.refuse = null
        a.transfers.send(77, photo, 2u, 0)
        air.run(600)
        assertArrayEquals(photo, b.received.single())
        assertTrue(a.ends.last().ok)
        assertTrue("only what was missing: ${air.data()}", air.data() <= pieces + 2)
    }

    @Test fun aLostLinkToTheRadioIsWaitedFor() {
        val air = SimulatedAir(); val a = air.station(1u); val b = air.station(2u)
        a.transfers.send(77, photo, 2u, 0)
        air.after(6000) { a.ready = false }
        air.after(26_000) { a.ready = true }
        air.run()
        assertArrayEquals(photo, b.received.single())
        a.ready = false
        a.transfers.send(78, photo, 2u, 0)
        air.run()
        assertEquals(FileTransfers.End(false, 0, "la radio n'est plus connectée"), a.ends.last())
    }

    @Test fun cancelling() {
        val air = SimulatedAir(); val a = air.station(1u); val b = air.station(2u)
        a.transfers.send(77, photo, 2u, 0)
        a.transfers.send(78, photo, 2u, 0)
        air.after(9000) { a.transfers.cancel(77); a.transfers.cancel(78) }
        air.run()
        assertEquals(listOf("annulé", "annulé"), a.ends.map { it.reason })
        assertEquals(listOf("annulé par l'autre"), b.problems)
        assertTrue(b.received.isEmpty())
        assertTrue("${air.data()}", air.data() < pieces)
    }

    @Test fun aCancelledFileCanBeSentAgain() {
        val air = SimulatedAir(); val a = air.station(1u); val b = air.station(2u)
        a.transfers.send(77, photo, 2u, 0)
        air.after(9000) { a.transfers.cancel(77) }
        air.run(60)
        a.transfers.send(77, photo, 2u, 0)
        air.run()
        assertArrayEquals(photo, b.received.single())
        assertTrue(a.ends.last().ok)
    }

    @Test fun oneAtATime() {
        val air = SimulatedAir(); val a = air.station(1u); val b = air.station(2u)
        val second = Random(3).nextBytes(3000)
        a.transfers.send(77, photo, 2u, 0)
        a.transfers.send(78, second, 2u, 0)
        air.run()
        assertEquals(2, b.received.size)
        assertArrayEquals(second, b.received[1])
        val ids = air.onAir.filter { it.first == 1u }.map { it.second.id }
        assertEquals(ids.sorted(), ids)
    }

    @Test fun bothWaysAtOnce() {
        val air = SimulatedAir().apply { loss(0.1) }; val a = air.station(1u); val b = air.station(2u)
        val other = Random(4).nextBytes(8000)
        a.transfers.send(5, photo, 2u, 0)
        b.transfers.send(5, other, 1u, 0)
        air.run()
        assertArrayEquals(photo, b.received.single())
        assertArrayEquals(other, a.received.single())
    }

    @Test fun aFullRadioQueueSlowsTheSender() {
        val air = SimulatedAir(); val a = air.station(1u); val b = air.station(2u)
        a.transfers.send(77, photo, 2u, 0)
        air.after(5000) { a.waiting = 5 }
        var during = 0
        air.after(6000) { during = air.data() }
        air.after(25_000) { assertEquals(during, air.data()); a.waiting = 0 }
        air.run()
        assertArrayEquals(photo, b.received.single())
    }

    /** Whoever is on the channel can send anything; it must not fill the memory. */
    @Test fun nonsenseIsHarmless() {
        val air = SimulatedAir(); val b = air.station(2u)
        repeat(200) { b.transfers.onPacket(9u, false, 0, FilePacket.Data(it, 0, 255, ByteArray(200)).encode()) }
        assertTrue("${b.transfers.receiving}", b.transfers.receiving <= FileTransfers.MAX_INCOMING)
        b.transfers.onPacket(9u, false, 0, FilePacket.Data(199, 1, 3, ByteArray(200)).encode())
        b.transfers.onPacket(9u, false, 0, FilePacket.Need(5, 10, setOf(1)).encode())
        b.transfers.onPacket(9u, false, 0, FilePacket.Done(5).encode())
        b.transfers.onPacket(9u, false, 0, ByteArray(300))
        air.run()
        assertTrue(b.received.isEmpty())
        assertTrue(b.ends.isEmpty())
    }

    /** The pieces do not make the file that was announced: ask for all of them again. */
    @Test fun aFileThatDoesNotCheckIsFetchedAgain() {
        val air = SimulatedAir(); val a = air.station(1u); val b = air.station(2u)
        b.badCopies = 1
        a.transfers.send(77, photo, 2u, 0)
        air.run()
        assertArrayEquals(photo, b.received.single())
        assertTrue(a.ends.single().ok)
    }
}
