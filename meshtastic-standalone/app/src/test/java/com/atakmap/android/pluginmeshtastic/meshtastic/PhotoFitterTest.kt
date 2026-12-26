package com.atakmap.android.pluginmeshtastic.meshtastic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoFitterTest {
    private class Tried(val width: Int, val height: Int, val quality: Int)
    private val tried = ArrayList<Tried>()

    /** Like a real picture: size follows the surface and the quality. [detail] is how busy it is. */
    private fun encoder(detail: Double) = PhotoFitter.Encoder { width, height, quality ->
        tried.add(Tried(width, height, quality))
        ByteArray((width * height * detail * quality / 100 / 8).toInt() + 100)
    }

    @Test fun itAlwaysFits() {
        for (limit in listOf(2600, 5900, 10_240)) for (detail in listOf(0.1, 0.5, 1.0, 2.0)) {
            val photo = PhotoFitter.fit(4000, 3000, limit, encoder(detail))!!
            assertTrue("limit $limit detail $detail: ${photo.size}", photo.size in limit / 3..limit)
        }
    }

    @Test fun aSimplePictureKeepsMoreDetail() {
        PhotoFitter.fit(4000, 3000, 10_240, encoder(0.2))
        val simple = tried.last().width
        PhotoFitter.fit(4000, 3000, 10_240, encoder(1.2))
        val busy = tried.last().width
        assertTrue("$simple $busy", simple > busy)
    }

    @Test fun proportionsAreKeptAndSmallPicturesAreNotEnlarged() {
        PhotoFitter.fit(1000, 4000, 10_240, encoder(0.5))
        tried.forEach { assertEquals(4.0, it.height / it.width.toDouble(), 0.1) }
        tried.clear()
        PhotoFitter.fit(200, 100, 10_240, encoder(0.5))
        tried.forEach { assertEquals(200 to 100, it.width to it.height) }
    }

    @Test fun nothingUsefulFits() {
        assertNull(PhotoFitter.fit(4000, 3000, 50, encoder(1.0)))
        assertNull(PhotoFitter.fit(0, 0, 10_240, encoder(1.0)))
    }
}
