package com.atakmap.android.pluginmeshtastic.meshtastic

import com.geeksville.mesh.ChannelProtos.Channel
import com.geeksville.mesh.ChannelProtos.ChannelSettings
import com.google.protobuf.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A small mesh: ATAK users with this plugin, and people who only have a radio. */
class MeshChatTest {
    private var now = 1_000_000L
    private var nextId = 1u
    private val stations = mutableListOf<Station>()

    private class Sent(val id: UInt, val text: String, val to: UInt?, val channel: Int, val onStatus: (ChatStatus, String) -> Unit)

    private inner class Station(val node: UInt, val name: String, val callsign: String? = null,
                                var mode: MeshChat.Mode = MeshChat.Mode.BOTH, val takRole: Boolean = false) :
        MeshChat.Radio, MeshChat.Atak, MeshChat.Options {
        val uid = "ANDROID-$node"
        /** What ATAK's All Chat Rooms shows, "who: text". */
        val room = mutableListOf<String>()
        val direct = mutableListOf<String>()
        /** What a Meshtastic app shows. */
        val texts = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val sent = mutableListOf<Sent>()
        val notified = mutableListOf<String>()
        var ready = true
        var allowPublic = false
        var showInAtak = true
        var linked = 0
        val heardOn = HashMap<UInt, Int>()
        val withoutKey = HashSet<UInt>()
        var channels = listOf(channel(0, Channel.Role.PRIMARY, "TAK", ChannelKeys.fromPassword("secret-equipe")))
        val chat = MeshChat(this, this, this, ChatStore(null)) { now }

        init { stations.add(this) }

        override fun isReady() = ready
        override fun myNode() = node
        override fun nodeName(node: UInt) = stations.firstOrNull { it.node == node }?.name
        override fun nodeChannel(node: UInt) = heardOn[node] ?: 0
        override fun hasKey(node: UInt) = node !in withoutKey
        override fun announcesName() = !takRole
        override fun channels() = channels
        override fun nextPacketId() = nextId++
        override fun sendText(id: UInt, text: String, to: UInt?, channel: Int, onStatus: (ChatStatus, String) -> Unit) {
            sent.add(Sent(id, text, to, channel, onStatus))
            for (other in stations) {
                if (other === this) continue
                if (to == null || to == other.node) other.texts.add(text)
                if (other.callsign != null) other.chat.onText(node, to ?: MeshProtos.ID_BROADCAST, id, channel, text)
            }
        }

        override fun callsign() = callsign ?: ""
        override fun showRoom(senderUid: String, senderCallsign: String, text: String, messageId: String) {
            room.add("$senderCallsign: $text")
        }
        override fun showDirect(senderUid: String, senderCallsign: String, text: String, messageId: String) {
            direct.add("$senderCallsign: $text")
        }
        override fun sendGeoChat(text: String, done: (Boolean) -> Unit) = tak(text, done)
        override fun notifyMessage(conversation: String, title: String, text: String) { notified.add("$conversation $title: $text") }
        override fun warn(text: String) { warnings.add(text) }

        override fun mode() = mode
        override fun gatewayChannel() = linked
        override fun showInAtak() = showInAtak
        override fun allowPublic() = allowPublic

        fun tak(text: String, done: (Boolean) -> Unit) {
            for (other in stations) {
                if (other === this || other.callsign == null) continue
                if (other.chat.onTakRoomChat(node, uid, callsign!!, text)) other.room.add("$callsign: $text")
            }
            done(true)
        }

        fun typeInAtak(text: String) = chat.sendRoomFromAtak(text, null) { done -> tak(text, done) }
        fun typeOnPhone(text: String, to: UInt? = null, channel: Int = 0) = sendText(nextId++, text, to, channel) { _, _ -> }
        fun history(conversation: String = "c0") = chat.store.conversation(conversation).map {
            (if (it.mine) "moi" else it.author) + ": " + it.text
        }
    }

    private fun channel(index: Int, role: Channel.Role, name: String, key: ByteString): Channel =
        Channel.newBuilder().setIndex(index).setRole(role)
            .setSettings(ChannelSettings.newBuilder().setName(name).setPsk(key)).build()

    @Test fun atakChatReachesEverybodyOnce() {
        val alpha = Station(1u, "Radio 1", "Alpha")
        val bravo = Station(2u, "Bravo", "Bravo")
        val walker = Station(3u, "Marcheur")
        alpha.typeInAtak("En position")
        assertEquals(listOf("Alpha: En position"), bravo.room)
        assertEquals("the name of the radio is not the callsign", listOf("Alpha: En position"), walker.texts)
        assertEquals(listOf("moi: En position"), alpha.history())
        assertEquals(listOf("Alpha: En position"), bravo.history())
        bravo.typeInAtak("Reçu")
        assertEquals(listOf("Bravo: Reçu"), alpha.room)
        assertEquals("the radio already says who it is", "Reçu", walker.texts.last())
    }

    @Test fun radioOnlyUserReachesAtak() {
        val alpha = Station(1u, "Radio 1", "Alpha")
        val walker = Station(3u, "Marcheur")
        walker.typeOnPhone("Je suis au pont")
        assertEquals(listOf("Marcheur: Je suis au pont"), alpha.room)
        assertEquals(listOf("Marcheur: Je suis au pont"), alpha.history())
    }

    @Test fun textBeforeTakIsStillShownOnce() {
        val alpha = Station(1u, "Radio 1", "Alpha")
        val bravo = Station(2u, "Bravo", "Bravo")
        bravo.chat.onAtakUser(1u, alpha.uid, "Alpha")
        bravo.chat.onText(1u, MeshProtos.ID_BROADCAST, 77u, 0, "Alpha: ok")
        assertEquals(listOf("Alpha: ok"), bravo.room)
        assertEquals(false, bravo.chat.onTakRoomChat(1u, alpha.uid, "Alpha", "ok"))
        assertEquals(1, bravo.history().size)
    }

    @Test fun sameWordTwiceIsHeardTwice() {
        val alpha = Station(1u, "Radio 1", "Alpha")
        val bravo = Station(2u, "Bravo", "Bravo")
        alpha.typeInAtak("ok")
        now += 4000
        alpha.typeInAtak("ok")
        assertEquals(listOf("Alpha: ok", "Alpha: ok"), bravo.room)
    }

    @Test fun oneHalfLostChangesNothing() {
        val alpha = Station(1u, "Radio 1", "Alpha")
        val bravo = Station(2u, "Bravo", "Bravo")
        // Only the text of the first message and only the TAK form of the second get through.
        bravo.chat.onAtakUser(1u, alpha.uid, "Alpha")
        bravo.chat.onText(1u, MeshProtos.ID_BROADCAST, 70u, 0, "Alpha: un")
        assertTrue(bravo.chat.onTakRoomChat(1u, alpha.uid, "Alpha", "deux"))
        assertEquals(listOf("Alpha: un", "Alpha: deux"), bravo.history())
    }

    @Test fun longMessageIsShownOnce() {
        val alpha = Station(1u, "Radio 1", "Alpha")
        val bravo = Station(2u, "Bravo", "Bravo")
        val walker = Station(3u, "Marcheur")
        val text = (1..60).joinToString(" ") { "message$it" }
        alpha.typeInAtak(text)
        assertEquals(listOf("Alpha: $text"), bravo.room)
        assertTrue(walker.texts.size > 1)
        assertEquals("the history shows what was typed", walker.texts.size, alpha.history().size)
        assertTrue(alpha.history().none { it.contains("Alpha:") })
    }

    @Test fun tooLongIsRefusedWithAReason() {
        val alpha = Station(1u, "Radio 1", "Alpha")
        alpha.typeInAtak("a".repeat(3000))
        assertTrue(alpha.sent.isEmpty())
        assertEquals(1, alpha.warnings.size)
    }

    @Test fun takRoleAlwaysSigns() {
        val alpha = Station(1u, "Alpha", "Alpha", takRole = true)
        val walker = Station(3u, "Marcheur")
        alpha.typeInAtak("ok")
        assertEquals(listOf("Alpha: ok"), walker.texts)
    }

    @Test fun modes() {
        val alpha = Station(1u, "Radio 1", "Alpha", MeshChat.Mode.TAK)
        val bravo = Station(2u, "Bravo", "Bravo", MeshChat.Mode.TEXT)
        val walker = Station(3u, "Marcheur")
        alpha.typeInAtak("un")
        assertTrue(walker.texts.isEmpty())
        assertEquals(listOf("Alpha: un"), bravo.room)
        bravo.typeInAtak("deux")
        assertEquals(listOf("deux"), walker.texts)
        assertEquals(listOf("Bravo: deux"), alpha.room)
    }

    @Test fun chatTabOnTheLinkedChannelReachesBothWorlds() {
        val alpha = Station(1u, "Radio 1", "Alpha")
        val bravo = Station(2u, "Bravo", "Bravo")
        val walker = Station(3u, "Marcheur")
        assertNull(alpha.chat.sendFromTab("c0", "Bonjour"))
        assertEquals(listOf("Alpha: Bonjour"), bravo.room)
        assertEquals(listOf("Alpha: Bonjour"), walker.texts)
        assertEquals(listOf("moi: Bonjour"), alpha.history())
    }

    @Test fun otherChannelsStayOutOfAtak() {
        val alpha = Station(1u, "Radio 1", "Alpha")
        val walker = Station(3u, "Marcheur")
        walker.typeOnPhone("salut", channel = 1)
        assertTrue(alpha.room.isEmpty())
        assertEquals(listOf("Marcheur: salut"), alpha.history("c1"))
        assertEquals(1, alpha.notified.size)
        assertNull(alpha.chat.sendFromTab("c1", "salut toi"))
        assertEquals("salut toi", walker.texts.last())
    }

    @Test fun privateMessages() {
        val alpha = Station(1u, "Radio 1", "Alpha")
        val bravo = Station(2u, "Bravo", "Bravo")
        val walker = Station(3u, "Marcheur")
        walker.typeOnPhone("pour toi", to = 1u)
        assertEquals(listOf("Marcheur: pour toi"), alpha.direct)
        assertTrue(bravo.direct.isEmpty() && bravo.room.isEmpty())
        alpha.chat.sendDirectFromAtak(3u, "merci")
        assertEquals(listOf("merci"), walker.texts)
        assertEquals(listOf("Marcheur: pour toi", "moi: merci"), alpha.history("!00000003"))
        // Somebody else's private message, if a radio ever hands it over, is ignored.
        bravo.chat.onText(3u, 1u, 99u, 0, "secret")
        assertTrue(bravo.history("!00000003").isEmpty())
    }

    @Test fun statusFollowsTheRadio() {
        val alpha = Station(1u, "Radio 1", "Alpha")
        alpha.chat.sendFromTab("!00000003", "tu es là ?")
        val sent = alpha.sent.single()
        sent.onStatus(ChatStatus.SENT, "")
        sent.onStatus(ChatStatus.FAILED, "la personne n'a pas répondu")
        val message = alpha.chat.store.conversation("!00000003").single()
        assertEquals(ChatStatus.FAILED, message.status)
        assertEquals("la personne n'a pas répondu", message.detail)
    }

    @Test fun nothingLeavesOnAPublicChannel() {
        val alpha = Station(1u, "Radio 1", "Alpha")
        alpha.channels = listOf(channel(0, Channel.Role.PRIMARY, "", ByteString.copyFrom(byteArrayOf(1))))
        val bravo = Station(2u, "Bravo", "Bravo")
        alpha.typeInAtak("position secrète")
        assertTrue(alpha.sent.isEmpty() && bravo.room.isEmpty())
        assertEquals(listOf(PUBLIC_CHANNEL), alpha.warnings)
        // Writing there in the Chat tab is an explicit choice: the text goes, the TAK half does not.
        assertNull(alpha.chat.sendFromTab("c0", "bonjour à tous"))
        assertEquals(1, alpha.sent.size)
        alpha.allowPublic = true
        alpha.typeInAtak("tant pis")
        assertEquals("Alpha: tant pis", bravo.room.last())
    }

    @Test fun radioAwayIsSaid() {
        val alpha = Station(1u, "Radio 1", "Alpha")
        alpha.ready = false
        assertNotNull(alpha.chat.sendFromTab("c0", "allo"))
        assertTrue(alpha.history().isEmpty())
    }

    @Test fun serverUsersAreRelayedUnderTheirOwnName() {
        val alpha = Station(1u, "Radio 1", "Alpha")
        val walker = Station(3u, "Marcheur")
        alpha.chat.sendRoomFromAtak("ordre du PC", "PC") { it(true) }
        assertEquals(listOf("PC: ordre du PC"), walker.texts)
        assertEquals(listOf("PC: ordre du PC"), alpha.history())
    }

    @Test fun severalUsersBehindOneRadioKeepTheirNames() {
        val bravo = Station(2u, "Bravo", "Bravo")
        Station(1u, "Radio 1", "Alpha")
        bravo.chat.onAtakUser(1u, "ANDROID-1", "Alpha")
        bravo.chat.onAtakUser(1u, "ANDROID-PC", "PC")
        bravo.chat.onText(1u, MeshProtos.ID_BROADCAST, 50u, 0, "PC: bonjour")
        assertEquals(listOf("PC: bonjour"), bravo.room)
        assertEquals(1u, bravo.chat.nodeOfContact("ANDROID-PC"))
        assertNull(bravo.chat.nodeOfContact("ANDROID-inconnu"))
    }

    @Test fun teamAndPlaceOfAnAtakUserAreKept() {
        val bravo = Station(2u, "Bravo", "Bravo")
        Station(1u, "Radio 1", "Alpha")
        assertNull(bravo.chat.atakUser(1u))
        bravo.chat.onAtakUser(1u, "ANDROID-1", "Alpha", "Cyan", Place(48.0, 2.0))
        // A chat message says neither where nor in which team.
        now += 5000
        bravo.chat.onAtakUser(1u, "ANDROID-1", "Alpha")
        val user = bravo.chat.atakUser(1u)!!
        assertEquals("Cyan", user.team)
        assertEquals(48.0, user.place!!.lat, 0.0)
        assertEquals("ANDROID-1", user.uid)
        assertEquals("Cyan", bravo.chat.teamOf("Alpha"))
        assertNull(bravo.chat.teamOf("Inconnu"))
        // Behind a radio that relays a server there is no single person.
        bravo.chat.onAtakUser(1u, "ANDROID-PC", "PC", "Red", null)
        assertNull(bravo.chat.atakUser(1u))
        assertEquals("Red", bravo.chat.teamOf("PC"))
    }

    @Test fun typedOnTheRadioItselfIsMine() {
        val alpha = Station(1u, "Radio 1", "Alpha")
        alpha.chat.onText(1u, MeshProtos.ID_BROADCAST, 500u, 0, "tapé sur la radio")
        assertEquals(listOf("moi: tapé sur la radio"), alpha.history())
        assertTrue(alpha.room.isEmpty())
    }

    @Test fun takDataIsOnlyTakenFromTheTeam() {
        val alpha = Station(1u, "Radio 1", "Alpha")
        alpha.channels = listOf(
            channel(0, Channel.Role.PRIMARY, "TAK", ChannelKeys.fromPassword("secret-equipe")),
            channel(1, Channel.Role.SECONDARY, "LongFast", ByteString.copyFrom(byteArrayOf(1))))
        alpha.heardOn[9u] = 1
        assertTrue("our channel", alpha.chat.takTrusted(2u, 0, false))
        assertFalse("a channel everybody has", alpha.chat.takTrusted(9u, 1, false))
        assertFalse("a channel we do not have", alpha.chat.takTrusted(9u, 5, false))
        assertTrue("privately, from somebody of our channel", alpha.chat.takTrusted(2u, 0, true))
        assertFalse("privately, from somebody met on the public channel", alpha.chat.takTrusted(9u, 0, true))
        alpha.withoutKey.add(3u)
        assertFalse("privately, from a radio that never said who it is", alpha.chat.takTrusted(3u, 0, true))
        alpha.channels = emptyList()
        assertFalse("before the channels are known", alpha.chat.takTrusted(2u, 0, false))
    }

    @Test fun takDataOfAPublicChannelIsTakenWhenTheUserAllowsIt() {
        val alpha = Station(1u, "Radio 1", "Alpha")
        alpha.channels = listOf(channel(0, Channel.Role.PRIMARY, "LongFast", ByteString.copyFrom(byteArrayOf(1))))
        assertFalse(alpha.chat.takTrusted(2u, 0, false))
        alpha.allowPublic = true
        assertTrue(alpha.chat.takTrusted(2u, 0, false))
        assertTrue(alpha.chat.takTrusted(2u, 0, true))
    }
}
