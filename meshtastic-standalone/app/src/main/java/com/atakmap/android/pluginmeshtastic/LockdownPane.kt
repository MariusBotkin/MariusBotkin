package com.atakmap.android.pluginmeshtastic

import android.app.Dialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.widget.Toast
import com.atakmap.android.pluginmeshtastic.meshtastic.AtakMeshtasticBridge
import com.atakmap.android.pluginmeshtastic.meshtastic.LockdownAction
import com.atakmap.android.pluginmeshtastic.meshtastic.LockdownState
import com.atakmap.android.pluginmeshtastic.meshtastic.RadioText

/**
 * The passphrase that some radios can ask for: a section of the Settings tab, and the questions
 * that come up by themselves when the connected radio is locked.
 */
class LockdownPane(private val ui: PaneViews, private val atak: Context, private val bridge: AtakMeshtasticBridge) {
    private val handler = Handler(Looper.getMainLooper())
    private val column = ui.column()
    val view: View get() = column

    private var state: LockdownState = LockdownState.None
    private var question: Dialog? = null
    private var waiting: Dialog? = null
    private var countdown: Runnable? = null

    init { draw() }

    /** Call once the bridge runs; it starts and stops with the plugin. */
    fun start() = bridge.setLockdownListener(object : AtakMeshtasticBridge.LockdownListener {
        override fun onLockdownState(state: LockdownState) {
            handler.post { onState(state) }
        }
    })

    fun stop() {
        bridge.setLockdownListener(null)
        closeAll()
    }

    private fun draw() {
        column.removeAllViews()
        ui.fact(column, "Phrase secrète").set(RadioText.lock(state))
        val toggle = when (state) {
            LockdownState.Disabled -> "Activer"
            is LockdownState.Unlocked -> "Désactiver"
            is LockdownState.Locked, LockdownState.NeedsProvision, is LockdownState.UnlockFailed -> "Déverrouiller la radio"
            else -> return
        }
        val block = ui.column()
        block.setPadding(ui.dp(PaneViews.SIDE), ui.dp(12), ui.dp(PaneViews.SIDE), 0)
        val button = ui.secondary(toggle) { onToggle() }
        // The radio only locks at once on a connection that it trusts.
        if (state is LockdownState.Unlocked) ui.buttons(block, button to 0f, ui.secondary("Verrouiller maintenant") { confirmLock() } to 0f)
        else ui.buttons(block, button to 0f)
        column.addView(block, ui.across())
    }

    private fun onState(new: LockdownState) {
        state = new
        draw()
        when (new) {
            LockdownState.None -> {}
            LockdownState.NeedsProvision -> {
                closeWaiting()
                ask(LockdownAction.PROVISION)
            }
            // A passphrase kept on the phone was already tried, so somebody has to type it.
            is LockdownState.Locked -> {
                closeWaiting()
                ask(LockdownAction.UNLOCK)
            }
            is LockdownState.Authenticating, LockdownState.Disabled -> closeAll()
            is LockdownState.UnlockFailed -> {
                closeWaiting()
                say(if (new.action == LockdownAction.PROVISION) "La radio a refusé le verrouillage" else "Mauvaise phrase secrète")
                ask(new.action)
            }
            is LockdownState.UnlockBackoff -> {
                closeAll()
                wait(new.backoffSeconds, new.action)
            }
            is LockdownState.Unlocked -> {
                closeAll()
                say("Radio déverrouillée")
            }
            LockdownState.LockNowAcknowledged -> {
                closeAll()
                say("Radio verrouillée, déconnexion")
                bridge.disconnect()
            }
        }
    }

    private fun onToggle() {
        when (val now = state) {
            LockdownState.Disabled, LockdownState.NeedsProvision -> ask(LockdownAction.PROVISION)
            is LockdownState.Unlocked -> ask(LockdownAction.DISABLE)
            is LockdownState.UnlockFailed -> ask(now.action)
            is LockdownState.Locked -> ask(LockdownAction.UNLOCK)
            else -> {}
        }
    }

    /** One window for the three uses of the passphrase. */
    private fun ask(action: LockdownAction) {
        if (question?.isShowing == true) return
        val provision = action == LockdownAction.PROVISION
        val disable = action == LockdownAction.DISABLE
        val sheet = ui.sheet(if (provision) "Activer le verrouillage" else if (disable) "Désactiver le verrouillage" else "Déverrouiller la radio")
        if (provision) sheet.text("Le verrouillage chiffre les réglages gardés dans la radio et demande cette phrase " +
            "secrète à chaque connexion. Choisis-en une que tu sauras retaper.\n\n" +
            "Définitif : sur les radios compatibles, le port de débogage est aussi fermé pour toujours, " +
            "même si tu désactives le verrouillage plus tard.")
        if (disable) sheet.text("Tape la phrase secrète pour désactiver le verrouillage. La radio déchiffre ses réglages " +
            "et redémarre. Un port de débogage déjà fermé le reste.")
        val secret = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        val phrase = sheet.field("Phrase secrète (32 caractères au plus)", "", secret)
        val again = if (provision) sheet.field("Répète la phrase secrète", "", secret) else null
        fun number(label: String) = if (disable) null else sheet.field(label, "0", InputType.TYPE_CLASS_NUMBER)
        val boots = number("Redémarrages avant de redemander la phrase (1 à 255, 0 = valeur de la radio)")
        val hours = number("Durée de validité en heures (0 = sans limite)")
        val minutes = number("Durée d'une session en minutes (0 = sans limite)")
        sheet.insist()
        sheet.answer(if (provision) "Activer" else if (disable) "Désactiver" else "Déverrouiller",
            onNo = { bridge.dismissLockdownFailure() }) {
            val typed = phrase.text.toString()
            when {
                again != null && typed != again.text.toString() -> "Les deux phrases sont différentes."
                disable -> bridge.disableLockdown(typed)
                else -> {
                    val seconds = (minutes?.text.toString().toLongOrNull() ?: 0) * 60
                    bridge.submitLockdownPassphrase(typed, boots?.text.toString().toIntOrNull() ?: 0,
                        hours?.text.toString().toIntOrNull() ?: 0, seconds.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                }
            }
        }
        question = sheet.dialog
        sheet.show()
    }

    /** The radio refuses to be asked again for a while. */
    private fun wait(seconds: Int, action: LockdownAction) {
        val sheet = ui.sheet("Trop d'essais")
        var left = seconds
        val text = sheet.text("Nouvel essai dans $left s.")
        sheet.insist()
        sheet.close("Annuler") {
            closeWaiting()
            bridge.dismissLockdownFailure()
        }
        waiting = sheet.dialog
        sheet.show()
        countdown = object : Runnable {
            override fun run() {
                left--
                if (left > 0) {
                    text.text = "Nouvel essai dans $left s."
                    handler.postDelayed(this, 1000)
                } else {
                    closeWaiting()
                    if (state is LockdownState.UnlockBackoff) ask(action)
                }
            }
        }.also { handler.postDelayed(it, 1000) }
    }

    private fun closeWaiting() {
        countdown?.let { handler.removeCallbacks(it) }
        countdown = null
        waiting?.dismiss()
        waiting = null
    }

    private fun closeAll() {
        question?.dismiss()
        question = null
        closeWaiting()
    }

    private fun confirmLock() = ui.confirm("Verrouiller la radio maintenant ?",
        "La radio redémarre verrouillée. Il faudra la phrase secrète pour s'y reconnecter.", "Verrouiller") { bridge.lockNow() }

    private fun say(text: String) = Toast.makeText(atak, text, Toast.LENGTH_SHORT).show()
}
