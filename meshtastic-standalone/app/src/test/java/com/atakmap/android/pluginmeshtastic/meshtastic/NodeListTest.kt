package com.atakmap.android.pluginmeshtastic.meshtastic

import com.geeksville.mesh.ConfigProtos.Config.LoRaConfig
import com.geeksville.mesh.ConfigProtos.Config.LoRaConfig.ModemPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/** What the Nodes tab says about each radio, and in which order. */
class NodeListTest {
    private val now = 1_800_000_000L // Friday 15 January 2027, 08:00 UTC
    private val utc = TimeZone.getTimeZone("UTC")

    private fun ago(seconds: Long) = NodeText.ago(now - seconds, now, utc)

    @Test fun timesReadLikeAPersonWouldSayThem() {
        assertEquals("à l'instant", ago(0))
        assertEquals("à l'instant", ago(59))
        assertEquals("il y a 1 min", ago(60))
        assertEquals("il y a 48 min", ago(48 * 60 + 30))
        assertEquals("il y a 1 h", ago(3600))
        assertEquals("il y a 7 h", ago(7 * 3600 + 1800))
        assertEquals("hier à 18:40", ago(13 * 3600 + 20 * 60))
        assertEquals("le 12 janvier", ago(3 * 86400))
        assertEquals("jamais entendu", NodeText.ago(0, now, utc))
    }

    @Test fun distancesAreRounded() {
        assertEquals("sur place", NodeText.distance(4.0))
        assertEquals("180 m", NodeText.distance(184.0))
        assertEquals("950 m", NodeText.distance(949.0))
        assertEquals("1 km", NodeText.distance(996.0))
        assertEquals("1,8 km", NodeText.distance(1830.0))
        assertEquals("12 km", NodeText.distance(12_300.0))
        assertEquals("env. 1,8 km", NodeText.distance(1830.0, exact = false))
    }

    @Test fun placesAreMeasured() {
        val paris = Place(48.8566, 2.3522)
        val lyon = Place(45.7640, 4.8357)
        assertEquals(391_500.0, paris.metersTo(lyon), 1500.0)
        assertEquals("au sud-est", NodeText.direction(paris.bearingTo(lyon)))
        assertEquals("au nord-ouest", NodeText.direction(lyon.bearingTo(paris)))
        assertEquals("au nord", NodeText.direction(359.0))
        assertEquals("au nord", NodeText.direction(3.0))
        assertEquals("à l'est", NodeText.direction(paris.bearingTo(Place(48.8566, 2.40))))
        assertEquals("à l'ouest", NodeText.direction(270.0))
        assertNull(Place.of(0.0, 0.0))
        assertNull(Place.of(91.0, 0.0))
        assertNull(Place.of(Double.NaN, 3.0))
    }

    @Test fun theSignalIsJudgedAgainstTheRadioMode() {
        // The same reception is comfortable in Long Fast and nearly lost in Short Fast.
        assertEquals("correct", SignalQuality.of(-10.5f, -17.5f).word)
        assertEquals("hors limite", SignalQuality.of(-10.5f, -7.5f).word)
        assertEquals(4, SignalQuality.of(9.5f, -7.5f).bars)
        assertEquals("bon", SignalQuality.of(9.5f, -7.5f).word)
        assertEquals(2, SignalQuality.of(-4f, -7.5f).bars)
        assertEquals("faible", SignalQuality.of(-4f, -7.5f).word)
        assertEquals(1, SignalQuality.of(-6.5f, -7.5f).bars)
        assertEquals("très faible", SignalQuality.of(-6.5f, -7.5f).word)
        assertEquals("17 dB", SignalQuality.of(9.5f, -7.5f).margin)
        assertEquals("aucune", SignalQuality.of(-10.5f, -7.5f).margin)
    }

    @Test fun eachModeHasItsOwnLimit() {
        fun limit(preset: ModemPreset) = RadioPace.of(LoRaConfig.newBuilder().setUsePreset(true).setModemPreset(preset).build()).snrLimit
        assertEquals(-7.5f, limit(ModemPreset.SHORT_FAST))
        assertEquals(-10f, limit(ModemPreset.SHORT_SLOW))
        assertEquals(-12.5f, limit(ModemPreset.MEDIUM_FAST))
        assertEquals(-17.5f, limit(ModemPreset.LONG_FAST))
        assertEquals(-20f, limit(ModemPreset.LONG_SLOW))
    }

    @Test fun numbersAreWrittenTheFrenchWay() {
        assertEquals("9,5 dB", NodeText.decibels(9.5f))
        assertEquals("−4 dB", NodeText.decibels(-4f))
        assertEquals("6,3 dB", NodeText.decibels(6.25f))
        assertEquals("0 dB", NodeText.decibels(-0.04f))
        assertEquals("−71 dBm", NodeText.power(-71))
        assertEquals("74 %", NodeText.battery(74))
        assertEquals("sur secteur", NodeText.battery(101))
    }

    @Test fun modelsAreWrittenAsOnTheBox() {
        assertEquals("Heltec V3", NodeText.hardware("HELTEC_V3"))
        assertEquals("T-Echo", NodeText.hardware("T_ECHO"))
        assertEquals("T-Beam", NodeText.hardware("TBEAM"))
        assertEquals("T-LoRa V2", NodeText.hardware("TLORA_V2"))
        assertEquals("RAK4631", NodeText.hardware("RAK4631"))
        assertEquals("Seeed Xiao S3", NodeText.hardware("SEEED_XIAO_S3"))
        assertNull(NodeText.hardware("UNSET"))
        assertNull(NodeText.hardware("UNRECOGNIZED"))
        assertNull(NodeText.hardware(""))
    }

    // ---- The list -------------------------------------------------------------------

    private fun info(id: UInt, name: String, ago: Long, hops: Int? = 0, snr: Float? = null, place: Place? = null,
                     battery: Int? = null, viaInternet: Boolean = false) =
        MeshProtos.NodeInfo(id, name, name.take(4), lastHeard = if (ago < 0) 0 else now - ago, hops = hops, snr = snr,
            place = place, battery = battery, viaInternet = viaInternet)

    private val here = Place(48.0, 2.0)
    private fun north(km: Double) = Place(48.0 + km / 111.195, 2.0)

    private val mesh = listOf(
        info(1u, "Moi", 0),
        info(2u, "Bravo", 120, snr = 9.5f, place = north(1.8), battery = 74),
        info(3u, "", 720, snr = -4f, place = north(3.1)),
        info(4u, "Charlie", 840, hops = 2, place = north(6.4), battery = 51),
        info(5u, "Relais col nord", 1860, snr = -6.5f, place = north(7.9), battery = 101),
        info(6u, "delta", 2880, hops = 1, battery = 18),
        info(7u, "Écho", 90_000, hops = null),
        info(8u, "Fox", -1, hops = null)
    )

    private fun list(order: NodeOrder = NodeOrder.HEARD, users: Map<UInt, AtakUser> = emptyMap()) =
        NodeList.of(mesh, 1u, order, now, here) { users[it] }

    private fun names(order: NodeOrder) = list(order).map { it.name }

    @Test fun oneselfIsNotInTheList() {
        assertEquals(7, list().size)
        assertTrue(names(NodeOrder.HEARD).none { it == "Moi" })
    }

    @Test fun theOrderFollowsWhatIsAsked() {
        assertEquals(listOf("Bravo", "!00000003", "Charlie", "Relais col nord", "delta", "Écho", "Fox"), names(NodeOrder.HEARD))
        // Direct ones first, the strongest on top; then the fewest relays; then those nothing is known about.
        assertEquals(listOf("Bravo", "!00000003", "Relais col nord", "delta", "Charlie", "Écho", "Fox"), names(NodeOrder.SIGNAL))
        assertEquals(listOf("Bravo", "!00000003", "Charlie", "Relais col nord", "delta", "Écho", "Fox"), names(NodeOrder.DISTANCE))
        assertEquals(listOf("!00000003", "Bravo", "Charlie", "delta", "Écho", "Fox", "Relais col nord"), names(NodeOrder.NAME))
    }

    @Test fun eachLineSaysWhatIsKnown() {
        val lines = list().associateBy { it.name }
        assertEquals("il y a 2 min, 1,8 km, batterie 74 %", lines.getValue("Bravo").summary(utc))
        assertEquals("il y a 31 min, 7,9 km, sur secteur", lines.getValue("Relais col nord").summary(utc))
        assertEquals("il y a 48 min, batterie 18 %", lines.getValue("delta").summary(utc))
        assertEquals("hier à 07:00", lines.getValue("Écho").summary(utc))
        assertEquals("jamais entendu", lines.getValue("Fox").summary(utc))
        assertEquals("9,5 dB", lines.getValue("Bravo").link)
        assertEquals("2 relais", lines.getValue("Charlie").link)
        assertEquals("1 relais", lines.getValue("delta").link)
        assertEquals("", lines.getValue("Écho").link)
        assertTrue(lines.getValue("Bravo").recent)
        assertTrue(!lines.getValue("Écho").recent)
    }

    @Test fun aNodeHeardByInternetSaysSo() {
        val line = NodeList.of(listOf(info(9u, "Loin", 60, hops = 0, viaInternet = true)), 1u, NodeOrder.HEARD, now, null) { null }.single()
        assertEquals("internet", line.link)
        assertEquals("Reçu par internet il y a 1 min", line.howHeard(utc))
    }

    @Test fun howItWasHeardIsSpelledOut() {
        val lines = list().associateBy { it.name }
        assertEquals("Entendu en direct il y a 2 min", lines.getValue("Bravo").howHeard(utc))
        assertEquals("Entendu par 2 relais il y a 14 min", lines.getValue("Charlie").howHeard(utc))
        assertEquals("Entendu hier à 07:00", lines.getValue("Écho").howHeard(utc))
        assertEquals("Jamais entendu par cette radio", lines.getValue("Fox").howHeard(utc))
    }

    @Test fun aNodeHeardDirectlyWithoutMeasureSaysDirect() {
        val line = NodeList.of(listOf(info(9u, "Près", 60, hops = 0)), 1u, NodeOrder.HEARD, now, null) { null }.single()
        assertEquals("en direct", line.link)
    }

    @Test fun anAtakUserLendsNameTeamAndPlace() {
        val user = AtakUser("ANDROID-4", "Charlie 1", "Yellow", north(6.0), now - 30)
        val line = list(users = mapOf(4u to user)).first { it.id == 4u }
        assertEquals("Charlie 1", line.name)
        assertEquals("Charlie", line.radioName)
        assertEquals("Yellow", line.team)
        assertEquals(6000.0, line.meters!!, 10.0)
        val silent = AtakUser("ANDROID-4", "Charlie 1", "Yellow", null, now - 30)
        assertEquals(6400.0, list(users = mapOf(4u to silent)).first { it.id == 4u }.meters!!, 10.0)
    }

    @Test fun theCountTellsWhoIsAround() {
        assertEquals("7 nœuds, 5 entendus depuis 1 h", NodeList.count(list()))
        assertEquals("1 nœud, entendu depuis 1 h", NodeList.count(list().take(1)))
        assertEquals("1 nœud, silencieux depuis 1 h", NodeList.count(list().takeLast(1)))
        assertEquals("2 nœuds, silencieux depuis 1 h", NodeList.count(list().takeLast(2)))
        assertEquals("2 nœuds, tous entendus depuis 1 h", NodeList.count(list().take(2)))
        assertEquals("Personne d'autre pour l'instant", NodeList.count(emptyList()))
    }
}
