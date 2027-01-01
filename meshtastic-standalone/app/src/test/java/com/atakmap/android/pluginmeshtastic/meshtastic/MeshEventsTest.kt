package com.atakmap.android.pluginmeshtastic.meshtastic

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MeshEventsTest {
    private val me = "ANDROID-1"

    @Test fun nobodyMovesOurOwnPosition() {
        assertTrue(MeshEvents.refused("a-f-G-U-C", me, me))
        assertTrue("ATAK takes it for our own GPS", MeshEvents.refused("a-f-G-U-C", "J.SELF", me))
        assertTrue("whatever its type", MeshEvents.refused("b-t-f-d", "J.SELF", me))
    }

    /** Our laser pointer, our emergency call: ATAK builds their uids from ours. */
    @Test fun nobodySpeaksForUs() {
        assertTrue(MeshEvents.refused("b-m-p-s-p-i", "ANDROID-1.SPI1", me))
        assertTrue(MeshEvents.refused("b-a-o-tbl", "ANDROID-1-9-1-1", me))
        assertFalse("somebody else", MeshEvents.refused("b-m-p-s-p-i", "ANDROID-12.SPI1", me))
        assertFalse("somebody else's emergency", MeshEvents.refused("b-a-o-tbl", "ANDROID-2-9-1-1", me))
    }

    @Test fun fileOffersStayOut() {
        assertTrue(MeshEvents.refused("b-f-t-r", "offer", me))
        assertTrue(MeshEvents.refused("b-f-t-a", "receipt", me))
    }

    @Test fun anEventWithoutIdentityIsRefused() {
        assertTrue(MeshEvents.refused("a-f-G-U-C", null, me))
        assertTrue(MeshEvents.refused("a-f-G-U-C", "", me))
    }

    @Test fun theTeamPasses() {
        for (type in listOf("a-f-G-U-C", "b-m-p-s-m", "u-d-f", "b-t-f", "b-a-o-tbl", "b-r-f-h-c", "t-x-d-d"))
            assertFalse(type, MeshEvents.refused(type, "ANDROID-2", me))
        assertFalse("our position is not known yet", MeshEvents.refused("a-f-G-U-C", "ANDROID-2", null))
    }
}
