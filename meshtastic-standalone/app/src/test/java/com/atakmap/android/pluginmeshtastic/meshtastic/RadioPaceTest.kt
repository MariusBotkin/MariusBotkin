package com.atakmap.android.pluginmeshtastic.meshtastic

import com.geeksville.mesh.ConfigProtos.Config.LoRaConfig
import com.geeksville.mesh.ConfigProtos.Config.LoRaConfig.ModemPreset
import com.geeksville.mesh.ConfigProtos.Config.LoRaConfig.RegionCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioPaceTest {
    private fun pace(preset: ModemPreset, region: RegionCode = RegionCode.EU_868) =
        RadioPace.of(LoRaConfig.newBuilder().setUsePreset(true).setModemPreset(preset).setRegion(region).build())

    /** Checked against the LoRa airtime formula, 208 bytes of payload in a frame of 232. */
    @Test fun airtimeFollowsTheRadioMode() {
        assertEquals(188.0, pace(ModemPreset.SHORT_FAST).airtimeMs(208).toDouble(), 4.0)
        assertEquals(1994.0, pace(ModemPreset.LONG_FAST).airtimeMs(208).toDouble(), 30.0)
        assertTrue(pace(ModemPreset.SHORT_TURBO).chunkMs < pace(ModemPreset.SHORT_FAST).chunkMs)
    }

    @Test fun aCustomModeIsUnderstood() {
        val custom = RadioPace.of(LoRaConfig.newBuilder().setUsePreset(false).setSpreadFactor(7).setBandwidth(250)
            .setCodingRate(5).setRegion(RegionCode.EU_868).build())
        assertEquals(pace(ModemPreset.SHORT_FAST).chunkMs, custom.chunkMs)
        val narrow = RadioPace.of(LoRaConfig.newBuilder().setUsePreset(false).setSpreadFactor(7).setBandwidth(62)
            .setCodingRate(5).build())
        assertEquals(4.0, narrow.chunkMs / custom.chunkMs.toDouble(), 0.05)
    }

    @Test fun slowModesGetSmallerPhotos() {
        assertEquals(10 * 1024, pace(ModemPreset.SHORT_FAST).photoLimit)
        assertEquals(10 * 1024, pace(ModemPreset.MEDIUM_FAST).photoLimit)
        assertTrue("${pace(ModemPreset.LONG_FAST).photoLimit}", pace(ModemPreset.LONG_FAST).photoLimit in 5000..6200)
        assertEquals("too slow for a photo", 0, pace(ModemPreset.LONG_SLOW).photoLimit)
    }

    @Test fun filesStayWithinAThirdOfTheHour() {
        assertEquals(30 * 1024, pace(ModemPreset.SHORT_FAST).fileLimit)
        assertTrue("${pace(ModemPreset.LONG_FAST).fileLimit}", pace(ModemPreset.LONG_FAST).fileLimit in 8000..10_500)
        // 2.5 % of an hour is 90 seconds.
        val lite = pace(ModemPreset.LITE_FAST, RegionCode.EU_866)
        assertTrue(lite.fileLimit / FilePacket.CHUNK * lite.chunkMs < 30_000)
    }

    @Test fun legalShareOfTheHour() {
        assertEquals(10f, pace(ModemPreset.SHORT_FAST).dutyPercent)
        assertEquals(2.5f, pace(ModemPreset.LITE_FAST, RegionCode.EU_866).dutyPercent)
        assertEquals(100f, pace(ModemPreset.SHORT_FAST, RegionCode.US).dutyPercent)
        // 10 KB in Long Fast: about 107 seconds of an hour.
        assertEquals(3.0, pace(ModemPreset.LONG_FAST).hourPercent(10 * 1024).toDouble(), 0.2)
    }

    @Test fun unknownSettingsCountAsTheSlowDefault() {
        assertEquals(pace(ModemPreset.LONG_FAST).chunkMs, RadioPace.of(null).chunkMs)
    }
}
