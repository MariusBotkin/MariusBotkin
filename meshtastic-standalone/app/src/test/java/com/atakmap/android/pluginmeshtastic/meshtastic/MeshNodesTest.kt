package com.atakmap.android.pluginmeshtastic.meshtastic

import com.geeksville.mesh.MeshProtos.Data
import com.geeksville.mesh.MeshProtos.FromRadio
import com.geeksville.mesh.MeshProtos.HardwareModel
import com.geeksville.mesh.MeshProtos.MeshPacket
import com.geeksville.mesh.MeshProtos.NodeInfo
import com.geeksville.mesh.MeshProtos.Position
import com.geeksville.mesh.MeshProtos.Routing
import com.geeksville.mesh.MeshProtos.User
import com.geeksville.mesh.Portnums.PortNum
import com.geeksville.mesh.TelemetryProtos.DeviceMetrics
import com.geeksville.mesh.TelemetryProtos.Telemetry
import com.google.protobuf.ByteString
import com.google.protobuf.MessageLite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the plugin remembers of each radio, from the very bytes the connected radio hands over. */
class MeshNodesTest {
    private val now = 1_800_000_000L
    private val nodes = MeshNodes { now * 1000 }
    private val bravo = 0xb0b0b0b0u

    private fun give(message: FromRadio) = nodes.onFromRadio(MeshProtos.FromRadio.parseFrom(message.toByteArray())!!)

    private fun listed(edit: NodeInfo.Builder.() -> Unit) = give(FromRadio.newBuilder().setNodeInfo(
        NodeInfo.newBuilder().setNum(bravo.toInt()).setUser(User.newBuilder().setLongName("Bravo").setShortName("BRAV"))
            .setLastHeard((now - 600).toInt()).apply(edit)).build())

    /** A packet from Bravo, heard directly unless [edit] says otherwise. */
    private fun heard(port: PortNum = PortNum.TEXT_MESSAGE_APP, content: MessageLite? = null, bitfield: Boolean = true,
                      from: UInt = bravo, edit: MeshPacket.Builder.() -> Unit = {}) {
        val data = Data.newBuilder().setPortnum(port).setPayload(content?.toByteString() ?: ByteString.copyFromUtf8("x"))
        if (bitfield) data.bitfield = 1
        give(FromRadio.newBuilder().setPacket(MeshPacket.newBuilder().setFrom(from.toInt()).setTo(-1).setId(7)
            .setDecoded(data).setHopStart(3).setHopLimit(3).setRxSnr(9.5f).setRxRssi(-71).setRxTime(now.toInt())
            .apply(edit)).build())
    }

    private val node get() = nodes[bravo]!!

    @Test fun theListOfTheRadioGivesWhatItKnows() {
        listed {
            snr = 6.25f
            hopsAway = 0
            position = Position.newBuilder().setLatitudeI(488584000).setLongitudeI(22945000).build()
            deviceMetrics = DeviceMetrics.newBuilder().setBatteryLevel(74).setVoltage(3.87f).build()
        }
        assertEquals("Bravo", node.longName)
        assertEquals(now - 600, node.lastHeard)
        assertEquals(6.25f, node.snr)
        assertNull("the list does not hold the received power", node.rssi)
        assertEquals(0, node.hops)
        assertEquals(48.8584, node.place!!.lat, 1e-6)
        assertEquals(74, node.battery)
        assertEquals(3.87f, node.voltage)
    }

    @Test fun theSignalOfARelayedNodeIsNotItsOwn() {
        listed { snr = 6.25f; hopsAway = 2 }
        assertEquals(2, node.hops)
        assertNull(node.snr)
    }

    @Test fun aNodeNeverHeardHasNoSignal() {
        listed { lastHeard = 0 }
        assertNull(node.hops)
        assertNull(node.snr)
        assertNull(node.battery)
        assertNull(node.place)
        assertEquals(0L, node.lastHeard)
    }

    @Test fun aPacketHeardDirectlyGivesTheSignal() {
        listed { snr = 1f; hopsAway = 1 }
        heard()
        assertEquals(9.5f, node.snr)
        assertEquals(-71, node.rssi)
        assertEquals(0, node.hops)
        assertEquals(now, node.lastHeard)
        assertEquals("the name stays", "Bravo", node.longName)
    }

    @Test fun aRelayedPacketGivesTheNumberOfRelaysOnly() {
        heard()
        heard { hopLimit = 1 }
        assertEquals(2, node.hops)
        assertNull(node.snr)
        assertNull(node.rssi)
    }

    @Test fun anOldRadioThatDoesNotSayItsStartIsNotCalledDirect() {
        heard(bitfield = false) { hopStart = 0; hopLimit = 2 }
        assertNull(node.hops)
        assertNull(node.snr)
        heard(bitfield = false) { hopStart = 0; hopLimit = 0 }
        assertNull(node.hops)
    }

    @Test fun aRecentRadioThatAllowsNoRelayIsDirect() {
        heard(bitfield = true) { hopStart = 0; hopLimit = 0 }
        assertEquals(0, node.hops)
        assertEquals(9.5f, node.snr)
    }

    @Test fun whatCameByInternetHasNoSignal() {
        heard { viaMqtt = true }
        assertTrue(node.viaInternet)
        assertNull(node.snr)
        heard()
        assertFalse(node.viaInternet)
        assertEquals(9.5f, node.snr)
    }

    @Test fun aPacketWithoutMeasureLeavesNone() {
        heard { clearRxRssi(); rxSnr = 0f }
        assertEquals(0, node.hops)
        assertNull(node.snr)
        assertNull(node.rssi)
    }

    @Test fun anAnswerCountsAsHeard() {
        heard(PortNum.ROUTING_APP, Routing.newBuilder().setErrorReason(Routing.Error.NONE).build())
        assertEquals(-71, node.rssi)
        assertEquals(now, node.lastHeard)
    }

    @Test fun aNodeNobodyNamedYetIsThere() {
        heard()
        assertEquals("", node.longName)
        assertEquals("", node.shortName)
        assertEquals(1, nodes.all.size)
    }

    @Test fun aNewNameKeepsTheRest() {
        listed { position = Position.newBuilder().setLatitudeI(488584000).setLongitudeI(22945000).build() }
        heard(PortNum.NODEINFO_APP, User.newBuilder().setLongName("Bravo 2").setShortName("BRA2")
            .setHwModel(HardwareModel.T_ECHO).build()) { channel = 1 }
        assertEquals("Bravo 2", node.longName)
        assertEquals("BRA2", node.shortName)
        assertEquals("T_ECHO", node.hwModel)
        assertEquals(1, node.channel)
        assertEquals(9.5f, node.snr)
        assertEquals(48.8584, node.place!!.lat, 1e-6)
    }

    @Test fun otherPacketsDoNotChangeTheChannel() {
        listed { channel = 2 }
        heard { channel = 0 }
        assertEquals(2, node.channel)
    }

    @Test fun aPositionIsKept() {
        heard(PortNum.POSITION_APP, Position.newBuilder().setLatitudeI(488584000).setLongitudeI(22945000).setPrecisionBits(32).build())
        assertEquals(2.2945, node.place!!.lon, 1e-6)
        assertTrue(node.place!!.exact)
        // A radio without a fix sends the rest, or zeros.
        heard(PortNum.POSITION_APP, Position.newBuilder().setTime(5).build())
        heard(PortNum.POSITION_APP, Position.newBuilder().setLatitudeI(0).setLongitudeI(0).build())
        assertEquals(48.8584, node.place!!.lat, 1e-6)
    }

    @Test fun aBlurredPositionIsKnownAsSuch() {
        heard(PortNum.POSITION_APP, Position.newBuilder().setLatitudeI(488584000).setLongitudeI(22945000).setPrecisionBits(13).build())
        assertFalse(node.place!!.exact)
    }

    @Test fun theBatteryOfTheOthersIsKept() {
        heard(PortNum.TELEMETRY_APP, Telemetry.newBuilder().setDeviceMetrics(
            DeviceMetrics.newBuilder().setBatteryLevel(51).setVoltage(3.7f)).build())
        assertEquals(51, node.battery)
        assertEquals(3.7f, node.voltage)
        heard(PortNum.TELEMETRY_APP, Telemetry.newBuilder().setTime(4).build())
        assertEquals(51, node.battery)
    }

    @Test fun damagedContentChangesNothing() {
        listed { }
        heard(PortNum.POSITION_APP, bitfield = true)
        heard(PortNum.TELEMETRY_APP)
        heard(PortNum.NODEINFO_APP)
        assertEquals("Bravo", node.longName)
        assertNull(node.place)
    }

    @Test fun theClockOfTheRadioIsUsedOnlyWhenItMakesSense() {
        heard { rxTime = (now - 300).toInt() }
        assertEquals("kept in the radio while the phone was away", now - 300, node.lastHeard)
        nodes.clear()
        heard { rxTime = 4000 }
        assertEquals(now, node.lastHeard)
        nodes.clear()
        heard { rxTime = (now + 90_000).toInt() }
        assertEquals(now, node.lastHeard)
        nodes.clear()
        heard { clearRxTime() }
        assertEquals(now, node.lastHeard)
        nodes.clear()
        listed { lastHeard = (now + 90_000).toInt() }
        assertEquals("a list from the future", now, node.lastHeard)
    }

    @Test fun theLastTimeNeverGoesBack() {
        heard()
        heard { rxTime = (now - 500).toInt() }
        assertEquals(now, node.lastHeard)
        listed { }
        assertEquals(now, node.lastHeard)
    }

    @Test fun aListReadAgainKeepsWhatItLacks() {
        heard()
        listed { snr = 9.5f; hopsAway = 0 }
        assertEquals(-71, node.rssi)
        assertEquals("Bravo", node.longName)
    }

    /** The radio reports channel 0 for it, which is not where its sender was met. */
    @Test fun aPrivatePacketIsKnownAsSuch() {
        fun privately(pki: Boolean) = MeshProtos.FromRadio.parseFrom(FromRadio.newBuilder().setPacket(MeshPacket.newBuilder()
            .setFrom(bravo.toInt()).setTo(1).setId(7).setPkiEncrypted(pki)
            .setDecoded(Data.newBuilder().setPortnum(PortNum.ATAK_PLUGIN))).build().toByteArray())!!.packet!!.privately
        assertTrue(privately(true))
        assertFalse(privately(false))
    }
}
