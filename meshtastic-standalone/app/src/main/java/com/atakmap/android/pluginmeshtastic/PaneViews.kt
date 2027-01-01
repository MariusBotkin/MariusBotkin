package com.atakmap.android.pluginmeshtastic

import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.PersistableBundle
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.text.style.TypefaceSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.max

/** One line of a menu. */
class Choice(val label: String, val note: String = "", val checked: Boolean = false, val action: () -> Unit)

/**
 * What every screen is made of. It looks like a log sheet: lines of text between thin rules, one
 * typeface, colour only where it means something.
 *
 * Screens use the plugin's context, dialogs the map's: a dialog cannot be shown from a plugin.
 */
class PaneViews(val context: Context, private val dialogContext: Context) {
    companion object {
        const val BACK = 0xFF1A1D1E.toInt()
        /** Behind the tabs and the line where one writes. */
        const val BAR = 0xFF111314.toInt()
        const val MINE = 0xFF24292B.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()
        const val TEXT = 0xFFE7E8E4.toInt()
        const val SOFT = 0xFFC9CDCA.toInt()
        const val DIM = 0xFFA3A9A8.toInt()
        const val TIME = 0xFF8F9695.toInt()
        const val RULE = 0xFF2B3032.toInt()
        const val STRONG_RULE = 0xFF3A4042.toInt()
        const val SECTION_RULE = 0xFF596062.toInt()
        const val OUTLINE = 0xFF6C7473.toInt()
        const val WARNING = 0xFFF2B35A.toInt()
        const val BAD = 0xFFFF8A70.toInt()
        private const val TOUCH = 0x30FFFFFF
        const val SIDE = 12
    }

    private val unit = context.resources.displayMetrics.density
    val regular: Typeface = typeface("B612-Regular.ttf")
    val bold: Typeface = typeface("B612-Bold.ttf")

    private fun typeface(name: String): Typeface = try {
        Typeface.createFromAsset(context.assets, "fonts/$name")
    } catch (_: RuntimeException) {
        Typeface.DEFAULT
    }

    fun dp(value: Int): Int = Math.round(value * unit)
    fun dp(value: Float): Int = Math.round(value * unit)

    // ---- Text -----------------------------------------------------------------------

    fun label(text: CharSequence, size: Float = 14.5f, color: Int = TEXT, strong: Boolean = false,
              on: Context = context): TextView = TextView(on).also {
        it.text = text
        style(it, size, color, strong)
    }

    private fun style(view: TextView, size: Float, color: Int, strong: Boolean) {
        view.typeface = if (strong) bold else regular
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        view.setTextColor(color)
        view.includeFontPadding = false
        view.setLineSpacing(0f, 1.12f)
        // The tails of B612 go lower than the font says, and Android would cut them on a last line.
        view.setPadding(0, 0, 0, Math.ceil(view.textSize * 0.1).toInt())
    }

    /** Small print over the whole width. */
    fun note(parent: LinearLayout, text: CharSequence, color: Int = DIM): TextView =
        label(text, 12.5f, color, on = parent.context).also {
            it.setPadding(dp(SIDE), dp(8), dp(SIDE), dp(9))
            parent.addView(it, across())
        }

    /** Part of a text in the other weight, in another colour or struck through. */
    fun span(into: SpannableStringBuilder, text: String, strong: Boolean = false, color: Int? = null, struck: Boolean = false) {
        val start = into.length
        into.append(text)
        fun put(what: Any) = into.setSpan(what, start, into.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (strong) put(Face(bold))
        if (color != null) put(ForegroundColorSpan(color))
        if (struck) put(StrikethroughSpan())
    }

    /** Android has a span for a typeface of one's own only since version 9. */
    private class Face(private val face: Typeface) : TypefaceSpan("") {
        override fun updateDrawState(paint: android.text.TextPaint) { paint.typeface = face }
        override fun updateMeasureState(paint: android.text.TextPaint) { paint.typeface = face }
    }

    fun icon(id: Int, color: Int? = null): Drawable = requireNotNull(context.getDrawable(id)).mutate().also {
        if (color != null) it.setTint(color)
        it.setBounds(0, 0, it.intrinsicWidth, it.intrinsicHeight)
    }

    // ---- Surfaces -------------------------------------------------------------------

    fun across(height: Int = WRAP_CONTENT) = LinearLayout.LayoutParams(MATCH_PARENT, height)
    fun share(weight: Float, height: Int = WRAP_CONTENT) = LinearLayout.LayoutParams(0, height, weight)
    fun wrap() = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)

    fun column(on: Context = context) = LinearLayout(on).apply { orientation = LinearLayout.VERTICAL }

    fun line(on: Context = context) = LinearLayout(on).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun scroll(content: View): ScrollView = ScrollView(content.context).apply {
        isFillViewport = true
        addView(content, ViewGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    fun ruled(rule: Int = RULE, fill: Int = BACK): Drawable = Ruled(fill, rule, max(1, dp(1)))

    /** The same surface, which answers the finger. */
    fun touchable(surface: Drawable?): Drawable =
        RippleDrawable(ColorStateList.valueOf(TOUCH), surface, ColorDrawable(WHITE))

    private fun box(fill: Int, border: Int?) = GradientDrawable().apply {
        setColor(fill)
        if (border != null) setStroke(dp(1.5f), border)
    }

    // ---- Buttons --------------------------------------------------------------------

    /** The one thing to do here. */
    fun primary(text: String, on: Context = context, onClick: () -> Unit) = button(text, BAR, box(TEXT, null), true, on, onClick)

    fun secondary(text: String, on: Context = context, onClick: () -> Unit) = button(text, TEXT, box(0, OUTLINE), false, on, onClick)

    private fun button(text: String, color: Int, surface: Drawable, strong: Boolean, on: Context, onClick: () -> Unit) =
        Button(on).also {
            it.text = text
            it.isAllCaps = false
            style(it, 14f, color, strong)
            it.stateListAnimator = null
            it.background = touchable(surface)
            it.minWidth = 0; it.minimumWidth = 0
            it.minHeight = dp(44); it.minimumHeight = dp(44)
            it.setPadding(dp(13), dp(4), dp(13), dp(4))
            it.gravity = Gravity.CENTER
            it.setOnClickListener { onClick() }
        }

    /** Buttons next to each other. With a weight they share the width, with 0 each takes what it needs. */
    fun buttons(parent: LinearLayout, vararg buttons: Pair<Button, Float>): LinearLayout {
        val row = line(parent.context)
        buttons.forEachIndexed { i, (button, weight) ->
            row.addView(button, (if (weight > 0) share(weight) else wrap()).apply { if (i > 0) leftMargin = dp(9) })
        }
        parent.addView(row, across())
        return row
    }

    /** For the light bar: the thing to do, or a way out of it. */
    fun onLight(text: String, main: Boolean, onClick: () -> Unit) =
        button(text, if (main) WHITE else BAR, if (main) box(BAR, null) else box(0, null), main, context, onClick)

    fun iconButton(id: Int, says: String, onClick: () -> Unit) = ImageView(context).also {
        it.setImageDrawable(icon(id))
        it.scaleType = ImageView.ScaleType.CENTER
        it.contentDescription = says
        it.background = touchable(null)
        it.setOnClickListener { onClick() }
    }

    // ---- Lines of a page ------------------------------------------------------------

    fun section(parent: LinearLayout, title: String, action: String? = null, onAction: () -> Unit = {}) {
        val head = line(parent.context)
        head.gravity = Gravity.BOTTOM
        head.background = ruled(SECTION_RULE)
        head.addView(label(title, 14.5f, TEXT, true).apply { setPadding(dp(SIDE), dp(19), 0, dp(9)) }, share(1f))
        if (action != null) head.addView(label(action).apply {
            paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG
            setPadding(dp(SIDE), dp(19), dp(SIDE), dp(9))
            background = touchable(null)
            setOnClickListener { onAction() }
        }, wrap())
        parent.addView(head, across())
    }

    /** What the radio says about one thing. Returns the value, which may change later. */
    fun fact(parent: LinearLayout, name: String): Fact {
        val row = line(parent.context)
        row.background = ruled()
        row.minimumHeight = dp(43)
        row.setPadding(dp(SIDE), dp(7), dp(SIDE), dp(8))
        row.addView(label(name, color = DIM), wrap())
        val value = label("").apply { gravity = Gravity.END }
        row.addView(value, share(1f).apply { leftMargin = dp(14) })
        parent.addView(row, across())
        return Fact(row, value)
    }

    class Fact(private val row: View, private val value: TextView) {
        /** Null or empty hides the line. */
        fun set(text: String?) {
            row.show(!text.isNullOrEmpty())
            value.say(text ?: "")
        }
    }

    /** A value on a ruler, with its name above. */
    fun gauge(parent: LinearLayout, name: String, ruler: Ruler): Gauge {
        val block = column()
        block.background = ruled()
        block.setPadding(dp(SIDE), dp(10), dp(SIDE), dp(9))
        val head = line()
        head.addView(label(name, color = DIM), wrap())
        val value = label("").apply { gravity = Gravity.END }
        head.addView(value, share(1f).apply { leftMargin = dp(14) })
        block.addView(head, across())
        block.addView(ruler, across().apply { topMargin = dp(8) })
        val note = label("", 12.5f, DIM).apply { show(false) }
        block.addView(note, across().apply { topMargin = dp(3) })
        parent.addView(block, across())
        return Gauge(block, ruler, value, note)
    }

    class Gauge(private val block: View, val ruler: Ruler, private val value: TextView, private val note: TextView) {
        /** Null hides the whole block. */
        fun set(at: Float?, text: String, below: String = "") {
            block.show(at != null)
            ruler.value = at
            value.say(text)
            note.say(below)
            note.show(below.isNotEmpty())
        }
    }

    /** A setting: its name, its value, and a tap to change it. [old] is what the radio still has. */
    fun row(parent: LinearLayout, name: String, value: String, old: String? = null, onClick: () -> Unit) {
        val row = line(parent.context)
        row.background = touchable(ruled())
        row.minimumHeight = dp(48)
        row.setPadding(dp(SIDE), dp(7), dp(SIDE), dp(8))
        row.addView(label(name, color = DIM), wrap())
        val text = SpannableStringBuilder()
        if (old != null) {
            span(text, old, struck = true)
            text.append("  ")
        }
        span(text, value, strong = old != null)
        val current = label(text).apply { gravity = Gravity.END }
        row.addView(current, share(1f).apply { leftMargin = dp(14); rightMargin = dp(6) })
        row.addView(ImageView(context).apply { setImageDrawable(icon(R_RIGHT, DIM)) }, wrap())
        row.setOnClickListener { onClick() }
        parent.addView(row, across())
    }

    /** A yes or no question. */
    fun toggle(parent: LinearLayout, name: String, note: String, checked: Boolean, noteColor: Int = DIM,
               onChange: (Boolean) -> Unit) {
        val row = line(parent.context)
        row.background = touchable(ruled())
        row.minimumHeight = dp(48)
        row.setPadding(dp(SIDE), dp(8), dp(SIDE), dp(9))
        val words = column()
        words.addView(label(name, color = SOFT), across())
        words.addView(label(note, 12.5f, noteColor), across())
        row.addView(words, share(1f))
        val frame = line()
        frame.background = box(0, OUTLINE)
        frame.setPadding(dp(1.5f), dp(1.5f), dp(1.5f), dp(1.5f))
        val parts = listOf("Non", "Oui").map { word ->
            label(word, 13f).apply { setPadding(dp(10), dp(7), dp(10), dp(8)) }.also { frame.addView(it, wrap()) }
        }
        row.addView(frame, wrap().apply { leftMargin = dp(12) })
        var state = checked
        fun draw() {
            parts.forEachIndexed { i, part ->
                val on = (i == 1) == state
                part.typeface = if (on) bold else regular
                part.setTextColor(if (on) BAR else DIM)
                part.setBackgroundColor(if (on) TEXT else 0)
            }
            row.contentDescription = "$name : ${if (state) "oui" else "non"}"
        }
        draw()
        row.setOnClickListener {
            state = !state
            draw()
            onChange(state)
        }
        parent.addView(row, across())
    }

    // ---- Dialogs --------------------------------------------------------------------

    fun sheet(title: String) = Sheet(this, dialogContext, title)

    fun choose(title: String, labels: List<String>, checked: Int, onPick: (Int) -> Unit) {
        val sheet = sheet(title)
        labels.forEachIndexed { i, label -> sheet.option(label.substringBefore(" : "), label.substringAfter(" : ", ""), i == checked) { onPick(i) } }
        sheet.close("Annuler")
        sheet.show()
    }

    fun menu(title: String, items: List<Pair<String, () -> Unit>>) = menuOf(title, items.map { Choice(it.first, action = it.second) })

    fun menuOf(title: String, items: List<Choice>, note: String = "") {
        val sheet = sheet(title)
        if (note.isNotEmpty()) sheet.note(note)
        items.forEach { sheet.option(it.label, it.note, it.checked, it.action) }
        sheet.close("Annuler")
        sheet.show()
    }

    /** Ask for a text. [onOk] returns what is wrong with it, or null to accept it. */
    fun ask(title: String, note: String, initial: String, multiline: Boolean = false, onOk: (String) -> String?) {
        val sheet = sheet(title)
        sheet.note(note)
        val field = sheet.field("", initial, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            (if (multiline) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0))
        sheet.answer("OK") { onOk(field.text.toString()) }
        sheet.show()
    }

    fun confirm(title: String, message: String, yes: String, onYes: () -> Unit) =
        confirmPicture(title, null, message, yes, onYes)

    /** The same question, with the picture it is about on top. */
    fun confirmPicture(title: String, picture: Bitmap?, message: String, yes: String, onYes: () -> Unit) {
        val sheet = sheet(title)
        if (picture != null) sheet.picture(picture)
        sheet.text(message)
        sheet.answer(yes) {
            onYes()
            null
        }
        sheet.show()
    }

    fun showPicture(title: String, picture: Bitmap, action: String, onAction: () -> Unit) {
        val sheet = sheet(title)
        sheet.picture(picture)
        sheet.answer(action, "Fermer") {
            onAction()
            null
        }
        sheet.show()
    }

    fun inform(title: String, message: String) {
        val sheet = sheet(title)
        sheet.text(message)
        sheet.close("Fermer")
        sheet.show()
    }

    /** The window of a dialog, in the same style as the pages. */
    class Sheet internal constructor(private val ui: PaneViews, base: Context, title: String) {
        val dialog = Dialog(base, android.R.style.Theme_Material_Dialog_NoActionBar)
        private val on: Context = dialog.context
        private val page = ui.column(on)
        private val body = ui.column(on)
        private val bar = ui.line(on)
        private val scroll = ui.scroll(body)
        private var problem: TextView? = null
        private var chosen: View? = null
        private var typing = false

        init {
            page.background = ui.box(BACK, SECTION_RULE)
            val border = ui.dp(1.5f)
            page.setPadding(border, border, border, border)
            page.addView(ui.label(title, 16f, TEXT, true, on).apply {
                setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(12))
            }, ui.across())
            page.addView(scroll, ui.share(1f).apply { width = MATCH_PARENT; height = 0 })
            page.addView(bar.apply { setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(15)) }, ui.across())
        }

        private fun inside(top: Int = 0, bottom: Int = 12) = ui.across().apply {
            setMargins(ui.dp(16), ui.dp(top), ui.dp(16), ui.dp(bottom))
        }

        fun text(text: String): TextView = ui.label(text, 14f, SOFT, on = on).also {
            it.setLineSpacing(0f, 1.25f)
            body.addView(it, inside())
        }
        fun note(text: String) = body.addView(ui.label(text, 13f, DIM, on = on).apply { setLineSpacing(0f, 1.2f) }, inside())

        fun picture(picture: Bitmap) = body.addView(ImageView(on).apply {
            adjustViewBounds = true
            maxHeight = on.resources.displayMetrics.heightPixels / 2
            setImageBitmap(picture)
        }, inside())

        fun option(label: String, note: String, checked: Boolean, onPick: () -> Unit) {
            val row = ui.line(on)
            row.background = ui.touchable(ui.ruled())
            row.minimumHeight = ui.dp(48)
            row.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(9))
            val words = ui.column(on)
            words.addView(ui.label(label, 15f, TEXT, checked, on), ui.across())
            if (note.isNotEmpty()) words.addView(ui.label(note, 12.5f, DIM, on = on), ui.across())
            row.addView(words, ui.share(1f))
            if (checked) {
                row.addView(ImageView(on).apply { setImageDrawable(ui.icon(R_CHECK)) }, ui.wrap())
                chosen = row
            }
            row.setOnClickListener {
                dialog.dismiss()
                onPick()
            }
            body.addView(row, ui.across())
        }

        fun field(label: String, initial: String, type: Int): EditText {
            if (label.isNotEmpty()) body.addView(ui.label(label, 13f, DIM, on = on), inside(bottom = 5))
            val field = EditText(on)
            ui.style(field, 15f, TEXT, false)
            field.inputType = type
            // A password field goes back to the system's typeface.
            field.typeface = ui.regular
            field.background = ui.box(BAR, OUTLINE)
            field.setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(11))
            field.setText(initial)
            field.setSelection(field.text.length)
            body.addView(field, inside())
            typing = true
            return field
        }

        /** Why the answer cannot be taken; the dialog stays. */
        private fun say(text: String) {
            val line = problem ?: ui.label("", 13f, BAD, on = on).also {
                problem = it
                body.addView(it, inside())
            }
            line.text = text
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }

        /** [onYes] returns what is wrong, or null to close. */
        fun answer(yes: String, no: String = "Annuler", onNo: () -> Unit = {}, onYes: () -> String?) {
            close(no, onNo)
            bar.addView(ui.primary(yes, on) { onYes()?.let { say(it) } ?: dialog.dismiss() },
                ui.share(1.6f).apply { leftMargin = ui.dp(9) })
        }

        /** Only the buttons close it, not a tap next to it. */
        fun insist() = dialog.setCancelable(false)

        fun close(word: String, onClose: () -> Unit = {}) = bar.addView(ui.secondary(word, on) {
            dialog.dismiss()
            onClose()
        }, ui.share(1f))

        fun show() {
            dialog.setContentView(page)
            dialog.show()
            dialog.window?.let { window ->
                window.setBackgroundDrawable(ColorDrawable(0))
                val screen = on.resources.displayMetrics.widthPixels
                window.setLayout(minOf(screen - ui.dp(24), ui.dp(430)), WRAP_CONTENT)
                if (typing) window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or
                    @Suppress("DEPRECATION") WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            }
            chosen?.let { row -> scroll.post { scroll.scrollTo(0, row.top - scroll.height / 3) } }
        }
    }

    // ---- Other applications ---------------------------------------------------------

    fun copy(label: String, text: String) = toClipboard(ClipData.newPlainText(label, text))

    /** A key, or a link that holds keys: Android then hides it on the screen, and keyboards forget it. */
    fun copySecret(label: String, text: String) = toClipboard(ClipData.newPlainText(label, text).apply {
        description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    })

    private fun toClipboard(clip: ClipData) =
        (dialogContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)

    fun share(title: String, text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        dialogContext.startActivity(Intent.createChooser(send, title))
    }
}

private val R_RIGHT = com.atakmap.android.pluginmeshtastic.plugin.R.drawable.ic_right
private val R_CHECK = com.atakmap.android.pluginmeshtastic.plugin.R.drawable.ic_check

internal fun View.show(visible: Boolean) {
    visibility = if (visible) View.VISIBLE else View.GONE
}

/** Changing a text makes the page measure itself again, so only when it is another one. */
internal fun TextView.say(new: CharSequence) {
    if (text.toString() != new.toString()) text = new
}
