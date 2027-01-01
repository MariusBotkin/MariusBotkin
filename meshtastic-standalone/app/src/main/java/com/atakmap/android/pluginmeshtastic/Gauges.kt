package com.atakmap.android.pluginmeshtastic

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.util.TypedValue
import android.view.View
import com.atakmap.android.pluginmeshtastic.meshtastic.NodeText
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** A drawable that only needs its own size in pixels and a way to draw itself. */
abstract class Glyph(private val width: Int, private val height: Int) : Drawable() {
    protected val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    init { setBounds(0, 0, width, height) }

    override fun getIntrinsicWidth() = width
    override fun getIntrinsicHeight() = height
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Four bars, [count] of them lit. */
class SignalBars(private val unit: Float, private val count: Int, private val color: Int) :
    Glyph((18.4f * unit).roundToInt(), (14 * unit).roundToInt()) {
    override fun draw(canvas: Canvas) {
        val low = bounds.top + 14 * unit
        for (i in 0..3) {
            val left = bounds.left + i * 5 * unit
            paint.color = if (i < count) color else color and 0xFFFFFF or (0x47 shl 24)
            canvas.drawRect(left, low - (4 + i * 10 / 3f) * unit, left + 3.4f * unit, low, paint)
        }
    }
}

/** A battery filled to [percent]. */
class BatteryGlyph(private val unit: Float, private val percent: Int, private val color: Int) :
    Glyph((24 * unit).roundToInt(), (12 * unit).roundToInt()) {
    override fun draw(canvas: Canvas) {
        val x = bounds.left.toFloat()
        val y = bounds.top.toFloat()
        fun box(left: Float, top: Float, right: Float, bottom: Float) =
            canvas.drawRect(x + left * unit, y + top * unit, x + right * unit, y + bottom * unit, paint)
        paint.color = color
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.5f * unit
        box(0.75f, 0.75f, 20.25f, 11.25f)
        paint.style = Paint.Style.FILL
        box(21.5f, 3.5f, 24f, 8.5f)
        box(2.6f, 2.6f, 2.6f + 15.8f * percent.coerceIn(0, 100) / 100, 9.4f)
    }
}

/** A surface with a line under it. */
class Ruled(private val fill: Int, private val rule: Int, private val thickness: Int) : Glyph(0, 0) {
    override fun getIntrinsicWidth() = -1
    override fun getIntrinsicHeight() = -1
    override fun draw(canvas: Canvas) {
        paint.color = fill
        canvas.drawRect(bounds, paint)
        paint.color = rule
        canvas.drawRect(bounds.left.toFloat(), bounds.bottom - thickness.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat(), paint)
    }
}

/** A graduated ruler with a pointer on the value. */
class Ruler(context: Context, ui: PaneViews) : View(context) {
    var value: Float? = null
        set(new) { if (new != field) { field = new; invalidate() } }
    /** A mark in the colour of errors, from which the bar then starts. */
    var limit: Float? = null
        set(new) { if (new != field) { field = new; invalidate() } }

    private var from = 0f
    private var to = 100f
    private var steps = 25
    private var stepsPerLabel = 5
    private var unitName = ""

    private val unit = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = ui.regular
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
    }

    /** [steps] graduations, with a figure under one in [stepsPerLabel]; [name] follows the last figure. */
    fun scale(from: Float, to: Float, steps: Int, stepsPerLabel: Int, name: String = "") {
        if (from == this.from && to == this.to && steps == this.steps && name == unitName) return
        this.from = from
        this.to = to
        this.steps = steps
        this.stepsPerLabel = stepsPerLabel
        unitName = name
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(
        MeasureSpec.getSize(widthMeasureSpec), (17 * unit + paint.textSize * 1.2f).roundToInt())

    private fun x(at: Float) = 1.5f * unit + (width - 3 * unit) * (at.coerceIn(from, to) - from) / (to - from)

    override fun onDraw(canvas: Canvas) {
        val shown = value
        if (shown != null) {
            paint.color = PaneViews.TEXT
            canvas.drawRect(x(limit ?: from), 8 * unit, max(x(shown), x(limit ?: from)), 13 * unit, paint)
        }
        for (i in 0..steps) {
            val at = from + i * (to - from) / steps
            val main = i % stepsPerLabel == 0
            paint.color = PaneViews.TIME
            canvas.drawRect(x(at) - unit / 2, if (main) 0f else 7 * unit, x(at) + unit / 2, 13 * unit, paint)
            if (!main) continue
            paint.color = PaneViews.DIM
            paint.textAlign = when (i) { 0 -> Paint.Align.LEFT; steps -> Paint.Align.RIGHT; else -> Paint.Align.CENTER }
            val figure = (if (at < 0) "−" else "") + NodeText.decimal(abs(at).toDouble()) + if (i == steps) unitName else ""
            canvas.drawText(figure, when (i) { 0 -> 0f; steps -> width.toFloat(); else -> x(at) },
                16 * unit + paint.textSize, paint)
        }
        limit?.let { mark(canvas, it, PaneViews.BAD) }
        shown?.let { mark(canvas, it, PaneViews.WHITE) }
    }

    private fun mark(canvas: Canvas, at: Float, color: Int) {
        paint.color = color
        canvas.drawRect(x(at) - 1.5f * unit, 0f, x(at) + 1.5f * unit, 14 * unit, paint)
    }
}

/** The pieces of a file on its way: a small block for each one that is here, a gap for the others. */
class PieceStrip(context: Context) : View(context) {
    var pieces: BooleanArray = BooleanArray(0)
        set(new) { field = new; invalidate() }

    private val unit = resources.displayMetrics.density
    private val paint = Paint()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (11 * unit).roundToInt())

    override fun onDraw(canvas: Canvas) {
        if (pieces.isEmpty()) return
        val each = width / pieces.size.toFloat()
        val gap = if (each > 4 * unit) 1.4f * unit else each / 4
        pieces.forEachIndexed { i, here ->
            paint.color = if (here) PaneViews.TEXT else MISSING
            canvas.drawRect(i * each, 0f, (i + 1) * each - gap, height.toFloat(), paint)
        }
    }

    private companion object {
        const val MISSING = 0xFF444B4D.toInt()
    }
}
