package com.atakmap.android.pluginmeshtastic.meshtastic

import com.geeksville.mesh.ConfigProtos.Config.LoRaConfig
import com.geeksville.mesh.ConfigProtos.Config.LoRaConfig.ModemPreset
import com.geeksville.mesh.ConfigProtos.Config.LoRaConfig.RegionCode
import kotlin.math.ceil
import kotlin.math.min

/**
 * How long the radio needs to send something, and from that how big a photo or a file may be.
 * [dutyPercent] is the share of each hour a radio may legally transmit in its region.
 */
class RadioPace(private val spread: Int, private val bandwidthKhz: Float, private val codingRate: Int,
                val dutyPercent: Float) {

    /** Time on air of a packet carrying [payload] bytes for an application. */
    fun airtimeMs(payload: Int): Long {
        val symbol = (1 shl spread) / bandwidthKhz
        val slow = if (symbol > 16f) 1 else 0
        val bits = 8 * (payload + FRAME_OVERHEAD) - 4 * spread + 28 + 16
        val symbols = PREAMBLE + 4.25f + 8 + ceil(bits / (4f * (spread - 2 * slow))) * codingRate
        return (symbols * symbol).toLong()
    }

    /** The weakest signal to noise ratio, in dB, at which the receiver still reads this mode. */
    val snrLimit: Float = -2.5f * (spread - 4)

    /** A full piece of a file, and a short question or answer. */
    val chunkMs: Long = airtimeMs(FilePacket.CHUNK + 8)
    val shortMs: Long = airtimeMs(48)

    /** From one piece to the next. The radios that relay need the air as well. */
    fun gapMs(relays: Boolean): Long = chunkMs * (if (relays) 22 else 12) / 10 + 80

    private val hourMs = dutyPercent * 36_000f

    /** Largest photo in bytes, 0 when this mode is too slow for one. */
    val photoLimit: Int = limit(min(60_000f, hourMs / 6), 10 * 1024).let { if (it < MIN_PHOTO) 0 else it }

    /** Largest file in bytes, once compressed. */
    val fileLimit: Int = limit(min(100_000f, hourMs / 3.6f), 30 * 1024)

    private fun limit(airMs: Float, most: Int) = min(most, (airMs / chunkMs).toInt() * FilePacket.CHUNK - HEADER).coerceAtLeast(0)

    /** Share of an hour that sending this takes, to compare with [dutyPercent]. */
    fun hourPercent(bytes: Int): Float = pieces(bytes) * chunkMs / 36_000f

    /**
     * How long to wait for the answers to a question: what is still queued in the radio, the
     * question, the answers, which on a channel are spread out, and the relays on the way.
     */
    fun answersMs(relays: Boolean, everyone: Boolean): Long =
        3000 + 2 * chunkMs + (if (relays) 8 else 2) * shortMs + (if (everyone) FileTransfers.ANSWER_SPREAD * shortMs else 0)

    /** When nothing is lost. One person answers at once; a whole channel is given time each time. */
    fun secondsFor(bytes: Int, relays: Boolean, everyone: Boolean): Int {
        val questions = if (everyone) (2 + FileTransfers.EXTRA_ASKS) * answersMs(relays, true) else 2 * (chunkMs + 4 * shortMs)
        return ((pieces(bytes) * gapMs(relays) + questions) / 1000).toInt()
    }

    companion object {
        private const val PREAMBLE = 16
        /** Radio header, and what the Meshtastic envelope adds. */
        private const val FRAME_OVERHEAD = 24
        /** Name and checksum that travel with the content. */
        private const val HEADER = 64
        private const val MIN_PHOTO = 2500

        fun pieces(bytes: Int): Int = (bytes + FilePacket.CHUNK - 1) / FilePacket.CHUNK

        fun of(lora: LoRaConfig?): RadioPace {
            val region = lora?.region
            val duty = if (lora?.overrideDutyCycle == true) 100f else when (region) {
                RegionCode.EU_868, RegionCode.EU_433, RegionCode.EU_N_868, RegionCode.UA_433, RegionCode.TH -> 10f
                RegionCode.EU_866 -> 2.5f
                null -> 10f
                else -> 100f
            }
            if (lora != null && !lora.usePreset && lora.spreadFactor in 5..12 && lora.bandwidth > 0) {
                val rate = lora.codingRate.takeIf { it in 5..8 } ?: 5
                return RadioPace(lora.spreadFactor, exactBandwidth(lora.bandwidth), rate, duty)
            }
            val wide = if (region == RegionCode.LORA_24) 3.25f else 1f
            fun mode(spread: Int, bandwidth: Float, rate: Int = 5) = RadioPace(spread, bandwidth, rate, duty)
            return when (lora?.modemPreset) {
                ModemPreset.SHORT_TURBO -> mode(7, 500f * wide)
                ModemPreset.SHORT_FAST -> mode(7, 250f * wide)
                ModemPreset.SHORT_SLOW -> mode(8, 250f * wide)
                ModemPreset.MEDIUM_TURBO -> mode(9, 500f * wide)
                ModemPreset.MEDIUM_FAST -> mode(9, 250f * wide)
                ModemPreset.MEDIUM_SLOW -> mode(10, 250f * wide)
                ModemPreset.LONG_TURBO -> mode(11, 500f * wide, 8)
                ModemPreset.LONG_MODERATE -> mode(11, 125f * wide, 8)
                ModemPreset.LONG_SLOW -> mode(12, 125f * wide, 8)
                ModemPreset.VERY_LONG_SLOW -> mode(12, 62.5f * wide, 8)
                ModemPreset.LITE_FAST -> mode(9, 125f)
                ModemPreset.LITE_SLOW -> mode(10, 125f)
                ModemPreset.NARROW_FAST -> mode(7, 62.5f, 6)
                ModemPreset.NARROW_SLOW -> mode(8, 62.5f, 6)
                ModemPreset.TINY_FAST -> mode(7, 15.6f)
                ModemPreset.TINY_SLOW -> mode(8, 15.6f, 6)
                else -> mode(11, 250f * wide)
            }
        }

        /** The setting is a whole number that stands for one of the chip's bandwidths. */
        private fun exactBandwidth(value: Int): Float = when (value) {
            31 -> 31.25f
            62 -> 62.5f
            200 -> 203.125f
            400 -> 406.25f
            800 -> 812.5f
            1600 -> 1625f
            else -> value.toFloat()
        }
    }
}
