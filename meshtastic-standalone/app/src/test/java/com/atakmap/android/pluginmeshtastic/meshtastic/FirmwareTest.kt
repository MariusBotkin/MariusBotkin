package com.atakmap.android.pluginmeshtastic.meshtastic

import org.junit.Assert.assertEquals
import org.junit.Test

class FirmwareTest {
    @Test
    fun takFormatFollowsTheVersion() {
        val expected = mapOf(
            "2.5.20.4c97351" to false, "2.7.9.70724be" to false, "2.7.22.96dd647" to false,
            "2.7.23.b246bcd" to true, "2.7.26.54e0d8d" to true, "2.8.0.abcdef0" to true, "2.10.1" to true, "3.0.0" to true,
            "2.8" to true, "" to false, null to false, "unknown" to false)
        assertEquals(expected, expected.mapValues { Firmware.needsTakV2(it.key) })
    }

    @Test
    fun newRegionsNeedFirmware28() {
        assertEquals(false, Firmware.atLeast("2.7.26.54e0d8d", 2, 8, 0))
        assertEquals(true, Firmware.atLeast("2.8.4.14bf6dc", 2, 8, 0))
    }
}
