package com.atakmap.android.pluginmeshtastic.meshtastic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ChatStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private fun message(key: String, conversation: String = "c0", mine: Boolean = false, text: String = key,
                        status: ChatStatus = if (mine) ChatStatus.WAITING else ChatStatus.RECEIVED) =
        ChatMessage(key, conversation, "Alpha", text, 1000, mine, status)

    @Test fun historySurvivesARestart() {
        val file = File(folder.root, "chat.txt")
        val tricky = "ligne 1\nligne 2\tet \\n é 🚁"
        ChatStore(file).apply {
            add(message("a", text = tricky))
            add(message("b", mine = true))
            setStatus("b", ChatStatus.FAILED, "trop\tlong")
            add(message("c", mine = true))
            close()
        }
        val read = ChatStore(file).conversation("c0")
        assertEquals(listOf("a", "b", "c"), read.map { it.key })
        assertEquals(tricky, read[0].text)
        assertEquals("trop\tlong", read[1].detail)
        assertEquals("still in flight when ATAK closed", ChatStatus.UNKNOWN, read[2].status)
    }

    @Test fun photosAreFoundAgainAfterARestart() {
        val file = File(folder.root, "chat.txt")
        ChatStore(file).apply {
            add(message("a").copy(file = "/sdcard/atak/tools/meshtastic/a.webp", photo = true))
            add(message("b", status = ChatStatus.RECEIVING).copy(detail = "40 %"))
            close()
        }
        val read = ChatStore(file).conversation("c0")
        assertEquals("/sdcard/atak/tools/meshtastic/a.webp", read[0].file)
        assertTrue(read[0].photo)
        assertEquals("its pieces are gone", ChatStatus.FAILED to "interrompu", read[1].status to read[1].detail)
    }

    /** What version 2.2 wrote. */
    @Test fun historyOfTheFirstVersionIsKept() {
        val file = File(folder.root, "chat.txt").apply { writeText("k1\tc0\t1000\t0\tr\tAlpha\tBonjour\t") }
        val old = ChatStore(file).conversation("c0").single()
        assertEquals("Bonjour", old.text)
        assertEquals("", old.file)
    }

    @Test fun damagedHistoryDoesNotStopTheChat() {
        val file = File(folder.root, "chat.txt").apply { writeText("n'importe quoi\n\t\t\t\n") }
        val store = ChatStore(file)
        assertTrue(store.conversation("c0").isEmpty())
        assertTrue(store.add(message("a")))
    }

    @Test fun oldMessagesMakeRoom() {
        val store = ChatStore(null, limit = 3)
        ('a'..'e').forEach { store.add(message(it.toString())) }
        assertEquals(listOf("c", "d", "e"), store.conversation("c0").map { it.key })
    }

    @Test fun sameMessageIsKeptOnce() {
        val store = ChatStore(null)
        assertTrue(store.add(message("a")))
        assertFalse(store.add(message("a")))
    }

    @Test fun statusOnlyMovesForward() {
        val store = ChatStore(null)
        store.add(message("a", mine = true))
        store.setStatus("a", ChatStatus.SENT)
        store.setStatus("a", ChatStatus.DELIVERED)
        store.setStatus("a", ChatStatus.RELAYED)
        store.setStatus("a", ChatStatus.UNHEARD)
        assertEquals(ChatStatus.DELIVERED, store.conversation("c0")[0].status)
        store.add(message("b"))
        store.setStatus("b", ChatStatus.FAILED)
        assertEquals(ChatStatus.RECEIVED, store.conversation("c0")[1].status)
    }

    @Test fun unreadCounts() {
        val store = ChatStore(null)
        store.visible = "c0"
        store.add(message("a"))
        store.add(message("b", "!00000001"))
        store.add(message("c", "!00000001", mine = true))
        assertEquals(1, store.unreadTotal())
        assertEquals(1, store.unread("!00000001"))
        store.visible = "!00000001"
        assertEquals(0, store.unreadTotal())
    }
}
