package com.atakmap.android.pluginmeshtastic.meshtastic

import com.geeksville.mesh.ConfigProtos.Config.DeviceConfig.RebroadcastMode
import com.geeksville.mesh.ConfigProtos.Config.DeviceConfig.Role
import com.geeksville.mesh.ConfigProtos.Config.LoRaConfig.ModemPreset
import com.geeksville.mesh.ConfigProtos.Config.LoRaConfig.RegionCode

/**
 * What each radio setting can be, in plain words. Which presets a region accepts follows the
 * region table of the firmware (RadioInterface.cpp, 2.8).
 */
object RadioOptions {
    class Choice<T>(val value: T, val label: String)

    private val regionLabels = linkedMapOf(
        RegionCode.EU_868 to "Europe 868 MHz",
        RegionCode.EU_433 to "Europe 433 MHz",
        RegionCode.EU_866 to "Europe 866 MHz (longue durée)",
        RegionCode.EU_N_868 to "Europe 868 MHz (bande étroite)",
        RegionCode.UA_433 to "Ukraine 433 MHz",
        RegionCode.RU to "Russie",
        RegionCode.US to "États-Unis 915 MHz",
        RegionCode.BR_902 to "Brésil 902 MHz",
        RegionCode.ANZ to "Australie / Nouvelle-Zélande 915 MHz",
        RegionCode.ANZ_433 to "Australie / Nouvelle-Zélande 433 MHz",
        RegionCode.NZ_865 to "Nouvelle-Zélande 865 MHz",
        RegionCode.CN to "Chine",
        RegionCode.JP to "Japon",
        RegionCode.KR to "Corée",
        RegionCode.TW to "Taïwan",
        RegionCode.IN to "Inde",
        RegionCode.NP_865 to "Népal 865 MHz",
        RegionCode.TH to "Thaïlande",
        RegionCode.MY_433 to "Malaisie 433 MHz",
        RegionCode.MY_919 to "Malaisie 919 MHz",
        RegionCode.SG_923 to "Singapour 923 MHz",
        RegionCode.PH_433 to "Philippines 433 MHz",
        RegionCode.PH_868 to "Philippines 868 MHz",
        RegionCode.PH_915 to "Philippines 915 MHz",
        RegionCode.KZ_433 to "Kazakhstan 433 MHz",
        RegionCode.KZ_863 to "Kazakhstan 863 MHz",
        RegionCode.LORA_24 to "Monde 2,4 GHz (radios spéciales)"
    )

    /** Regions that firmware older than 2.8 does not know. */
    private val recentRegions = setOf(RegionCode.EU_866, RegionCode.EU_N_868)

    fun regionLabel(region: RegionCode): String = when (region) {
        RegionCode.UNSET -> "Non réglée (la radio n'émet pas)"
        else -> regionLabels[region] ?: region.name
    }

    fun regions(recentFirmware: Boolean): List<Choice<RegionCode>> =
        regionLabels.filterKeys { recentFirmware || it !in recentRegions }.map { Choice(it.key, it.value) }

    private val presetLabels = linkedMapOf(
        ModemPreset.SHORT_TURBO to "Short Turbo : le plus rapide, portée la plus courte",
        ModemPreset.SHORT_FAST to "Short Fast : rapide, conseillé avec ATAK",
        ModemPreset.SHORT_SLOW to "Short Slow",
        ModemPreset.MEDIUM_TURBO to "Medium Turbo",
        ModemPreset.MEDIUM_FAST to "Medium Fast : équilibré",
        ModemPreset.MEDIUM_SLOW to "Medium Slow",
        ModemPreset.LONG_TURBO to "Long Turbo",
        ModemPreset.LONG_FAST to "Long Fast : réglage d'usine de Meshtastic",
        ModemPreset.LONG_MODERATE to "Long Moderate : longue portée, très lent",
        ModemPreset.LITE_FAST to "Lite Fast",
        ModemPreset.LITE_SLOW to "Lite Slow",
        ModemPreset.NARROW_FAST to "Narrow Fast",
        ModemPreset.NARROW_SLOW to "Narrow Slow",
        ModemPreset.LONG_SLOW to "Long Slow (ancien)",
        ModemPreset.VERY_LONG_SLOW to "Very Long Slow (ancien)",
        ModemPreset.TINY_FAST to "Tiny Fast",
        ModemPreset.TINY_SLOW to "Tiny Slow"
    )

    fun presetLabel(preset: ModemPreset): String = presetLabels[preset] ?: preset.name

    private val narrowEnough = listOf(
        ModemPreset.SHORT_FAST, ModemPreset.SHORT_SLOW, ModemPreset.MEDIUM_FAST, ModemPreset.MEDIUM_SLOW,
        ModemPreset.LONG_FAST, ModemPreset.LONG_MODERATE)

    /** Presets 500 kHz wide: they do not fit in the 250 kHz of EU 868. */
    private val wide = listOf(ModemPreset.SHORT_TURBO, ModemPreset.LONG_TURBO, ModemPreset.MEDIUM_TURBO)

    fun presets(region: RegionCode, recentFirmware: Boolean): List<Choice<ModemPreset>> {
        val allowed = when (region) {
            RegionCode.EU_866 -> listOf(ModemPreset.LITE_FAST, ModemPreset.LITE_SLOW)
            RegionCode.EU_N_868 -> listOf(ModemPreset.NARROW_FAST, ModemPreset.NARROW_SLOW)
            RegionCode.EU_868 -> narrowEnough
            RegionCode.UNSET -> listOf(ModemPreset.LONG_FAST)
            else -> narrowEnough + if (recentFirmware) wide else listOf(ModemPreset.SHORT_TURBO)
        }
        return presetLabels.filterKeys { it in allowed }.map { Choice(it.key, it.value) }
    }

    /** The preset to use after a change of region: the same one when it is allowed there. */
    fun presetFor(region: RegionCode, current: ModemPreset, recentFirmware: Boolean): ModemPreset {
        val allowed = presets(region, recentFirmware).map { it.value }
        return if (current in allowed) current
        else if (ModemPreset.SHORT_FAST in allowed) ModemPreset.SHORT_FAST
        else allowed.first()
    }

    /** Share of the time the region lets a radio transmit, or null when there is no limit. */
    fun dutyCycle(region: RegionCode): String? = when (region) {
        RegionCode.EU_868, RegionCode.EU_N_868, RegionCode.EU_433, RegionCode.UA_433, RegionCode.TH -> "10 %"
        RegionCode.EU_866 -> "2,5 %"
        else -> null
    }

    val hops: List<Choice<Int>> = (1..7).map {
        Choice(it, when (it) {
            1 -> "1 relais"
            3 -> "3 relais (conseillé)"
            else -> "$it relais"
        })
    }

    fun hopsLabel(count: Int) = if (count == 0) "aucun relais" else "$count relais"

    val powers: List<Choice<Int>> = listOf(Choice(0, "Maximum autorisé dans la région")) +
        listOf(27, 22, 20, 17, 14, 10, 5, 2).map { Choice(it, "$it dBm") }

    fun powerLabel(dbm: Int) = if (dbm == 0) "Maximum autorisé" else "$dbm dBm"

    val roles: List<Choice<Role>> = listOf(
        Choice(Role.TAK, "TAK : pour une radio reliée à ATAK, peu de trafic automatique"),
        Choice(Role.CLIENT, "Client : usage normal, relaie les messages"),
        Choice(Role.CLIENT_MUTE, "Client muet : ne relaie pas les autres"),
        Choice(Role.CLIENT_HIDDEN, "Client discret : émet le moins possible"),
        Choice(Role.CLIENT_BASE, "Base : relaie en priorité tes radios favorites"),
        Choice(Role.TRACKER, "Traceur : envoie surtout sa position"),
        Choice(Role.TAK_TRACKER, "Traceur TAK : envoie sa position au format ATAK"),
        Choice(Role.ROUTER, "Routeur : relais fixe en hauteur, seulement si bien placé"),
        Choice(Role.ROUTER_LATE, "Routeur tardif : relais de complément")
    )

    fun roleLabel(role: Role): String =
        roles.firstOrNull { it.value == role }?.label?.substringBefore(" :") ?: role.name

    val rebroadcasts: List<Choice<RebroadcastMode>> = listOf(
        Choice(RebroadcastMode.ALL, "Tout le monde : aide tout le réseau"),
        Choice(RebroadcastMode.LOCAL_ONLY, "Mes canaux seulement"),
        Choice(RebroadcastMode.KNOWN_ONLY, "Radios connues seulement"),
        Choice(RebroadcastMode.CORE_PORTNUMS_ONLY, "Messages standard seulement (coupe les données ATAK)"),
        Choice(RebroadcastMode.NONE, "Personne")
    )

    fun rebroadcastLabel(mode: RebroadcastMode): String =
        rebroadcasts.firstOrNull { it.value == mode }?.label?.substringBefore(" :")?.substringBefore(" (") ?: mode.name
}
