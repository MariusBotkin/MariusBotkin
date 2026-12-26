package com.atakmap.android.pluginmeshtastic.meshtastic

/**
 * An ATAK chat message can go out twice: once in TAK format for the ATAK users, once as a
 * plain Meshtastic text for everybody else. A radio that understands both must show it once.
 *
 * Each arrival is matched with one arrival of the other kind, whichever comes first, so
 * someone who really writes "ok" twice is still heard twice.
 */
class ChatTwins(private val clock: () -> Long = System::currentTimeMillis) {
    companion object {
        const val WINDOW_MS = 3 * 60 * 1000L
    }

    /** One TAK message still waiting for its text; [ways] are the forms the text can take. */
    private class Tak(val node: UInt, val at: Long, val ways: MutableList<MutableList<String>>)
    private class Text(val node: UInt, val at: Long, val text: String)

    private val taks = mutableListOf<Tak>()
    private val texts = mutableListOf<Text>()

    /** A plain text arrived; true when the same message was already shown from its TAK form. */
    @Synchronized
    fun textIsRepeat(node: UInt, text: String): Boolean {
        expire()
        for (tak in taks) {
            if (tak.node != node) continue
            val way = tak.ways.firstOrNull { text in it } ?: continue
            way.remove(text)
            tak.ways.retainAll { it === way }
            if (way.isEmpty()) taks.remove(tak)
            return true
        }
        texts.add(Text(node, clock(), text))
        return false
    }

    /** A TAK chat message arrived; true when its text form was already shown. */
    @Synchronized
    fun takIsRepeat(node: UInt, callsign: String, text: String): Boolean {
        expire()
        val ways = listOf(
            ChatText.signed(callsign, true, text),
            ChatText.signed(callsign, false, text)
        ).filter { it.isNotEmpty() }
        for (way in ways) {
            val found = mutableListOf<Text>()
            for (part in way) {
                val seen = texts.firstOrNull { it.node == node && it.text == part && it !in found } ?: break
                found.add(seen)
            }
            if (found.size == way.size) {
                texts.removeAll(found)
                return true
            }
        }
        taks.add(Tak(node, clock(), ways.map { it.toMutableList() }.toMutableList()))
        return false
    }

    private fun expire() {
        val limit = clock() - WINDOW_MS
        taks.removeAll { it.at < limit }
        texts.removeAll { it.at < limit }
    }
}
