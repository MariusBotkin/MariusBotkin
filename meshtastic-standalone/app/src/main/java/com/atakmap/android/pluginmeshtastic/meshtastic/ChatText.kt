package com.atakmap.android.pluginmeshtastic.meshtastic

/** Text rules shared by the Chat tab and the ATAK gateway. */
object ChatText {
    /** Longest text the official Meshtastic apps put in one message, in UTF-8 bytes. */
    const val MAX_BYTES = 200

    /** A longer text is refused: it would hold the radio channel for too long. */
    const val MAX_PARTS = 5

    private const val SUFFIX_ROOM = 6 // " (1/5)"

    fun bytes(text: String): Int = text.toByteArray(Charsets.UTF_8).size

    /**
     * Cut a text into messages of at most [maxBytes] bytes, between words when possible and
     * never inside a character. Several parts are numbered "(1/3)".
     */
    fun split(text: String, maxBytes: Int = MAX_BYTES): List<String> {
        val clean = text.trim()
        if (clean.isEmpty()) return emptyList()
        if (bytes(clean) <= maxBytes) return listOf(clean)

        // Past nine parts the number itself takes more room; such a text is refused anyway.
        val room = maxBytes - SUFFIX_ROOM - 2
        val parts = mutableListOf<String>()
        var start = 0
        while (start < clean.length) {
            var end = start
            var size = 0
            var lastSpace = -1
            while (end < clean.length) {
                val codePoint = clean.codePointAt(end)
                val length = Character.charCount(codePoint)
                val width = bytes(clean.substring(end, end + length))
                if (size + width > room) break
                if (Character.isWhitespace(codePoint)) lastSpace = end
                size += width
                end += length
            }
            // Cut at the last space unless that would waste more than half of the message.
            if (end < clean.length && lastSpace > start + (end - start) / 2) end = lastSpace
            clean.substring(start, end).trim().takeIf { it.isNotEmpty() }?.let { parts.add(it) }
            start = end
        }
        return parts.mapIndexed { i, part -> "$part (${i + 1}/${parts.size})" }
    }

    /**
     * The messages as people without ATAK read them. They see the name of the radio, so the
     * callsign is added in front of every part when the radio does not already show it.
     */
    fun signed(callsign: String, radioShowsCallsign: Boolean, text: String): List<String> {
        if (callsign.isBlank() || radioShowsCallsign) return split(text)
        val prefix = prefix(callsign)
        return split(text, MAX_BYTES - bytes(prefix)).map { prefix + it }
    }

    fun prefix(callsign: String) = "$callsign: "

    /** "!a1b2c3d4", the name Meshtastic itself gives to a node number. */
    fun nodeId(node: UInt): String = "!" + node.toString(16).padStart(8, '0')

    fun nodeFromId(id: String?): UInt? =
        if (id != null && id.length == 9 && id[0] == '!') id.substring(1).toUIntOrNull(16) else null
}
