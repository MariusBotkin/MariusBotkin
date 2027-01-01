package com.atakmap.android.pluginmeshtastic.meshtastic

import com.geeksville.mesh.AdminProtos.AdminMessage
import com.geeksville.mesh.ChannelProtos.Channel
import com.geeksville.mesh.ChannelProtos.ChannelSettings
import com.geeksville.mesh.ConfigProtos.Config
import com.geeksville.mesh.ConfigProtos.Config.DeviceConfig
import com.geeksville.mesh.ConfigProtos.Config.LoRaConfig
import com.geeksville.mesh.ConfigProtos.Config.LoRaConfig.ModemPreset
import com.geeksville.mesh.ConfigProtos.Config.LoRaConfig.RegionCode
import com.geeksville.mesh.MeshProtos.User

/**
 * The settings of one radio that the Settings tab can change. The tab edits a copy; nothing
 * reaches the radio until [adminMessages] is sent. Every message starts from what the radio
 * reported, so settings this plugin does not show are left as they are.
 */
data class RadioSettings(
    val owner: User,
    val device: DeviceConfig,
    val lora: LoRaConfig,
    /** The eight slots, in order; a free one has the role DISABLED. */
    val channels: List<Channel>
) {
    val primary: Channel? get() = channels.firstOrNull { it.role == Channel.Role.PRIMARY }

    // ---- Edits ----------------------------------------------------------------------

    fun withLora(edit: LoRaConfig.Builder.() -> Unit) = copy(lora = lora.toBuilder().apply(edit).build())
    fun withDevice(edit: DeviceConfig.Builder.() -> Unit) = copy(device = device.toBuilder().apply(edit).build())
    fun withOwner(edit: User.Builder.() -> Unit) = copy(owner = owner.toBuilder().apply(edit).build())

    /** Change of region: a preset that fits, no leftover frequency, legal airtime limit on. */
    fun withRegion(region: RegionCode, recentFirmware: Boolean) = withLora {
        if (region != this.region) {
            channelNum = 0
            overrideFrequency = 0f
            txPower = 0 // as much as the new region allows
        }
        this.region = region
        usePreset = true
        modemPreset = RadioOptions.presetFor(region, modemPreset, recentFirmware)
        overrideDutyCycle = false
        txEnabled = true
    }

    fun withPreset(preset: ModemPreset) = withLora {
        usePreset = true
        modemPreset = preset
    }

    /** The setup this plugin recommends for a radio used with ATAK. */
    fun withTeamProfile(callsign: String, recentFirmware: Boolean): RadioSettings {
        val region = if (lora.region == RegionCode.UNSET) RegionCode.EU_868 else lora.region
        val profile = withRegion(region, recentFirmware)
        val fast = RadioOptions.presets(region, recentFirmware).map { it.value }
        return profile.withLora {
            if (ModemPreset.SHORT_FAST in fast) modemPreset = ModemPreset.SHORT_FAST
            hopLimit = 3
        }.withDevice {
            role = DeviceConfig.Role.TAK
            rebroadcastMode = DeviceConfig.RebroadcastMode.LOCAL_ONLY
        }.withOwner {
            if (callsign.isNotBlank()) {
                longName = clip(callsign, MAX_LONG_NAME)
                shortName = clip(callsign, MAX_SHORT_NAME)
            }
        }
    }

    fun withChannel(channel: Channel) =
        copy(channels = channels.map { if (it.index == channel.index) channel else it })

    fun withoutChannel(index: Int) = withChannel(
        Channel.newBuilder().setIndex(index).setRole(Channel.Role.DISABLED)
            .setSettings(ChannelSettings.getDefaultInstance()).build())

    val freeSlot: Int? get() = channels.firstOrNull { it.role == Channel.Role.DISABLED }?.index

    /** Take over a share link. Returns null when there is no room for its channels. */
    fun withImport(link: ChannelLink.Import): RadioSettings? {
        if (link.addOnly) {
            var result = this
            for (settings in link.settings) {
                if (result.channels.any { it.role != Channel.Role.DISABLED &&
                        it.settings.name == settings.name && it.settings.psk == settings.psk }) continue
                val slot = result.freeSlot ?: return null
                result = result.withChannel(channel(slot, settings, Channel.Role.SECONDARY))
            }
            return result
        }
        val replaced = copy(channels = channels.mapIndexed { i, old ->
            val settings = link.settings.getOrNull(i)
            when {
                settings == null && old.role == Channel.Role.DISABLED -> old
                settings == null -> channel(i, ChannelSettings.getDefaultInstance(), Channel.Role.DISABLED)
                else -> channel(i, settings, if (i == 0) Channel.Role.PRIMARY else Channel.Role.SECONDARY)
            }
        })
        val shared = link.lora ?: return replaced
        // Only what the group must have in common; power and the legal limits stay local.
        return replaced.withLora {
            region = shared.region
            usePreset = shared.usePreset
            modemPreset = shared.modemPreset
            bandwidth = shared.bandwidth
            spreadFactor = shared.spreadFactor
            codingRate = shared.codingRate
            channelNum = shared.channelNum
            overrideFrequency = shared.overrideFrequency
            if (shared.hopLimit in 1..7) hopLimit = shared.hopLimit
            overrideDutyCycle = false
            txEnabled = true
        }
    }

    private fun channel(index: Int, settings: ChannelSettings, role: Channel.Role): Channel =
        Channel.newBuilder().setIndex(index).setSettings(settings).setRole(role).build()

    // ---- Comparing ------------------------------------------------------------------

    /** What changes from [old] to this, one line each, in the user's words. */
    fun changesFrom(old: RadioSettings): List<String> {
        val list = mutableListOf<String>()
        fun line(name: String, before: String, after: String) {
            if (before != after) list.add("$name : $before → $after")
        }
        line("Région", RadioOptions.regionLabel(old.lora.region), RadioOptions.regionLabel(lora.region))
        line("Mode radio", modeOf(old.lora), modeOf(lora))
        line("Portée du réseau", RadioOptions.hopsLabel(old.lora.hopLimit), RadioOptions.hopsLabel(lora.hopLimit))
        line("Puissance", RadioOptions.powerLabel(old.lora.txPower), RadioOptions.powerLabel(lora.txPower))
        if (old.lora.overrideDutyCycle != lora.overrideDutyCycle) {
            list.add("Limite légale de temps d'émission : " + if (lora.overrideDutyCycle) "ignorée" else "respectée")
        }
        if (old.lora.txEnabled != lora.txEnabled) list.add("Émission : " + if (lora.txEnabled) "activée" else "coupée")
        if (old.lora.channelNum != lora.channelNum || old.lora.overrideFrequency != lora.overrideFrequency) {
            list.add("Fréquence : " + if (lora.channelNum == 0 && lora.overrideFrequency == 0f) "automatique"
                else "comme dans le lien")
        }
        line("Rôle", RadioOptions.roleLabel(old.device.role), RadioOptions.roleLabel(device.role))
        line("Relais des messages", RadioOptions.rebroadcastLabel(old.device.rebroadcastMode),
            RadioOptions.rebroadcastLabel(device.rebroadcastMode))
        line("Nom", old.owner.longName, owner.longName)
        line("Nom court", old.owner.shortName, owner.shortName)
        for (channel in channels) {
            val before = old.channels.firstOrNull { it.index == channel.index } ?: continue
            if (!sameChannel(before, channel)) list.add(describe(before, channel))
        }
        return list
    }

    /**
     * What was asked for, once [now] was read back. "As much as allowed" is written as 0, and
     * the radio replaces it with the figure for its region.
     */
    fun settledIn(now: RadioSettings): RadioSettings {
        val settled = if (lora.txPower == 0) withLora { txPower = now.lora.txPower } else this
        return if (settled.changesFrom(now).isEmpty()) now else settled
    }

    private fun modeOf(lora: LoRaConfig) =
        if (lora.usePreset) RadioOptions.presetLabel(lora.modemPreset).substringBefore(" :") else "Personnalisé"

    private fun describe(before: Channel, after: Channel): String {
        val slot = "Canal ${after.index}"
        return when {
            after.role == Channel.Role.DISABLED -> "$slot « ${ChannelKeys.displayName(before)} » : supprimé"
            before.role == Channel.Role.DISABLED -> "$slot « ${ChannelKeys.displayName(after)} » : ajouté"
            before.settings.psk != after.settings.psk -> "$slot « ${ChannelKeys.displayName(after)} » : nouvelle clé"
            else -> "$slot : renommé « ${ChannelKeys.displayName(after)} »"
        }
    }

    // ---- Writing --------------------------------------------------------------------

    /** The messages that turn a radio set up like [old] into this, without the edit brackets. */
    fun adminMessages(old: RadioSettings): List<AdminMessage> {
        val list = mutableListOf<AdminMessage>()
        if (owner.longName != old.owner.longName || owner.shortName != old.owner.shortName) {
            list.add(AdminMessage.newBuilder().setSetOwner(owner).build())
        }
        for (channel in channels) {
            val before = old.channels.firstOrNull { it.index == channel.index }
            if (before == null || !sameChannel(before, channel)) {
                list.add(AdminMessage.newBuilder().setSetChannel(channel).build())
            }
        }
        if (device != old.device) {
            list.add(AdminMessage.newBuilder().setSetConfig(Config.newBuilder().setDevice(device)).build())
        }
        if (lora != old.lora) {
            list.add(AdminMessage.newBuilder().setSetConfig(Config.newBuilder().setLora(lora)).build())
        }
        return list
    }

    companion object {
        /** Limits of the firmware, in bytes. */
        const val MAX_LONG_NAME = 39
        const val MAX_SHORT_NAME = 4

        /** Two channels the radio would treat the same; it fills in some fields on its own. */
        fun sameChannel(a: Channel, b: Channel): Boolean =
            a.role == b.role && (a.role == Channel.Role.DISABLED ||
                (a.settings.name == b.settings.name && a.settings.psk == b.settings.psk &&
                    a.settings.uplinkEnabled == b.settings.uplinkEnabled &&
                    a.settings.downlinkEnabled == b.settings.downlinkEnabled &&
                    a.settings.useAead == b.settings.useAead))

        /** Shorten to a number of bytes without cutting a character. */
        fun clip(text: String, maxBytes: Int): String {
            val clean = text.trim()
            var end = clean.length
            while (end > 0 && ChatText.bytes(clean.substring(0, end)) > maxBytes) {
                end = clean.offsetByCodePoints(end, -1)
            }
            return clean.substring(0, end).trim()
        }

        /** What a radio reported, or null while a part is still missing. */
        fun of(owner: User?, device: DeviceConfig?, lora: LoRaConfig?, channels: Collection<Channel>): RadioSettings? {
            if (owner == null || device == null || lora == null || channels.none { it.role == Channel.Role.PRIMARY }) return null
            val byIndex = channels.associateBy { it.index }
            return RadioSettings(owner, device, lora, (0 until ChannelKeys.SLOTS).map {
                byIndex[it] ?: Channel.newBuilder().setIndex(it).setRole(Channel.Role.DISABLED)
                    .setSettings(ChannelSettings.getDefaultInstance()).build()
            })
        }
    }
}
