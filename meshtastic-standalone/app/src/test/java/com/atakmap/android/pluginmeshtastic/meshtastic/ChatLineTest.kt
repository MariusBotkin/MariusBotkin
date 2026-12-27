package com.atakmap.android.pluginmeshtastic.meshtastic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/** The small print under a message, and the days between them. */
class ChatLineTest {
    private fun message(status: ChatStatus, detail: String = "", mine: Boolean = true, conversation: String = "c0",
                        file: String = "", photo: Boolean = false) =
        ChatMessage("k", conversation, if (mine) "" else "Bravo", "texte", 0, mine, status, detail, file, photo)

    private fun said(message: ChatMessage, size: Long? = null) = ChatLine.under(message, size)?.text
    private fun tone(message: ChatMessage) = ChatLine.under(message, null)?.tone

    @Test fun whatIWroteSaysHowFarItWent() {
        assertEquals("envoi…", said(message(ChatStatus.WAITING)))
        assertEquals("envoi, 42 %", said(message(ChatStatus.WAITING, "42 %")))
        assertEquals("envoyé", said(message(ChatStatus.SENT)))
        assertEquals("entendu par une autre radio", said(message(ChatStatus.RELAYED)))
        assertEquals("relayé, pas encore confirmé", said(message(ChatStatus.RELAYED, conversation = "!000000b0")))
        assertEquals("reçu", said(message(ChatStatus.DELIVERED)))
        assertEquals("reçu par 2 personnes", said(message(ChatStatus.DELIVERED, "reçu par 2 personnes")))
        assertEquals("envoyé, aucune autre radio entendue", said(message(ChatStatus.UNHEARD)))
        assertEquals("ATAK a été fermé avant la réponse", said(message(ChatStatus.UNKNOWN)))
    }

    @Test fun whatDidNotLeaveStandsOut() {
        assertEquals("Pas parti. Toucher pour renvoyer.", said(message(ChatStatus.FAILED)))
        assertEquals("Pas parti : refusé par la radio. Toucher pour renvoyer.", said(message(ChatStatus.FAILED, "refusé par la radio")))
        assertEquals(ChatLine.Tone.BAD, tone(message(ChatStatus.FAILED)))
        assertEquals(ChatLine.Tone.WARNING, tone(message(ChatStatus.UNHEARD)))
        assertEquals(ChatLine.Tone.PLAIN, tone(message(ChatStatus.SENT)))
    }

    @Test fun aTextFromSomebodyNeedsNoSmallPrint() {
        assertNull(said(message(ChatStatus.RECEIVED, mine = false)))
        assertNull(said(message(ChatStatus.RECEIVED, mine = false, file = "/x", photo = true), 5000))
    }

    @Test fun aFileSaysItsSizeAndWhatToDo() {
        val received = message(ChatStatus.RECEIVED, mine = false, file = "/x")
        assertEquals("4 Ko, toucher pour l'ouvrir dans ATAK", said(received, 4096))
        assertEquals("effacé du téléphone", said(received, null))
        assertEquals("effacée du téléphone", said(received.copy(photo = true), null))
        assertEquals("4 Ko, reçu par 1 personne", said(message(ChatStatus.DELIVERED, "reçu par 1 personne", file = "/x"), 4096))
    }

    @Test fun aFileOnItsWaySaysHowMuchIsHere() {
        assertEquals("31 morceaux sur 47", said(message(ChatStatus.RECEIVING, "31 morceaux sur 47", mine = false)))
        val stopped = ChatLine.under(message(ChatStatus.FAILED, "annulé par l'autre", mine = false), null)!!
        assertEquals("Réception arrêtée : annulé par l'autre", stopped.text)
        assertEquals(ChatLine.Tone.BAD, stopped.tone)
    }

    @Test fun aNewDayIsAnnounced() {
        val utc = TimeZone.getTimeZone("UTC")
        val now = 1_800_000_000_000L // Friday 15 January 2027, 08:00 UTC
        val hour = 3_600_000L
        assertNull("today needs no title at the top", ChatLine.day(null, now - hour, now, utc))
        assertEquals("Hier", ChatLine.day(null, now - 10 * hour, now, utc))
        assertEquals("Aujourd'hui", ChatLine.day(now - 10 * hour, now - hour, now, utc))
        assertNull(ChatLine.day(now - 2 * hour, now - hour, now, utc))
        assertEquals("mardi 12 janvier", ChatLine.day(null, now - 72 * hour, now, utc))
    }

    @Test fun teamColoursCanBeReadOnTheDarkBackground() {
        val teams = listOf("White", "Yellow", "Orange", "Magenta", "Red", "Maroon", "Purple", "Dark Blue", "Blue", "Cyan",
            "Teal", "Green", "Dark Green", "Brown")
        for (team in teams) for (background in listOf(0x1A1D1E, 0x24292B)) {
            val ratio = contrast(TeamColors.of(team), background)
            assertTrue("$team: $ratio", ratio >= 4.5)
        }
        assertEquals("each team keeps its own", teams.size, teams.map { TeamColors.of(it) }.distinct().size)
        assertEquals(TeamColors.of("Dark Blue"), TeamColors.of("dark blue"))
        assertEquals(TeamColors.of("White"), TeamColors.of(null))
        assertEquals(TeamColors.of("White"), TeamColors.of("?"))
    }

    private fun contrast(a: Int, b: Int): Double {
        fun light(color: Int): Double = listOf(16 to 0.2126, 8 to 0.7152, 0 to 0.0722).sumOf { (shift, weight) ->
            val c = (color shr shift and 0xFF) / 255.0
            weight * if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
        }
        val (high, low) = listOf(light(a), light(b)).sortedDescending()
        return (high + 0.05) / (low + 0.05)
    }
}
