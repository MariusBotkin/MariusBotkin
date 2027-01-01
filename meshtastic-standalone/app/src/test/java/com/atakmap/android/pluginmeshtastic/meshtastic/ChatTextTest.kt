package com.atakmap.android.pluginmeshtastic.meshtastic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTextTest {
    @Test fun shortTextIsLeftAlone() {
        assertEquals(listOf("Bien reçu"), ChatText.split("  Bien reçu "))
        assertTrue(ChatText.split("   ").isEmpty())
    }

    @Test fun exactlyFullMessageIsNotCut() {
        val text = "é".repeat(ChatText.MAX_BYTES / 2)
        assertEquals(listOf(text), ChatText.split(text))
    }

    @Test fun longTextIsCutBetweenWordsAndNumbered() {
        val words = (1..80).joinToString(" ") { "équipe$it" }
        val parts = ChatText.split(words)
        assertTrue(parts.size > 1)
        parts.forEachIndexed { i, part ->
            assertTrue(ChatText.bytes(part) <= ChatText.MAX_BYTES)
            assertTrue(part.endsWith(" (${i + 1}/${parts.size})"))
        }
        assertEquals(words, parts.joinToString(" ") { it.substringBeforeLast(" (") })
    }

    @Test fun emojiIsNeverCutInHalf() {
        val text = "🚁".repeat(120)
        val parts = ChatText.split(text)
        assertEquals(text, parts.joinToString("") { it.substringBeforeLast(" (") })
        parts.forEach { assertFalse(it.contains('\uFFFD')) }
    }

    @Test fun callsignIsOnEveryPartOnlyWhenNeeded() {
        val text = "mot ".repeat(100).trim()
        val parts = ChatText.signed("Alpha 2", false, text)
        assertTrue(parts.size > 1)
        parts.forEach {
            assertTrue(it.startsWith("Alpha 2: "))
            assertTrue(ChatText.bytes(it) <= ChatText.MAX_BYTES)
        }
        assertEquals(listOf("ok"), ChatText.signed("Alpha 2", true, "ok"))
        assertEquals(listOf("ok"), ChatText.signed("", false, "ok"))
    }

    @Test fun nodeNames() {
        assertEquals("!0000abcd", ChatText.nodeId(0xabcdu))
        assertEquals(0xfedcba98u, ChatText.nodeFromId("!fedcba98"))
        assertNull(ChatText.nodeFromId("ANDROID-1"))
        assertNull(ChatText.nodeFromId("!nothexxx"))
        assertNull(ChatText.nodeFromId(null))
    }
}
