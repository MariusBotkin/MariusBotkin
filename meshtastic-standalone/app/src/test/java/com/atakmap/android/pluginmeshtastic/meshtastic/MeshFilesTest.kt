package com.atakmap.android.pluginmeshtastic.meshtastic

import com.geeksville.mesh.ChannelProtos.Channel
import com.geeksville.mesh.ChannelProtos.ChannelSettings
import com.google.protobuf.ByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

/** Photos and files as the Chat tab shows them, on a simulated mesh. */
class MeshFilesTest {
    @get:Rule val temporary = TemporaryFolder()

    private inner class Station(air: SimulatedAir, node: UInt, val name: String) : SimulatedAir.Port(air, node),
        MeshFiles.Radio, MeshChat.Radio, MeshChat.Atak, MeshChat.Options {
        var key: ByteString = ChannelKeys.fromPassword("equipe")
        var knowsKeys = true
        var allowPublic = false
        var airUsed: Float? = 0f
        val notified = ArrayList<String>()
        val folder: File = temporary.newFolder(name)
        val chat = MeshChat(this, this, this, ChatStore(null))
        val files = MeshFiles(chat, this, this, this, folder)

        fun messages(conversation: String) = chat.store.conversation(conversation)

        override fun deliver(from: UInt, direct: Boolean, channel: Int, bytes: ByteArray) = files.onPacket(from, direct, channel, bytes)
        override fun isReady() = ready
        override fun myNode(): UInt? = node
        override fun airUsedPercent() = airUsed
        override fun hasKey(node: UInt) = knowsKeys
        override fun nodeName(node: UInt) = "Radio $node"
        override fun nodeChannel(node: UInt) = 0
        override fun announcesName() = true
        override fun channels() = listOf(Channel.newBuilder().setIndex(0).setRole(Channel.Role.PRIMARY)
            .setSettings(ChannelSettings.newBuilder().setName("TAK").setPsk(key)).build())
        override fun nextPacketId() = 1u
        override fun sendText(id: UInt, text: String, to: UInt?, channel: Int, onStatus: (ChatStatus, String) -> Unit) {}
        override fun callsign() = name
        override fun showRoom(senderUid: String, senderCallsign: String, text: String, messageId: String) {}
        override fun showDirect(senderUid: String, senderCallsign: String, text: String, messageId: String) {}
        override fun sendGeoChat(text: String, done: (Boolean) -> Unit) {}
        override fun notifyMessage(conversation: String, title: String, text: String) { notified.add("$conversation $title: $text") }
        override fun warn(text: String) {}
        override fun mode() = MeshChat.Mode.BOTH
        override fun gatewayChannel() = 0
        override fun showInAtak() = true
        override fun allowPublic() = allowPublic
    }

    private val photo = SharedFile("photo.webp", true, Random(5).nextBytes(9000))
    private val air = SimulatedAir()
    private lateinit var alpha: Station
    private lateinit var bravo: Station
    private val toBravo = ChatText.nodeId(0xb2u)
    private val toAlpha = ChatText.nodeId(0xa1u)

    @Before fun start() {
        alpha = Station(air, 0xa1u, "Alpha")
        bravo = Station(air, 0xb2u, "Bravo")
    }

    @Test fun aPhotoForTheTeam() {
        bravo.chat.onAtakUser(0xa1u, "ANDROID-1", "Alpha 1")
        assertNull(alpha.files.send("c0", photo))
        assertEquals(ChatStatus.WAITING, alpha.messages("c0").single().status)
        air.run(8)
        val half = bravo.messages("c0").single()
        assertEquals(ChatStatus.RECEIVING, half.status)
        val pieces = bravo.files.pieces(half)!!
        val total = RadioPace.pieces(photo.pack().size)
        assertEquals(total, pieces.size)
        assertTrue("$total", pieces.count { it } in 1 until total)
        assertEquals("${pieces.count { it }} morceaux sur $total", half.detail)
        air.run()

        val sent = alpha.messages("c0").single()
        assertEquals(ChatStatus.DELIVERED, sent.status)
        assertEquals("reçu par 1 personne", sent.detail)
        val got = bravo.messages("c0").single()
        assertEquals(ChatStatus.RECEIVED, got.status)
        assertEquals("Alpha 1", got.author)
        assertTrue(got.photo)
        assertEquals(bravo.folder, File(got.file).parentFile)
        assertArrayEquals(photo.bytes, File(got.file).readBytes())
        assertArrayEquals("the sender keeps what was sent", photo.bytes, File(sent.file).readBytes())
        assertEquals(listOf("c0 Alpha 1 · TAK: a envoyé une photo"), bravo.notified)
    }

    @Test fun theFirstPieceIsCountedToo() {
        alpha.files.send("c0", photo)
        air.heard = { _, to, packet -> to != 0xb2u || packet is FilePacket.Data && packet.index == 0 }
        air.run(8)
        val message = bravo.messages("c0").single()
        assertTrue(message.detail, message.detail.startsWith("1 morceau sur "))
        assertEquals(listOf(0), bravo.files.pieces(message)!!.indices.filter { bravo.files.pieces(message)!![it] })
        air.run()
        assertEquals("what arrived can still be seen", 1, bravo.files.pieces(bravo.messages("c0").single())!!.count { it })
        assertNull("nothing to show for what I send", alpha.files.pieces(alpha.messages("c0").single()))
    }

    @Test fun aFileForOnePerson() {
        val gpx = SharedFile("trace.gpx", false, "<gpx>${"<pt/>".repeat(3000)}</gpx>".toByteArray())
        assertNull(alpha.files.send(toBravo, gpx))
        air.run()
        assertEquals(ChatStatus.DELIVERED, alpha.messages(toBravo).single().status)
        val got = bravo.messages(toAlpha).single()
        assertEquals("trace.gpx", got.text)
        assertFalse(got.photo)
        assertArrayEquals(gpx.bytes, File(got.file).readBytes())
        assertEquals(listOf("$toAlpha Radio 161: a envoyé le fichier trace.gpx"), bravo.notified)
    }

    @Test fun twoFilesWithTheSameName() {
        val other = SharedFile("photo.webp", true, Random(6).nextBytes(500))
        alpha.files.send(toBravo, photo)
        alpha.files.send(toBravo, other)
        air.run()
        val got = bravo.messages(toAlpha)
        assertEquals(2, got.map { it.file }.distinct().size)
        assertArrayEquals(photo.bytes, File(got[0].file).readBytes())
        assertArrayEquals(other.bytes, File(got[1].file).readBytes())
    }

    @Test fun nothingLeavesOnAPublicChannel() {
        alpha.key = ByteString.copyFrom(byteArrayOf(1))
        assertTrue(alpha.files.send("c0", photo)!!.contains("public"))
        alpha.knowsKeys = false
        assertTrue("a private message would be readable too", alpha.files.send(toBravo, photo)!!.contains("clés"))
        alpha.knowsKeys = true
        assertNull(alpha.files.problem(toBravo, photo))
        alpha.allowPublic = true
        assertNull(alpha.files.problem("c0", photo))
        air.run()
        assertTrue(air.onAir.isEmpty())
        assertTrue(alpha.messages("c0").isEmpty())
    }

    @Test fun otherRefusals() {
        assertTrue(alpha.files.send("c0", SharedFile("a.bin", false, Random(1).nextBytes(40_000)))!!.contains("30 Ko"))
        alpha.airUsed = 9.8f
        assertTrue(alpha.files.send("c0", photo)!!.contains("limite légale"))
        alpha.airUsed = null
        alpha.ready = false
        assertTrue(alpha.files.send("c0", photo)!!.contains("pas connectée"))
    }

    @Test fun theTimeAnnouncedIsAboutRight() {
        for (conversation in listOf("c0", toBravo)) {
            val start = air.now
            val told = alpha.files.secondsFor(conversation, photo.pack().size)
            alpha.files.send(conversation, photo)
            while (alpha.messages(conversation).single().status == ChatStatus.WAITING) air.run(1)
            val took = (air.now - start) / 1000.0
            assertEquals("$conversation took $took s", took, told.toDouble(), took / 5)
        }
    }

    @Test fun durationsReadNaturally() {
        assertEquals("environ 10 secondes", MeshFiles.duration(4))
        assertEquals("environ 30 secondes", MeshFiles.duration(27))
        assertEquals("environ 1 minute", MeshFiles.duration(60))
        assertEquals("environ 2 minutes", MeshFiles.duration(110))
    }

    @Test fun failedThenSentAgain() {
        air.heard = { _, _, _ -> air.now > 200_000 }
        alpha.files.send(toBravo, photo)
        air.run(200)
        val failed = alpha.messages(toBravo).single()
        assertEquals(ChatStatus.FAILED, failed.status)
        assertTrue(failed.detail, failed.detail.startsWith("pas de réponse"))
        assertNull(alpha.files.resend(failed))
        assertEquals(ChatStatus.WAITING, alpha.messages(toBravo).single().status)
        air.run()
        assertEquals(ChatStatus.DELIVERED, alpha.messages(toBravo).single().status)
        assertArrayEquals(photo.bytes, File(bravo.messages(toAlpha).single().file).readBytes())
    }

    @Test fun aLostFileCannotBeSentAgain() {
        alpha.files.send(toBravo, photo)
        val message = alpha.messages(toBravo).single()
        File(message.file).delete()
        air.run()
        assertTrue(alpha.files.resend(message)!!.contains("n'est plus"))
    }

    @Test fun cancelling() {
        alpha.files.send(toBravo, photo)
        air.run(8)
        alpha.files.cancel(alpha.messages(toBravo).single())
        air.run()
        assertEquals("annulé", alpha.messages(toBravo).single().detail)
        val stopped = bravo.messages(toAlpha).single()
        assertEquals(ChatStatus.FAILED, stopped.status)
        assertEquals("annulé par l'autre", stopped.detail)
    }

    /** The mesh decides neither the folder nor which file is overwritten. */
    @Test fun aFileCannotEscapeItsFolder() {
        File(temporary.root, "secret.txt").writeText("intact")
        alpha.files.send(toBravo, SharedFile("../secret.txt", false, "piège".toByteArray()))
        air.run()
        assertEquals("intact", File(temporary.root, "secret.txt").readText())
        assertEquals(bravo.folder, File(bravo.messages(toAlpha).single().file).parentFile)
    }

    @Test fun aFullMemoryCardIsSaid() {
        bravo.folder.deleteRecursively()
        bravo.folder.writeText("not a folder")
        alpha.files.send(toBravo, photo)
        air.run()
        val message = bravo.messages(toAlpha).single()
        assertEquals(ChatStatus.FAILED, message.status)
        assertTrue(message.detail, message.detail.contains("enregistrer"))
    }
}
