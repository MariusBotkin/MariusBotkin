package com.atakmap.android.pluginmeshtastic.meshtastic

import java.util.PriorityQueue
import kotlin.random.Random

/** A mesh that loses packets, in simulated time. Short Fast in Europe unless told otherwise. */
class SimulatedAir(seed: Int = 1, val pace: RadioPace = RadioPace(7, 250f, 5, 10f)) {
    private class Due(val at: Long, val order: Long, val action: () -> Unit)

    private val due = PriorityQueue<Due>(compareBy<Due> { it.at }.thenBy { it.order })
    private var order = 0L
    private val random = Random(seed)
    private val ports = ArrayList<Port>()
    var now = 0L
        private set

    /** Whether a packet from one station reaches another. */
    var heard: (from: UInt, to: UInt, packet: FilePacket) -> Boolean = { _, _, _ -> true }
    val onAir = ArrayList<Pair<UInt, FilePacket>>()

    fun after(ms: Long, action: () -> Unit) {
        due.add(Due(now + ms, order++, action))
    }

    fun run(seconds: Int = 3600) {
        val end = now + seconds * 1000L
        while (due.isNotEmpty() && due.peek().at <= end) {
            val next = due.poll()!!
            now = next.at
            next.action()
        }
        now = end
    }

    fun loss(share: Double) {
        heard = { _, _, _ -> random.nextDouble() >= share }
    }

    fun data() = onAir.count { it.second is FilePacket.Data }

    /** The radio of one station. */
    abstract class Port(private val air: SimulatedAir, val node: UInt) : FileTransfers.Radio, FileTransfers.Loop {
        var ready = true
        var refuse: String? = null
        var waiting = 0

        init { air.ports.add(this) }

        abstract fun deliver(from: UInt, direct: Boolean, channel: Int, bytes: ByteArray)

        override fun now() = air.now
        override fun after(ms: Long, action: () -> Unit) = air.after(ms, action)
        override fun isReady() = ready
        override fun myNode(): UInt? = node
        override fun pace() = air.pace
        override fun relays() = true
        override fun backlog() = waiting
        override fun send(packet: FilePacket, to: UInt?, channel: Int, reliable: Boolean, onRefused: (String) -> Unit) {
            check(ready) { "sent while the radio is away" }
            refuse?.let { onRefused(it); return }
            val bytes = packet.encode()
            air.onAir.add(node to packet)
            for (other in air.ports) {
                if (other === this || (to != null && to != other.node)) continue
                // The radio itself repeats a reliable packet up to three times.
                if ((1..if (reliable) 3 else 1).none { air.heard(node, other.node, packet) }) continue
                air.after(air.pace.airtimeMs(bytes.size) + 50) { other.deliver(node, to != null, channel, bytes) }
            }
        }
    }
}
