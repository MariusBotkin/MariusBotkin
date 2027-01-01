package com.atakmap.android.pluginmeshtastic.meshtastic

import com.atakmap.android.pluginmeshtastic.meshtastic.ChannelKeys.Protection
import com.geeksville.mesh.ChannelProtos.Channel
import com.geeksville.mesh.ChannelProtos.ChannelSettings
import com.geeksville.mesh.ConfigProtos.Config.LoRaConfig
import com.google.protobuf.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelKeysTest {
    private fun channel(index: Int, key: ByteString, name: String = "x"): Channel = Channel.newBuilder().setIndex(index)
        .setRole(if (index == 0) Channel.Role.PRIMARY else Channel.Role.SECONDARY)
        .setSettings(ChannelSettings.newBuilder().setPsk(key).setName(name)).build()

    private fun protection(vararg channels: Channel) = ChannelKeys.protection(channels.last(), channels.toList())
    private fun bytes(vararg values: Int) = ByteString.copyFrom(ByteArray(values.size) { values[it].toByte() })

    @Test fun protectionFollowsTheFirmware() {
        assertEquals(Protection.NONE, protection(channel(0, ByteString.EMPTY)))
        assertEquals(Protection.NONE, protection(channel(0, bytes(0))))
        assertEquals(Protection.PUBLIC, protection(channel(0, bytes(1))))
        assertEquals(Protection.PUBLIC, protection(channel(0, bytes(5))))
        assertEquals(Protection.PRIVATE, protection(channel(0, ChannelKeys.random())))
        val default = ChannelKeys.parse("1PG7OiApB1nwvP+rz05pAQ==")!!
        assertEquals(16, default.size())
        assertEquals(Protection.PUBLIC, protection(channel(0, default)))
        // A secondary channel without a key borrows the primary one.
        assertEquals(Protection.PRIVATE, protection(channel(0, ChannelKeys.random()), channel(1, ByteString.EMPTY)))
        assertEquals(Protection.PUBLIC, protection(channel(0, bytes(1)), channel(1, ByteString.EMPTY)))
    }

    @Test fun passwordKeyIsTheOneOfTheOfficialPlugin() {
        // SHA-256 of "abc", from the standard.
        assertEquals("ungWv48Bz+pBQUDeXa4iI7ADYaOWF3qctBD/YfIAFa0=", ChannelKeys.format(ChannelKeys.fromPassword("abc")))
    }

    @Test fun keysAreParsedStrictly() {
        val key = ChannelKeys.random()
        assertEquals(key, ChannelKeys.parse(" " + ChannelKeys.format(key) + "\n"))
        assertNull(ChannelKeys.parse("bonjour"))
        assertNull(ChannelKeys.parse("AAAA"))
        assertNotEquals(ChannelKeys.random(), ChannelKeys.random())
    }

    @Test fun linkCarriesChannelsAndRadioMode() {
        val channels = listOf(channel(0, ChannelKeys.random(), "TAK"), channel(1, ChannelKeys.random(), "Logistique"),
            Channel.newBuilder().setIndex(2).setRole(Channel.Role.DISABLED).build())
        val lora = LoRaConfig.newBuilder().setRegion(LoRaConfig.RegionCode.EU_868).setUsePreset(true)
            .setModemPreset(LoRaConfig.ModemPreset.SHORT_FAST).setHopLimit(3).build()
        val link = ChannelLink.encode(channels, lora)
        assertTrue(link.startsWith("https://meshtastic.org/e/#"))
        assertTrue(!link.contains('+') && !link.contains('='))
        val read = ChannelLink.decode("  $link \n")!!
        assertEquals(channels.take(2).map { it.settings }, read.settings)
        assertEquals(lora, read.lora)
        assertEquals(false, read.addOnly)
        assertTrue(ChannelLink.decode("$link?add=true")!!.addOnly)
        assertTrue(ChannelLink.decode(link.replace("/e/#", "/e/?add=true#"))!!.addOnly)
    }

    @Test fun linkOfTheOfficialApp() {
        // The default channel of every radio, as printed in the Meshtastic documentation.
        val read = ChannelLink.decode("https://meshtastic.org/e/#CgMSAQESBggBQANIAQ")!!
        assertEquals(1, read.settings.size)
        assertEquals(bytes(1), read.settings[0].psk)
        assertEquals(3, read.lora!!.hopLimit)
    }

    @Test fun otherLinksAreRefused() {
        for (bad in listOf("", "https://example.com/#CgMSAQE", "https://meshtastic.org/e/#", "https://meshtastic.org/e/#***",
            "https://meshtastic.org/e/", "CgMSAQESBggBQANIAQ")) assertNull(bad, ChannelLink.decode(bad))
    }

    @Test fun aShortTeamPasswordIsRefused() {
        assertNotNull(ChannelKeys.passwordProblem(""))
        assertNotNull(ChannelKeys.passwordProblem("onze-lettre"))
        assertNull(ChannelKeys.passwordProblem("douze-lettre"))
    }

    /** Groups in groups, one byte each: reading a hundred thousand of them would crash ATAK. */
    @Test fun aLinkMadeToCrashIsRefused() {
        val groups = ByteArray(200_000) { if (it % 2 == 0) 0x9b.toByte() else 0x06 }
        assertNull(ChannelLink.decode("https://meshtastic.org/e/#" + java.util.Base64.getUrlEncoder().encodeToString(groups)))
    }
}
