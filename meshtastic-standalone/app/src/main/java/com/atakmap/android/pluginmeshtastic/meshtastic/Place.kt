package com.atakmap.android.pluginmeshtastic.meshtastic

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** A point on the ground. [exact] is false when its sender blurs it on purpose. */
data class Place(val lat: Double, val lon: Double, val exact: Boolean = true) {
    fun metersTo(other: Place): Double {
        val half = sin(Math.toRadians(other.lat - lat) / 2).pow(2) +
            cos(Math.toRadians(lat)) * cos(Math.toRadians(other.lat)) * sin(Math.toRadians(other.lon - lon) / 2).pow(2)
        return 2 * EARTH_RADIUS * asin(sqrt(half.coerceIn(0.0, 1.0)))
    }

    /** Degrees from north, clockwise. */
    fun bearingTo(other: Place): Double {
        val turn = Math.toRadians(other.lon - lon)
        val from = Math.toRadians(lat)
        val to = Math.toRadians(other.lat)
        return (Math.toDegrees(atan2(sin(turn) * cos(to), cos(from) * sin(to) - sin(from) * cos(to) * cos(turn))) + 360) % 360
    }

    companion object {
        private const val EARTH_RADIUS = 6_371_009.0

        /** Null for what a receiver without a fix reports. */
        fun of(lat: Double, lon: Double, exact: Boolean = true): Place? =
            if (lat.isNaN() || lon.isNaN() || abs(lat) > 90 || abs(lon) > 180 || lat == 0.0 && lon == 0.0) null
            else Place(lat, lon, exact)
    }
}
