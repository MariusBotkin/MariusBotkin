package com.atakmap.android.pluginmeshtastic

import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/**
 * Small building blocks for the tabs, in the style of the existing cards. Views use the
 * plugin's context, dialogs the map's: a dialog cannot be shown from a plugin context.
 */
class PaneViews(val context: Context, private val dialogContext: Context) {
    companion object {
        const val WHITE = 0xFFFFFFFF.toInt()
        const val GREY = 0xFFAAAAAA.toInt()
        const val GREEN = 0xFF66CC66.toInt()
        const val ORANGE = 0xFFFFB84D.toInt()
        const val RED = 0xFFFF6666.toInt()
        const val CARD = 0xFF2A2A2A.toInt()
        const val BLUE = 0xFF0066CC.toInt()
        const val SLATE = 0xFF4A5560.toInt()
    }

    fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    fun card(parent: LinearLayout, title: String): LinearLayout {
        val card = LinearLayout(context)
        card.orientation = LinearLayout.VERTICAL
        card.setBackgroundColor(CARD)
        card.setPadding(dp(12), dp(12), dp(12), dp(12))
        val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        params.bottomMargin = dp(8)
        parent.addView(card, params)
        text(card, title, 16f, WHITE).typeface = Typeface.DEFAULT_BOLD
        return card
    }

    fun text(parent: LinearLayout, text: String, size: Float = 12f, color: Int = GREY): TextView {
        val view = TextView(context)
        view.text = text
        view.textSize = size
        view.setTextColor(color)
        view.setPadding(0, 0, 0, dp(6))
        parent.addView(view, full())
        return view
    }

    fun button(parent: LinearLayout, text: String, color: Int = SLATE, onClick: () -> Unit): Button {
        val button = Button(context)
        button.text = text
        button.isAllCaps = false
        button.setTextColor(WHITE)
        button.backgroundTintList = android.content.res.ColorStateList.valueOf(color)
        button.setOnClickListener { onClick() }
        parent.addView(button, full())
        return button
    }

    /** A setting: its name, its value, and a tap to change it. */
    fun row(parent: LinearLayout, name: String, value: String, changed: Boolean = false, onClick: () -> Unit) {
        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.minimumHeight = dp(48)
        val label = TextView(context)
        label.text = name
        label.textSize = 14f
        label.setTextColor(GREY)
        row.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f))
        val current = TextView(context)
        current.text = "$value  ▾"
        current.textSize = 14f
        current.gravity = Gravity.END
        current.setTextColor(if (changed) ORANGE else WHITE)
        row.addView(current, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 3f))
        row.isClickable = true
        row.setOnClickListener { onClick() }
        parent.addView(row, full())
    }

    fun switch(parent: LinearLayout, text: String, note: String, checked: Boolean, onChange: (Boolean) -> Unit): Switch {
        val switch = Switch(context)
        switch.text = text
        switch.textSize = 14f
        switch.textOn = "Oui"
        switch.textOff = "Non"
        switch.switchMinWidth = dp(72)
        switch.setTextColor(WHITE)
        switch.isChecked = checked
        switch.setOnCheckedChangeListener { _, value -> onChange(value) }
        parent.addView(switch, full())
        text(parent, note)
        return switch
    }

    private fun full() =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    // ---- Dialogs --------------------------------------------------------------------

    fun choose(title: String, labels: List<String>, checked: Int, onPick: (Int) -> Unit) {
        AlertDialog.Builder(dialogContext).setTitle(title)
            .setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which ->
                dialog.dismiss()
                onPick(which)
            }
            .setNegativeButton("Annuler", null).show()
    }

    fun menu(title: String, items: List<Pair<String, () -> Unit>>) {
        AlertDialog.Builder(dialogContext).setTitle(title)
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
            .setNegativeButton("Annuler", null).show()
    }

    /** Ask for a text. [onOk] returns what is wrong with it, or null to accept it. */
    fun ask(title: String, note: String, initial: String, multiline: Boolean = false, onOk: (String) -> String?) {
        val box = LinearLayout(dialogContext)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(16), dp(8), dp(16), dp(8))
        val explanation = TextView(dialogContext)
        explanation.text = note
        box.addView(explanation)
        val field = EditText(dialogContext)
        field.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            (if (multiline) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
        field.setText(initial)
        field.setSelection(field.text.length)
        box.addView(field)
        val scroll = ScrollView(dialogContext)
        scroll.addView(box)
        val dialog = AlertDialog.Builder(dialogContext).setTitle(title).setView(scroll)
            .setPositiveButton("OK", null).setNegativeButton("Annuler", null).create()
        dialog.show()
        // Set after showing, so that a wrong entry leaves the dialog open.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val problem = onOk(field.text.toString())
            if (problem == null) dialog.dismiss() else field.error = problem
        }
    }

    fun confirm(title: String, message: String, yes: String, onYes: () -> Unit) {
        AlertDialog.Builder(dialogContext).setTitle(title).setMessage(message)
            .setPositiveButton(yes) { _, _ -> onYes() }.setNegativeButton("Annuler", null).show()
    }

    /** The same question, with the picture it is about on top. */
    fun confirmPicture(title: String, picture: Bitmap?, message: String, yes: String, onYes: () -> Unit) {
        val box = LinearLayout(dialogContext)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(16), dp(8), dp(16), dp(8))
        if (picture != null) box.addView(image(picture), full())
        val text = TextView(dialogContext)
        text.text = message
        text.textSize = 14f
        text.setPadding(0, dp(8), 0, 0)
        box.addView(text)
        val scroll = ScrollView(dialogContext)
        scroll.addView(box)
        AlertDialog.Builder(dialogContext).setTitle(title).setView(scroll)
            .setPositiveButton(yes) { _, _ -> onYes() }.setNegativeButton("Annuler", null).show()
    }

    fun showPicture(title: String, picture: Bitmap, action: String, onAction: () -> Unit) {
        AlertDialog.Builder(dialogContext).setTitle(title).setView(image(picture))
            .setPositiveButton("Fermer", null).setNeutralButton(action) { _, _ -> onAction() }.show()
    }

    private fun image(picture: Bitmap) = ImageView(dialogContext).apply {
        adjustViewBounds = true
        maxHeight = dialogContext.resources.displayMetrics.heightPixels / 2
        setImageBitmap(picture)
    }

    fun inform(title: String, message: String) {
        AlertDialog.Builder(dialogContext).setTitle(title).setMessage(message).setPositiveButton("OK", null).show()
    }

    fun copy(label: String, text: String) {
        val clipboard = dialogContext.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText(label, text))
    }

    fun share(title: String, text: String) {
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
            .putExtra(android.content.Intent.EXTRA_TEXT, text)
        dialogContext.startActivity(android.content.Intent.createChooser(send, title))
    }
}

internal fun View.show(visible: Boolean) {
    visibility = if (visible) View.VISIBLE else View.GONE
}

/** A view that the layout is known to contain. */
internal fun <T : View> View.part(id: Int): T = requireNotNull(findViewById<T>(id))
