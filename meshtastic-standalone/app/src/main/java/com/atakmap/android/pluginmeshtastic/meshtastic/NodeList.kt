package com.atakmap.android.pluginmeshtastic.meshtastic

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

enum class NodeOrder(val label: String) {
    HEARD("Derniers entendus"), SIGNAL("Meilleur signal"), DISTANCE("Plus proches"), NAME("Par nom")
}

/** How good a reception is, compared with the weakest one the radio mode can still read. */
class SignalQuality private constructor(val bars: Int, val word: String, val margin: String) {
    companion object {
        fun of(snr: Float, limit: Float): SignalQuality {
            val spare = snr - limit
            val margin = if (spare < 0) "aucune" else "${spare.toInt()} dB"
            return when {
                spare >= 10 -> SignalQuality(4, "bon", margin)
                spare >= 5 -> SignalQuality(3, "correct", margin)
                spare >= 2 -> SignalQuality(2, "faible", margin)
                spare >= 0 -> SignalQuality(1, "très faible", margin)
                // Read in another mode, before the settings were changed.
                else -> SignalQuality(0, "hors limite", margin)
            }
        }
    }
}

/** One radio in the Nodes tab. */
class NodeLine(val info: MeshProtos.NodeInfo, val user: AtakUser?, private val now: Long, here: Place?) {
    val id: UInt get() = info.id
    val radioName: String = info.longName.ifBlank { ChatText.nodeId(info.id) }
    /** The ATAK callsign when somebody uses ATAK behind this radio. */
    val name: String = user?.callsign ?: radioName
    val team: String? get() = user?.team
    /** ATAK's own reports are more precise and more frequent than those of the radio. */
    val place: Place? = user?.place ?: info.place
    val meters: Double? = if (here != null && place != null) here.metersTo(place) else null
    val bearing: Double? = if (here != null && place != null) here.bearingTo(place) else null
    val recent: Boolean get() = info.lastHeard > now - RECENT

    /** Quality of the direct link in the radio mode whose limit is given; null when there is none. */
    fun quality(limit: Float): SignalQuality? = info.snr?.let { SignalQuality.of(it, limit) }

    /** The signal, or what stands in the way of one. */
    val link: String get() {
        val hops = info.hops
        return when {
            info.viaInternet -> "internet"
            info.snr != null -> NodeText.decibels(info.snr)
            hops == null -> ""
            hops == 0 -> "en direct"
            else -> "$hops relais"
        }
    }

    fun ago(zone: TimeZone = TimeZone.getDefault()): String = NodeText.ago(info.lastHeard, now, zone)

    fun summary(zone: TimeZone = TimeZone.getDefault()): String = listOfNotNull(
        ago(zone),
        meters?.let { NodeText.distance(it, place?.exact == true) },
        info.battery?.let { if (it > 100) NodeText.battery(it) else "batterie ${NodeText.battery(it)}" }
    ).joinToString(", ")

    fun howHeard(zone: TimeZone = TimeZone.getDefault()): String {
        val hops = info.hops
        return when {
            info.lastHeard == 0L -> "Jamais entendu par cette radio"
            info.viaInternet -> "Reçu par internet "
            hops == null -> "Entendu "
            hops == 0 -> "Entendu en direct "
            else -> "Entendu par $hops relais "
        } + if (info.lastHeard == 0L) "" else ago(zone)
    }

    companion object {
        /** Seconds after which a radio counts as silent. */
        const val RECENT = 3600L
    }
}

object NodeList {
    fun of(nodes: List<MeshProtos.NodeInfo>, me: UInt?, order: NodeOrder, now: Long, here: Place?,
           user: (UInt) -> AtakUser?): List<NodeLine> {
        val byTime = compareByDescending<NodeLine> { it.info.lastHeard }.thenBy { it.id }
        return nodes.filter { it.id != me }.map { NodeLine(it, user(it.id), now, here) }.sortedWith(when (order) {
            NodeOrder.HEARD -> byTime
            NodeOrder.SIGNAL -> compareBy<NodeLine> { it.info.hops ?: Int.MAX_VALUE }
                .thenByDescending { it.info.snr ?: Float.NEGATIVE_INFINITY }.then(byTime)
            NodeOrder.DISTANCE -> compareBy<NodeLine> { it.meters ?: Double.MAX_VALUE }.then(byTime)
            NodeOrder.NAME -> compareBy<NodeLine> { plain(it.name) }.then(byTime)
        })
    }

    /** Accents and capitals do not count when names are sorted. */
    private fun plain(name: String) = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT)

    fun count(lines: List<NodeLine>): String {
        val recent = lines.count { it.recent }
        val since = "depuis 1 h"
        return when (lines.size) {
            0 -> "Personne d'autre pour l'instant"
            1 -> "1 nœud, " + (if (recent == 1) "entendu " else "silencieux ") + since
            else -> "${lines.size} nœuds, " + when (recent) {
                0 -> "silencieux "
                1 -> "1 entendu "
                lines.size -> "tous entendus "
                else -> "$recent entendus "
            } + since
        }
    }
}

/** Numbers about radios, written the way they are said. */
object NodeText {
    private const val DAY = 86_400L

    /** [at] and [now] in seconds. */
    fun ago(at: Long, now: Long, zone: TimeZone = TimeZone.getDefault()): String {
        if (at <= 0) return "jamais entendu"
        val passed = now - at
        fun date(pattern: String) = SimpleDateFormat(pattern, Locale.FRANCE).apply { timeZone = zone }.format(Date(at * 1000))
        fun dayOf(time: Long) = Calendar.getInstance(zone).apply { timeInMillis = time * 1000 }
            .let { it.get(Calendar.YEAR) * 1000 + it.get(Calendar.DAY_OF_YEAR) }
        return when {
            passed < 60 -> "à l'instant"
            passed < 3600 -> "il y a ${passed / 60} min"
            passed < DAY / 2 || dayOf(at) == dayOf(now) -> "il y a ${passed / 3600} h"
            dayOf(at) == dayOf(now - DAY) -> "hier à " + date("HH:mm")
            else -> "le " + date("d MMMM")
        }
    }

    fun distance(meters: Double, exact: Boolean = true): String {
        val text = when {
            meters < 10 -> "sur place"
            meters < 995 -> "${(meters / 10).roundToInt() * 10} m"
            meters < 9_950 -> decimal(meters / 1000) + " km"
            else -> "${(meters / 1000).roundToInt()} km"
        }
        return if (exact || meters < 10) text else "env. $text"
    }

    private val directions = listOf("au nord", "au nord-est", "à l'est", "au sud-est", "au sud", "au sud-ouest",
        "à l'ouest", "au nord-ouest")

    fun direction(bearing: Double): String = directions[(bearing / 45).roundToInt() % 8]

    fun decibels(value: Float): String = signed(value.toDouble()) + " dB"
    fun power(dbm: Int): String = signed(dbm.toDouble()) + " dBm"
    fun battery(level: Int): String = if (level > 100) "sur secteur" else "$level %"

    /** One decimal at most, none when it is zero, and a comma. */
    fun decimal(value: Double): String {
        val tenths = (value * 10).roundToLong()
        return if (tenths % 10 == 0L) "${tenths / 10}" else "${tenths / 10},${tenths % 10}"
    }

    private fun signed(value: Double): String {
        val size = decimal(abs(value))
        return if (value < 0 && size != "0") "−$size" else size
    }

    private val families = listOf("TBEAM" to "T-Beam", "TLORA" to "T-LoRa", "T_ECHO" to "T-Echo", "T_DECK" to "T-Deck",
        "T_WATCH" to "T-Watch")

    /** The model as its maker writes it, from the name in the protocol; null when it says nothing. */
    fun hardware(name: String): String? {
        if (name.isBlank() || name == "UNSET" || name == "UNRECOGNIZED" || name == "PRIVATE_HW") return null
        val family = families.firstOrNull { name.startsWith(it.first) }
        val rest = (if (family == null) name else name.removePrefix(family.first)).split('_').filter { it.isNotEmpty() }
        return (listOfNotNull(family?.second) + rest.map { word ->
            if (word.any { it.isDigit() }) word else word.lowercase(Locale.ROOT).replaceFirstChar { it.uppercase(Locale.ROOT) }
        }).joinToString(" ")
    }
}
