package com.atakmap.android.pluginmeshtastic.meshtastic

import com.geeksville.mesh.MeshProtos.Position
import com.geeksville.mesh.MeshProtos.User
import com.geeksville.mesh.TelemetryProtos.DeviceMetrics
import com.geeksville.mesh.TelemetryProtos.Telemetry
import com.google.protobuf.InvalidProtocolBufferException
import java.util.concurrent.ConcurrentHashMap

/**
 * Every radio of the mesh and what is known about it: first the list the connected radio hands
 * over, then whatever each packet adds.
 */
class MeshNodes(private val clock: () -> Long = System::currentTimeMillis) {
    private val nodes = ConcurrentHashMap<UInt, MeshProtos.NodeInfo>()

    val all: List<MeshProtos.NodeInfo> get() = nodes.values.toList()

    operator fun get(id: UInt?): MeshProtos.NodeInfo? = if (id == null) null else nodes[id]

    fun clear() = nodes.clear()

    fun onFromRadio(message: MeshProtos.FromRadio) {
        message.nodeInfo?.let { onListed(it) }
        message.heard?.let { onHeard(it) }
        message.packet?.let { onContent(it) }
    }

    /** One line of the radio's own list. What it lacks is kept from before. */
    private fun onListed(info: MeshProtos.NodeInfo) {
        val old = nodes[info.id]
        nodes[info.id] = info.copy(
            lastHeard = maxOf(minOf(info.lastHeard, now()), old?.lastHeard ?: 0),
            rssi = if (info.hops == 0) old?.rssi else null,
            place = info.place ?: old?.place,
            battery = info.battery ?: old?.battery,
            voltage = info.voltage ?: old?.voltage)
    }

    private fun onHeard(heard: MeshProtos.Heard) = change(heard.from) {
        // The radio keeps packets while the phone is away, and not every radio has a clock.
        val at = if (heard.at in now() - OLDEST_PACKET..now()) heard.at else now()
        it.copy(lastHeard = maxOf(it.lastHeard, at), hops = heard.hops, snr = heard.snr, rssi = heard.rssi,
            viaInternet = heard.viaInternet)
    }

    private fun onContent(packet: MeshProtos.DataPacket) {
        val from = packet.from ?: return
        if (packet.bytes.isEmpty()) return
        try {
            when (packet.portNum) {
                MeshProtos.PORTNUMS_NODEINFO_APP -> {
                    val user = User.parseFrom(packet.bytes)
                    change(from) {
                        it.copy(longName = user.longName, shortName = user.shortName, hwModel = user.hwModel.name,
                            user = user, channel = packet.channel)
                    }
                }
                MeshProtos.PORTNUMS_POSITION_APP ->
                    placeOf(Position.parseFrom(packet.bytes))?.let { place -> change(from) { it.copy(place = place) } }
                MeshProtos.PORTNUMS_TELEMETRY_APP -> {
                    val telemetry = Telemetry.parseFrom(packet.bytes)
                    if (telemetry.hasDeviceMetrics()) change(from) {
                        it.copy(battery = batteryOf(telemetry.deviceMetrics) ?: it.battery,
                            voltage = voltageOf(telemetry.deviceMetrics) ?: it.voltage)
                    }
                }
            }
        } catch (_: InvalidProtocolBufferException) {
            // Somebody's private format on a standard port: nothing to learn from it.
        }
    }

    private fun change(id: UInt, edit: (MeshProtos.NodeInfo) -> MeshProtos.NodeInfo) {
        nodes.compute(id) { _, old -> edit(old ?: MeshProtos.NodeInfo(id, "", "")) }
    }

    private fun now() = clock() / 1000

    companion object {
        /** Seconds. An older time comes from a radio whose clock is wrong. */
        private const val OLDEST_PACKET = 7 * 86_400L

        /** Radius in metres of a position cut to no bits at all; each bit halves it. */
        private const val BLUR_WITHOUT_BITS = 23_905_788.0
        private const val BLUR_THAT_SHOWS = 100.0

        fun placeOf(position: Position): Place? {
            if (!position.hasLatitudeI() || !position.hasLongitudeI()) return null
            val bits = position.precisionBits
            val exact = bits !in 1..31 || BLUR_WITHOUT_BITS / (1L shl bits) < BLUR_THAT_SHOWS
            return Place.of(position.latitudeI * 1e-7, position.longitudeI * 1e-7, exact)
        }

        fun batteryOf(metrics: DeviceMetrics): Int? =
            if (metrics.hasBatteryLevel() && metrics.batteryLevel > 0) metrics.batteryLevel else null

        fun voltageOf(metrics: DeviceMetrics): Float? =
            if (metrics.hasVoltage() && metrics.voltage > 0) metrics.voltage else null
    }
}
