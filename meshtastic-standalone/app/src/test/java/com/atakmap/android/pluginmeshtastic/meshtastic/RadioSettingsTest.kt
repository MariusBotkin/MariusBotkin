package com.atakmap.android.pluginmeshtastic.meshtastic

import com.geeksville.mesh.AdminProtos.AdminMessage
import com.geeksville.mesh.AdminProtos.AdminMessage.PayloadVariantCase
import com.geeksville.mesh.ChannelProtos.Channel
import com.geeksville.mesh.ChannelProtos.ChannelSettings
import com.geeksville.mesh.ConfigProtos.Config.DeviceConfig
import com.geeksville.mesh.ConfigProtos.Config.LoRaConfig
import com.geeksville.mesh.ConfigProtos.Config.LoRaConfig.ModemPreset
import com.geeksville.mesh.ConfigProtos.Config.LoRaConfig.RegionCode
import com.geeksville.mesh.MeshProtos.User
import com.google.protobuf.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioSettingsTest {
    private val primary = Channel.newBuilder().setIndex(0).setRole(Channel.Role.PRIMARY)
        .setSettings(ChannelSettings.newBuilder().setPsk(ByteString.copyFrom(byteArrayOf(1)))).build()

    /** A radio out of the box, with one setting this plugin does not know about. */
    private val factory = RadioSettings.of(
        User.newBuilder().setId("!00000001").setLongName("Meshtastic 0001").setShortName("0001").setIsLicensed(true).build(),
        DeviceConfig.newBuilder().setNodeInfoBroadcastSecs(10800).build(),
        LoRaConfig.newBuilder().setUsePreset(true).setHopLimit(3).setTxEnabled(true).setSx126XRxBoostedGain(true).build(),
        listOf(primary))!!

    private fun RadioSettings.kinds(old: RadioSettings) = adminMessages(old).map { it.payloadVariantCase }

    @Test fun incompleteRadioIsNotShown() {
        assertNull(RadioSettings.of(null, factory.device, factory.lora, factory.channels))
        assertNull(RadioSettings.of(factory.owner, factory.device, null, factory.channels))
        assertNull(RadioSettings.of(factory.owner, factory.device, factory.lora, emptyList()))
        assertEquals(8, factory.channels.size)
    }

    @Test fun nothingChangedSendsNothing() {
        assertTrue(factory.adminMessages(factory).isEmpty())
        assertTrue(factory.changesFrom(factory).isEmpty())
    }

    @Test fun onlyWhatChangedIsSentAndTheRestIsKept() {
        val new = factory.withLora { hopLimit = 5 }
        val message: AdminMessage = new.adminMessages(factory).single()
        assertEquals(PayloadVariantCase.SET_CONFIG, message.payloadVariantCase)
        assertEquals(5, message.setConfig.lora.hopLimit)
        assertTrue("an unknown setting stays", message.setConfig.lora.sx126XRxBoostedGain)
        val renamed = factory.withOwner { longName = "Alpha" }
        assertTrue("a licensed owner stays licensed", renamed.adminMessages(factory).single().setOwner.isLicensed)
    }

    @Test fun teamProfile() {
        val new = factory.withTeamProfile("Équipe Alpha", true)
        assertEquals(RegionCode.EU_868, new.lora.region)
        assertEquals(ModemPreset.SHORT_FAST, new.lora.modemPreset)
        assertFalse(new.lora.overrideDutyCycle)
        assertEquals(DeviceConfig.Role.TAK, new.device.role)
        assertEquals(10800, new.device.nodeInfoBroadcastSecs)
        assertEquals("Équipe Alpha", new.owner.longName)
        assertEquals("Équ", new.owner.shortName)
        assertEquals(listOf(PayloadVariantCase.SET_OWNER, PayloadVariantCase.SET_CONFIG, PayloadVariantCase.SET_CONFIG),
            new.kinds(factory))
        val american = factory.withLora { region = RegionCode.US }
        assertEquals("a region already chosen is kept", RegionCode.US, american.withTeamProfile("A", true).lora.region)
    }

    @Test fun regionChangeStaysLegal() {
        val fast = factory.withLora {
            region = RegionCode.US
            modemPreset = ModemPreset.SHORT_TURBO
            channelNum = 20
            overrideDutyCycle = true
        }
        val europe = fast.withRegion(RegionCode.EU_868, true)
        assertEquals("too wide for Europe", ModemPreset.SHORT_FAST, europe.lora.modemPreset)
        assertEquals(0, europe.lora.channelNum)
        assertFalse(europe.lora.overrideDutyCycle)
        assertEquals(ModemPreset.NARROW_FAST, fast.withRegion(RegionCode.EU_N_868, true).lora.modemPreset)
        val medium = europe.withPreset(ModemPreset.MEDIUM_FAST).withRegion(RegionCode.UA_433, true)
        assertEquals("a preset that fits is kept", ModemPreset.MEDIUM_FAST, medium.lora.modemPreset)
    }

    @Test fun everyRegionHasItsPresets() {
        for (recent in listOf(true, false)) for (region in RadioOptions.regions(recent)) {
            val presets = RadioOptions.presets(region.value, recent).map { it.value }
            assertTrue(region.label, presets.isNotEmpty())
            assertTrue(RadioOptions.presetFor(region.value, ModemPreset.LONG_FAST, recent) in presets)
        }
        val europe = RadioOptions.presets(RegionCode.EU_868, true).map { it.value }
        assertTrue(europe.none { it.name.contains("TURBO") })
        assertTrue(RadioOptions.regions(false).none { it.value == RegionCode.EU_866 })
    }

    @Test fun channels() {
        val slot = factory.freeSlot!!
        assertEquals(1, slot)
        val added = factory.withChannel(Channel.newBuilder().setIndex(slot).setRole(Channel.Role.SECONDARY)
            .setSettings(ChannelSettings.newBuilder().setName("Logistique").setPsk(ChannelKeys.random())).build())
        assertEquals(listOf(PayloadVariantCase.SET_CHANNEL), added.kinds(factory))
        assertEquals(2, added.freeSlot)
        val removed = added.withoutChannel(slot)
        assertEquals(Channel.Role.DISABLED, removed.adminMessages(added).single().setChannel.role)
        assertTrue(removed.adminMessages(factory).isEmpty())
    }

    @Test fun importedLink() {
        val sender = factory.withTeamProfile("A", true).withLora { txPower = 27; overrideDutyCycle = true }
            .withChannel(primary.toBuilder().setSettings(ChannelSettings.newBuilder().setName("TAK").setPsk(ChannelKeys.random())).build())
        val link = ChannelLink.decode(ChannelLink.encode(sender.channels, sender.lora))!!
        val mine = factory.withLora { txPower = 10 }.withImport(link)!!
        assertEquals("TAK", mine.primary!!.settings.name)
        assertEquals(RegionCode.EU_868, mine.lora.region)
        assertEquals(ModemPreset.SHORT_FAST, mine.lora.modemPreset)
        assertEquals("my own power", 10, mine.lora.txPower)
        assertFalse("a link never lifts the legal limit", mine.lora.overrideDutyCycle)

        val more = ChannelLink.Import(link.settings, link.lora, addOnly = true)
        val added = factory.withImport(more)!!
        assertEquals(primary, added.primary)
        assertEquals("TAK", added.channels[1].settings.name)
        assertEquals("radio mode untouched", factory.lora, added.lora)
        assertEquals("already there", added, added.withImport(more))
        val full = (1..7).fold(factory) { s, i -> s.withChannel(Channel.newBuilder().setIndex(i).setRole(Channel.Role.SECONDARY)
            .setSettings(ChannelSettings.newBuilder().setName("c$i")).build()) }
        assertNull(full.withImport(more))
    }

    @Test fun changesAreReadable() {
        val new = factory.withRegion(RegionCode.EU_868, true).withLora { hopLimit = 4 }
        val lines = new.changesFrom(factory)
        assertTrue(lines.toString(), lines.any { it.startsWith("Région : ") && it.endsWith("Europe 868 MHz") })
        assertTrue(lines.contains("Portée du réseau : 3 relais → 4 relais"))
        val keyed = factory.withChannel(primary.toBuilder().setSettings(primary.settings.toBuilder().setPsk(ChannelKeys.random())).build())
        assertEquals(listOf("Canal 0 « Principal » : nouvelle clé"), keyed.changesFrom(factory))
    }

    @Test fun namesAreCutOnACharacter() {
        assertEquals("Équ", RadioSettings.clip("Équipe", 4))
        assertEquals("🚁", RadioSettings.clip("🚁🚁", 7))
        assertEquals("AB", RadioSettings.clip("  AB  ", 4))
    }
}
