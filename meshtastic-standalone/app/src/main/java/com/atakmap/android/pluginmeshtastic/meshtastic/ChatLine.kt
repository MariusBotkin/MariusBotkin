package com.atakmap.android.pluginmeshtastic.meshtastic

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** What stands under a message in the Chat tab, and between two days. */
class ChatLine private constructor(val text: String, val tone: Tone) {
    enum class Tone { PLAIN, WARNING, BAD }

    companion object {
        /** [size] is that of the photo or file of this message, null when it is no longer there. */
        fun under(message: ChatMessage, size: Long?): ChatLine? {
            val state = if (message.mine) mine(message) else theirs(message)
            if (message.file.isEmpty()) return state
            if (size == null) return plain(if (message.photo) "effacée du téléphone" else "effacé du téléphone")
            if (message.photo) return state
            val weight = MeshFiles.kilobytes(size.toInt())
            return if (state == null) plain("$weight, toucher pour l'ouvrir dans ATAK") else ChatLine("$weight, ${state.text}", state.tone)
        }

        private fun plain(text: String) = ChatLine(text, Tone.PLAIN)

        private fun mine(message: ChatMessage): ChatLine = when (message.status) {
            ChatStatus.WAITING -> plain(if (message.detail.isEmpty()) "envoi…" else "envoi, ${message.detail}")
            ChatStatus.SENT -> plain("envoyé")
            ChatStatus.RELAYED -> plain(if (MeshChat.channelOf(message.conversation) != null) "entendu par une autre radio"
                else "relayé, pas encore confirmé")
            ChatStatus.DELIVERED -> plain(message.detail.ifEmpty { "reçu" })
            ChatStatus.UNHEARD -> ChatLine("envoyé, aucune autre radio entendue", Tone.WARNING)
            ChatStatus.FAILED -> ChatLine("Pas parti" + (if (message.detail.isEmpty()) "" else " : ${message.detail}") +
                ". Toucher pour renvoyer.", Tone.BAD)
            ChatStatus.UNKNOWN, ChatStatus.RECEIVED, ChatStatus.RECEIVING -> plain("ATAK a été fermé avant la réponse")
        }

        private fun theirs(message: ChatMessage): ChatLine? = when (message.status) {
            ChatStatus.RECEIVING -> plain(message.detail)
            ChatStatus.FAILED -> ChatLine("Réception arrêtée : ${message.detail}", Tone.BAD)
            else -> null
        }

        /** The title to put above a message when it is the first of its day. Times in milliseconds. */
        fun day(previous: Long?, time: Long, now: Long, zone: TimeZone = TimeZone.getDefault()): String? {
            fun dayOf(at: Long) = Calendar.getInstance(zone).apply { timeInMillis = at }
                .let { it.get(Calendar.YEAR) * 1000 + it.get(Calendar.DAY_OF_YEAR) }
            val day = dayOf(time)
            if (previous != null && dayOf(previous) == day) return null
            return when (day) {
                dayOf(now) -> if (previous == null) null else "Aujourd'hui"
                dayOf(now - 86_400_000L) -> "Hier"
                else -> SimpleDateFormat("EEEE d MMMM", Locale.FRANCE).apply { timeZone = zone }.format(Date(time))
            }
        }
    }
}

/** ATAK's team colours, lightened where the original cannot be read on a dark background. */
object TeamColors {
    private const val WHITE = 0xFFFFFFFF.toInt()

    private val colors = mapOf(
        "white" to WHITE, "yellow" to 0xFFF0D63C.toInt(), "orange" to 0xFFFFA64D.toInt(), "magenta" to 0xFFFF85F3.toInt(),
        "red" to 0xFFFF7468.toInt(), "maroon" to 0xFFD98C8C.toInt(), "purple" to 0xFFC797EA.toInt(),
        "dark blue" to 0xFF97A6FF.toInt(), "blue" to 0xFF6FB0FF.toInt(), "cyan" to 0xFF5FD4E8.toInt(),
        "teal" to 0xFF52C4B5.toInt(), "green" to 0xFF66DD66.toInt(), "dark green" to 0xFF86C186.toInt(),
        "brown" to 0xFFCFA680.toInt()
    )

    fun of(team: String?): Int = colors[team?.lowercase(Locale.ROOT)] ?: WHITE
}
