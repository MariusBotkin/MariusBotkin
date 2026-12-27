package com.atakmap.android.pluginmeshtastic.meshtastic

/** Events that a radio must not be able to bring into ATAK, or through it to a TAK Server. */
object MeshEvents {
    /** ATAK takes the place in such an event for our own position, as from a GPS on the network. */
    private const val EXTERNAL_GPS = "J.SELF"

    /** File offers and their receipts point to a network address: nothing a radio can serve. */
    private const val FILE_OFFER = "b-f-t"

    /** [self] is the uid of this device. Only this device may speak for it. */
    fun refused(type: String?, uid: String?, self: String?): Boolean =
        uid.isNullOrEmpty() || uid == EXTERNAL_GPS || type?.startsWith(FILE_OFFER) == true || isOurs(uid, self)

    /** Our position, or what ATAK names after it: "uid.SPI1" for a pointer, "uid-9-1-1" for an emergency. */
    private fun isOurs(uid: String, self: String?): Boolean =
        !self.isNullOrEmpty() && uid.startsWith(self) && uid.getOrNull(self.length) in listOf(null, '.', '-')
}
