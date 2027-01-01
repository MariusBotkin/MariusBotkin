package com.atakmap.android.pluginmeshtastic.meshtastic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.TimeZone

class RadioTextTest {
    private val utc = TimeZone.getTimeZone("UTC")

    @Test fun uptimeIsShort() {
        assertEquals("moins d'une minute", RadioText.uptime(42))
        assertEquals("12 min", RadioText.uptime(12 * 60 + 5))
        assertEquals("3 h 05", RadioText.uptime(3 * 3600 + 5 * 60))
        assertEquals("1 jour 4 h", RadioText.uptime(28 * 3600 + 59 * 60))
        assertEquals("12 jours 0 h", RadioText.uptime(12 * 86400))
    }

    @Test fun bluetoothBarsFollowThePower() {
        assertEquals(listOf(4, 4, 3, 2, 1), listOf(-45, -60, -70, -85, -95).map { RadioText.bluetoothBars(it) })
        assertEquals("not measured yet", 0, RadioText.bluetoothBars(0))
    }

    @Test fun shareOfTheAirNeverHidesALittle() {
        assertEquals("0 %", RadioText.percent(0f))
        assertEquals("moins de 0,1 %", RadioText.percent(0.02f))
        assertEquals("0,8 %", RadioText.percent(0.81f))
        assertEquals("4 %", RadioText.percent(4.01f))
    }

    @Test fun lockStateInWords() {
        fun of(state: LockdownState) = RadioText.lock(state, utc)
        assertEquals("cette radio n'a pas cette fonction", of(LockdownState.None))
        assertEquals("désactivé", of(LockdownState.Disabled))
        assertEquals("phrase secrète à choisir", of(LockdownState.NeedsProvision))
        assertEquals("radio verrouillée", of(LockdownState.Locked("")))
        assertEquals("radio verrouillée (needs_auth)", of(LockdownState.Locked("needs_auth")))
        assertEquals("activation…", of(LockdownState.Authenticating(LockdownAction.PROVISION)))
        assertEquals("désactivation, la radio redémarre…", of(LockdownState.Authenticating(LockdownAction.DISABLE)))
        assertEquals("déverrouillage…", of(LockdownState.Authenticating(LockdownAction.UNLOCK)))
        assertEquals("phrase secrète refusée", of(LockdownState.UnlockFailed(LockdownAction.UNLOCK)))
        assertEquals("trop d'essais, attendre 30 s", of(LockdownState.UnlockBackoff(30, LockdownAction.UNLOCK)))
        assertEquals("radio déverrouillée, encore 5 redémarrages", of(LockdownState.Unlocked(5, 0)))
        assertEquals("radio déverrouillée, encore 1 redémarrage, jusqu'au 12 janvier 2027 à 08:00",
            of(LockdownState.Unlocked(1, 1799740800)))
        assertEquals("verrouillage…", of(LockdownState.LockNowAcknowledged))
    }

    @Test fun whatIsWrongWithAPassphraseIsSaidInFrench() {
        assertEquals("Écris une phrase secrète.", LockdownCoordinator.validatePassphrase(""))
        assertEquals("Trop longue : 33 sur 32 permis, un accent compte double.", LockdownCoordinator.validatePassphrase("a".repeat(33)))
        assertNull(LockdownCoordinator.validatePassphrase("a".repeat(32)))
    }
}
