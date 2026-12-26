package com.atakmap.android.pluginmeshtastic.meshtastic

import android.util.Log
import com.geeksville.mesh.AdminProtos.AdminMessage
import com.geeksville.mesh.Portnums
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Sends settings to the connected radio and waits for its answers. It never decides on its
 * own to change anything: the only caller is the "Appliquer" button of the Settings tab.
 */
class RadioAdmin(
    private val myNode: () -> UInt?,
    private val transmit: (MeshProtos.ToRadio) -> Unit
) {
    companion object {
        private const val TAG = "RadioAdmin"
        private const val ANSWER_TIMEOUT_MS = 10_000L
    }

    /** null: accepted. Otherwise the reason the radio gave. */
    private val waiting = ConcurrentHashMap<Int, CompletableDeferred<String?>>()

    sealed class Answer {
        object Accepted : Answer()
        class Refused(val reason: String) : Answer()
        /** Some firmware does not acknowledge every setting; reading it back tells the truth. */
        object Silent : Answer()
    }

    suspend fun send(message: AdminMessage): Answer {
        val node = myNode() ?: return Answer.Refused("radio inconnue")
        val id = MeshProtos.DataPacket.generatePacketId()
        val answer = CompletableDeferred<String?>()
        waiting[id] = answer
        Log.i(TAG, "Sending ${message.payloadVariantCase} to our own radio, id=$id")
        try {
            transmit(packet(node, id, message, wantAck = true))
            val result = withTimeoutOrNull(ANSWER_TIMEOUT_MS) { answer.await() ?: "" }
            return when {
                result == null -> Answer.Silent
                result.isEmpty() -> Answer.Accepted
                else -> Answer.Refused(result)
            }
        } finally {
            waiting.remove(id)
        }
    }

    /** For the message that makes the radio restart: its answer rarely gets out in time. */
    fun sendWithoutWaiting(message: AdminMessage) {
        val node = myNode() ?: return
        transmit(packet(node, MeshProtos.DataPacket.generatePacketId(), message, wantAck = false))
    }

    /** An acknowledgement arrived; true when it was for a setting. */
    fun onAck(id: Int): Boolean = waiting.remove(id)?.complete(null) ?: false

    /** The radio refused a packet; true when it was a setting. */
    fun onError(id: Int, reason: String): Boolean = waiting.remove(id)?.complete(reason) ?: false

    private fun packet(node: UInt, id: Int, message: AdminMessage, wantAck: Boolean) = MeshProtos.ToRadio(
        packet = MeshProtos.DataPacket(
            to = node, from = node, id = id.toUInt(), bytes = message.toByteArray(),
            portNum = Portnums.PortNum.ADMIN_APP_VALUE, channel = 0, wantAck = wantAck, hopLimit = 3))
}
