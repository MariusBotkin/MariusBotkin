package com.atakmap.android.pluginmeshtastic.meshtastic

import kotlin.math.roundToInt

/** Finds the size and quality at which a picture says the most in very few bytes. */
object PhotoFitter {
    fun interface Encoder { fun encode(width: Int, height: Int, quality: Int): ByteArray }

    private val sides = listOf(800, 640, 480, 360, 270, 200)
    private const val GOOD = 50
    private const val BEST = 85
    private const val WORST = 10

    /** The largest version that still looks decent; at worst a small blurry one, or null. */
    fun fit(width: Int, height: Int, limit: Int, encoder: Encoder): ByteArray? {
        val longest = maxOf(width, height)
        if (width <= 0 || height <= 0) return null
        for (side in sides.map { minOf(it, longest) }.distinct()) {
            val w = (width.toDouble() * side / longest).roundToInt().coerceAtLeast(1)
            val h = (height.toDouble() * side / longest).roundToInt().coerceAtLeast(1)
            val good = encoder.encode(w, h, GOOD)
            if (good.size <= limit) return improve(good, GOOD + 1, BEST, limit) { encoder.encode(w, h, it) }
            if (side == minOf(sides.last(), longest)) {
                val poor = encoder.encode(w, h, WORST)
                return if (poor.size > limit) null else improve(poor, WORST + 1, GOOD - 1, limit) { encoder.encode(w, h, it) }
            }
        }
        return null
    }

    private fun improve(start: ByteArray, from: Int, to: Int, limit: Int, encode: (Int) -> ByteArray): ByteArray {
        var best = start
        var low = from
        var high = to
        while (low <= high) {
            val quality = (low + high) / 2
            val candidate = encode(quality)
            if (candidate.size <= limit) {
                best = candidate
                low = quality + 1
            } else high = quality - 1
        }
        return best
    }
}
