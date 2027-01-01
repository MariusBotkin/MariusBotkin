package com.atakmap.android.pluginmeshtastic.meshtastic

/** What depends on the firmware version of the connected radio. */
internal object Firmware {
    fun atLeast(version: String?, major: Int, minor: Int, patch: Int): Boolean {
        val parts = version.orEmpty().split('.').map { it.toIntOrNull() }
        val wanted = listOf(major, minor, patch)
        for (i in wanted.indices) {
            val part = parts.getOrNull(i) ?: return false
            if (part != wanted[i]) return part > wanted[i]
        }
        return true
    }

    /**
     * Firmware 2.8 carries TAK traffic as TAKPacketV2. Firmware 2.7.23 to 2.7.26 still handles the
     * legacy TAKPacket itself, but it compresses the names into bytes that its own new UTF-8 check
     * refuses, and sends an empty packet. It passes TAKPacketV2 through untouched.
     */
    fun needsTakV2(version: String?): Boolean = atLeast(version, 2, 7, 23)
}
