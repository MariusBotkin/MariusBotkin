package com.atakmap.android.pluginmeshtastic.meshtastic

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** What the connected radio says about itself, in words. */
object RadioText {
    fun uptime(seconds: Int): String {
        val minutes = seconds / 60
        val hours = minutes / 60
        val days = hours / 24
        return when {
            minutes == 0 -> "moins d'une minute"
            hours == 0 -> "$minutes min"
            days == 0 -> "$hours h ${(minutes % 60).toString().padStart(2, '0')}"
            else -> "$days jour${if (days > 1) "s" else ""} ${hours % 24} h"
        }
    }

    /** Out of four; 0 while the phone has not measured it. */
    fun bluetoothBars(dbm: Int): Int = when {
        dbm >= 0 -> 0
        dbm >= -60 -> 4
        dbm >= -70 -> 3
        dbm >= -85 -> 2
        else -> 1
    }

    fun percent(value: Float): String =
        if (value > 0 && value < 0.05f) "moins de 0,1 %" else NodeText.decimal(value.toDouble()) + " %"

    fun lock(state: LockdownState, zone: TimeZone = TimeZone.getDefault()): String = when (state) {
        LockdownState.None -> "cette radio n'a pas cette fonction"
        LockdownState.Disabled -> "désactivé"
        LockdownState.NeedsProvision -> "phrase secrète à choisir"
        is LockdownState.Locked -> "radio verrouillée" + if (state.reason.isEmpty()) "" else " (${state.reason})"
        is LockdownState.Authenticating -> when (state.action) {
            LockdownAction.PROVISION -> "activation…"
            LockdownAction.DISABLE -> "désactivation, la radio redémarre…"
            LockdownAction.UNLOCK -> "déverrouillage…"
        }
        is LockdownState.UnlockFailed -> "phrase secrète refusée"
        is LockdownState.UnlockBackoff -> "trop d'essais, attendre ${state.backoffSeconds} s"
        is LockdownState.Unlocked -> "radio déverrouillée, encore ${state.bootsRemaining} redémarrage" +
            (if (state.bootsRemaining > 1) "s" else "") +
            if (state.validUntilEpoch > 0) ", jusqu'au " + SimpleDateFormat("d MMMM yyyy 'à' HH:mm", Locale.FRANCE)
                .apply { timeZone = zone }.format(Date(state.validUntilEpoch * 1000)) else ""
        LockdownState.LockNowAcknowledged -> "verrouillage…"
    }
}
