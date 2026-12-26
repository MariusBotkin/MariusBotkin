package com.atakmap.android.pluginmeshtastic

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Build
import com.atakmap.android.pluginmeshtastic.meshtastic.PhotoFitter
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/** Reading pictures without filling the memory, and making them small enough for the radio. */
object Photos {
    fun interface Source { fun open(): InputStream? }

    /** Longest side worth reading before the picture is made smaller. */
    private const val READ_SIDE = 1600

    /**
     * The picture in at most [limit] bytes, upright. It is drawn anew, so nothing the camera
     * wrote next to it (place, date, model) goes along. Null when it is not a picture.
     */
    fun shrink(source: Source, limit: Int): ByteArray? {
        val picture = upright(read(source, READ_SIDE) ?: return null, source)
        var scaled = picture
        return PhotoFitter.fit(picture.width, picture.height, limit) { width, height, quality ->
            if (scaled.width != width || scaled.height != height) scaled = scale(picture, width, height)
            ByteArrayOutputStream().also { scaled.compress(webp(), quality, it) }.toByteArray()
        }
    }

    /** A picture at most about twice [side] long. Null when it cannot be read. */
    fun read(source: Source, side: Int): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        source.open()?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        if (longest <= 0) null else {
            val options = BitmapFactory.Options().apply { inSampleSize = Integer.highestOneBit((longest / side).coerceAtLeast(1)) }
            source.open()?.use { BitmapFactory.decodeStream(it, null, options) }
        }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }

    private fun upright(picture: Bitmap, source: Source): Bitmap {
        val orientation = try {
            source.open()?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) } ?: 0
        } catch (_: IOException) {
            0
        }
        val turn = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> turn.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> turn.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> turn.postRotate(270f)
            else -> return picture
        }
        return Bitmap.createBitmap(picture, 0, 0, picture.width, picture.height, turn, true)
    }

    /** By halves, so that thin lines do not break up. Transparent parts become white. */
    private fun scale(picture: Bitmap, width: Int, height: Int): Bitmap {
        var step = picture
        while (step.width >= 2 * width && step.height >= 2 * height) {
            step = Bitmap.createScaledBitmap(step, step.width / 2, step.height / 2, true)
        }
        step = Bitmap.createScaledBitmap(step, width, height, true)
        if (!step.hasAlpha()) return step
        val opaque = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(opaque).apply { drawColor(Color.WHITE) }.drawBitmap(step, 0f, 0f, null)
        return opaque
    }

    @Suppress("DEPRECATION")
    private fun webp(): Bitmap.CompressFormat =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
}
