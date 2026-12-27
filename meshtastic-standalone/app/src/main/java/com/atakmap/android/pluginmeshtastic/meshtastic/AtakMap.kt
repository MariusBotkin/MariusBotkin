package com.atakmap.android.pluginmeshtastic.meshtastic

import android.content.Intent
import com.atakmap.android.cot.CotMapComponent
import com.atakmap.android.ipc.AtakBroadcast
import com.atakmap.android.maps.MapView
import com.atakmap.coremap.cot.event.CotDetail
import com.atakmap.coremap.cot.event.CotEvent
import com.atakmap.coremap.cot.event.CotPoint
import com.atakmap.coremap.maps.time.CoordinatedTime

/** Where this device is on ATAK's map, and how to look at somebody else there. */
class AtakMap(private val map: MapView) {

    /** ATAK's own position, null without a fix. */
    fun here(): Place? = map.selfMarker?.point?.let { Place.of(it.latitude, it.longitude) }

    /**
     * Centre the map on a radio. ATAK users are there already; for somebody with just a radio a
     * marker is added for half an hour, on this device only.
     */
    fun show(atakUid: String?, nodeId: String, name: String, place: Place) {
        val focus = Intent(FOCUS).putExtra("immediateUnfocus", true)
        if (atakUid != null && map.rootGroup.deepFindUID(atakUid) != null) {
            focus.putExtra("uid", atakUid)
        } else {
            CotMapComponent.getInternalDispatcher().dispatch(marker(atakUid ?: nodeId, name, place))
            focus.putExtra("point", "${place.lat},${place.lon}")
        }
        AtakBroadcast.getInstance().sendBroadcast(focus)
    }

    private fun marker(uid: String, name: String, place: Place): CotEvent {
        val now = CoordinatedTime()
        val detail = CotDetail("detail")
        detail.addChild(CotDetail("contact").apply { setAttribute("callsign", name) })
        return CotEvent().apply {
            this.uid = uid
            type = "a-f-G-U-C"
            how = "m-g"
            time = now
            start = now
            stale = now.addMinutes(30)
            setPoint(CotPoint(place.lat, place.lon, CotPoint.UNKNOWN, CotPoint.UNKNOWN, CotPoint.UNKNOWN))
            setDetail(detail)
        }
    }

    private companion object {
        const val FOCUS = "com.atakmap.android.maps.FOCUS"
    }
}
