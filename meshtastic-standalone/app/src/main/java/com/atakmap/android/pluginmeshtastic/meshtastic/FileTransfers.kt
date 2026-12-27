package com.atakmap.android.pluginmeshtastic.meshtastic

import java.util.TreeSet
import kotlin.random.Random

/**
 * Moves files over a slow mesh that loses packets.
 *
 * The sender puts the first piece on air and asks who is there. Nobody answers: it stops, having
 * used almost no airtime. Otherwise it sends the pieces, asks what is missing, sends that again,
 * and so on until everybody who answered has the whole file. Receivers only ever speak when
 * asked, and on a channel they keep quiet about pieces somebody else has just asked for.
 *
 * One file is sent at a time, with pauses in which messages and positions pass. Everything here
 * runs on one thread, the one of [loop].
 */
class FileTransfers(private val radio: Radio, private val loop: Loop, private val events: Events,
                    private val random: Random = Random.Default) {
    interface Loop {
        fun now(): Long
        fun after(ms: Long, action: () -> Unit)
    }

    interface Radio {
        fun isReady(): Boolean
        fun myNode(): UInt?
        fun pace(): RadioPace
        /** Whether other radios repeat our packets, and need time for it. */
        fun relays(): Boolean
        /** Packets still waiting inside the radio. */
        fun backlog(): Int
        /**
         * Send to one radio, or to a whole channel when [to] is null. [reliable] lets the radio
         * insist until the other one confirms. [onRefused] tells why it will not send at all.
         */
        fun send(packet: FilePacket, to: UInt?, channel: Int, reliable: Boolean, onRefused: (String) -> Unit)
    }

    interface Events {
        fun onSending(id: Int, percent: Int)
        fun onSendEnd(id: Int, end: End)
        /** [have] tells which pieces are here. */
        fun onReceiving(from: UInt, id: Int, direct: Boolean, channel: Int, have: BooleanArray)
        /** The whole file is here; false when it does not check, and it is fetched again. */
        fun onReceived(from: UInt, id: Int, direct: Boolean, channel: Int, blob: ByteArray): Boolean
        /** Nothing more is coming for now. It goes on by itself if the sender comes back. */
        fun onReceiveStopped(from: UInt, id: Int, reason: String)
    }

    /** [receivers] is how many confirmed the whole file. */
    data class End(val ok: Boolean, val receivers: Int, val reason: String)

    // ---- Sending --------------------------------------------------------------------

    private class Outgoing(val id: Int, blob: ByteArray, val to: UInt?, val channel: Int) {
        val pieces: List<ByteArray> = blob.asList().chunked(FilePacket.CHUNK) { it.toByteArray() }
        val queue = TreeSet<Int>().apply { add(0) }
        /** Who answered, and whether they have everything. */
        val people = LinkedHashMap<UInt, Boolean>()
        val needed = HashSet<Int>()
        var asking = false
        var round = 0
        var silent = 0
        /** Questions in a row after which nobody asked for anything more. */
        var settled = 0
        var sent = 0
        var sentThisRound = 0
        var slowness = 1.0
        var percent = -1
        /** Since when the radio is away or not getting rid of its packets; 0 when all is well. */
        var stuckSince = 0L

        fun finished() = people.count { it.value }
    }

    private val waiting = ArrayDeque<Outgoing>()
    private var current: Outgoing? = null

    /** Send [blob]. With an [id] used before, only what is still missing goes out. */
    fun send(id: Int, blob: ByteArray, to: UInt?, channel: Int) {
        require(blob.isNotEmpty() && RadioPace.pieces(blob.size) <= FilePacket.MAX_COUNT) { "${blob.size} bytes" }
        if (current?.id == id || waiting.any { it.id == id }) return
        waiting.addLast(Outgoing(id, blob, to, channel))
        startNext()
    }

    fun cancel(id: Int) {
        val o = current
        if (o != null && o.id == id) {
            if (radio.isReady()) radio.send(FilePacket.Cancel(id), o.to, o.channel, o.to != null) {}
            finish(o, false, CANCELLED)
        } else if (waiting.removeAll { it.id == id }) {
            events.onSendEnd(id, End(false, 0, CANCELLED))
        }
    }

    private fun startNext() {
        if (current != null) return
        val next = waiting.removeFirstOrNull() ?: return
        current = next
        progress(next)
        step(next)
    }

    /** Send the next piece, or ask what is missing when there is none left. */
    private fun step(o: Outgoing) {
        if (current !== o) return
        val pace = radio.pace()
        val gap = (pace.gapMs(radio.relays()) * o.slowness).toLong()
        val away = !radio.isReady()
        if (away || radio.backlog() > MAX_BACKLOG) {
            val now = loop.now()
            if (o.stuckSince == 0L) o.stuckSince = now
            when {
                now - o.stuckSince < maxOf(STUCK_LIMIT_MS, 12 * pace.chunkMs) -> loop.after(maxOf(gap, 1000)) { step(o) }
                away -> finish(o, false, "la radio n'est plus connectée")
                else -> finish(o, false, "la radio n'arrive plus à émettre")
            }
            return
        }
        o.stuckSince = 0
        val index = o.queue.pollFirst()
        if (index == null) {
            ask(o, pace)
            return
        }
        if (o.sent > o.pieces.size * 5 + 20) {
            finish(o, false, "liaison trop mauvaise")
            return
        }
        o.sent++
        o.sentThisRound++
        put(o, FilePacket.Data(o.id, index, o.pieces.size, o.pieces[index]), false)
        if (current !== o) return
        if (o.people.isNotEmpty()) progress(o)
        loop.after(gap) { step(o) }
    }

    private fun ask(o: Outgoing, pace: RadioPace) {
        o.asking = true
        o.needed.clear()
        val round = ++o.round
        put(o, FilePacket.Ask(o.id, o.pieces.size, o.people.filterValues { it }.keys.toList()), o.to != null)
        if (current !== o) return
        val once = pace.answersMs(radio.relays(), o.to == null)
        loop.after(once * minOf(1 + o.silent, 3)) { if (o.round == round) endRound(o) }
    }

    /** The answers are in. */
    private fun endRound(o: Outgoing) {
        if (current !== o || !o.asking) return
        o.asking = false
        if (o.needed.isNotEmpty()) {
            // Many losses: leave the relays more time.
            if (o.sentThisRound >= 8 && o.needed.size * 4 > o.sentThisRound) o.slowness = minOf(o.slowness * 1.5, 3.0)
            o.silent = 0
            o.settled = 0
            o.sentThisRound = 0
            o.queue.addAll(o.needed)
        } else {
            if (o.people.isNotEmpty() && o.people.values.all { it }) {
                // On a channel, give somebody who was never heard so far another chance.
                if (++o.settled > EXTRA_ASKS) finish(o, true, "") else step(o)
                return
            }
            if (++o.silent >= (if (o.people.isEmpty()) ASKS_UNKNOWN else ASKS_KNOWN)) {
                finish(o, o.finished() > 0, if (o.finished() > 0) "" else NO_ANSWER)
                return
            }
        }
        step(o)
    }

    private fun onAnswer(o: Outgoing, from: UInt, need: FilePacket.Need?) {
        if (o.to != null && from != o.to) return
        o.people[from] = need == null
        if (need != null && o.asking) o.needed.addAll(need.missing.filter { it < o.pieces.size })
        if (o.to == null) return
        // Nobody else to wait for.
        if (need == null) finish(o, true, "") else endRound(o)
    }

    private fun put(o: Outgoing, packet: FilePacket, reliable: Boolean) =
        radio.send(packet, o.to, o.channel, reliable) { reason -> finish(o, false, reason) }

    private fun progress(o: Outgoing) {
        val left = if (o.people.isEmpty()) o.pieces.size else o.queue.size
        val percent = (100 * (o.pieces.size - left) / o.pieces.size).coerceIn(0, 99)
        if (percent <= o.percent) return
        o.percent = percent
        events.onSending(o.id, percent)
    }

    private fun finish(o: Outgoing, ok: Boolean, reason: String) {
        if (current !== o) return
        current = null
        events.onSendEnd(o.id, End(ok, o.finished(), reason))
        loop.after(0) { startNext() }
    }

    // ---- Receiving ------------------------------------------------------------------

    private data class Key(val from: UInt, val id: Int)

    private class Incoming(val key: Key, val direct: Boolean, val channel: Int, count: Int) {
        val pieces = arrayOfNulls<ByteArray>(count)
        var lastAt = 0L
        var stopped = false
        var answering = false
        /** Pieces somebody else asked for since the last question. */
        val askedByOthers = HashSet<Int>()

        fun missing(): Set<Int> = pieces.indices.filterTo(HashSet()) { pieces[it] == null }
    }

    private val incoming = LinkedHashMap<Key, Incoming>()
    private val complete = object : LinkedHashMap<Key, Boolean>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Boolean>?) = size > 60
    }

    /** Cancelled by their sender; pieces still on their way are dropped. A new question revives one. */
    private val cancelled = object : LinkedHashMap<Key, Boolean>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Boolean>?) = size > 60
    }

    /** Files of which some pieces are here. */
    val receiving: Int get() = incoming.size

    /** A packet from the mesh. [direct] when it was sent to this radio alone. */
    fun onPacket(from: UInt, direct: Boolean, channel: Int, bytes: ByteArray) {
        if (from == radio.myNode()) return
        val packet = FilePacket.decode(bytes) ?: return
        val key = Key(from, packet.id)
        when (packet) {
            is FilePacket.Data -> onData(key, direct, channel, packet)
            is FilePacket.Ask -> onAsk(key, direct, channel, packet)
            is FilePacket.Need -> {
                val o = current
                if (o != null && o.id == packet.id) onAnswer(o, from, packet)
                else incoming.values.filter { it.key.id == packet.id }.forEach { it.askedByOthers.addAll(packet.missing) }
            }
            is FilePacket.Done -> current?.let { if (it.id == packet.id) onAnswer(it, from, null) }
            is FilePacket.Cancel -> incoming.remove(key)?.let {
                cancelled[key] = true
                events.onReceiveStopped(from, packet.id, "annulé par l'autre")
            }
        }
    }

    private fun onData(key: Key, direct: Boolean, channel: Int, packet: FilePacket.Data) {
        if (key in complete || key in cancelled) return
        val i = find(key, direct, channel, packet.count) ?: return
        touch(i)
        if (i.pieces[packet.index] != null) return
        i.pieces[packet.index] = packet.bytes
        val have = BooleanArray(i.pieces.size) { i.pieces[it] != null }
        events.onReceiving(key.from, key.id, i.direct, i.channel, have)
        if (have.any { !it }) return
        val blob = i.pieces.fold(ByteArray(0)) { all, piece -> all + piece!! }
        if (events.onReceived(key.from, key.id, i.direct, i.channel, blob)) {
            incoming.remove(key)
            complete[key] = true
        } else {
            i.pieces.fill(null)
        }
    }

    private fun onAsk(key: Key, direct: Boolean, channel: Int, packet: FilePacket.Ask) {
        val me = radio.myNode() ?: return
        // On a channel everybody would answer at once.
        val wait = if (direct) 0 else random.nextLong(ANSWER_SPREAD * radio.pace().shortMs)
        if (key in complete) {
            if (me !in packet.done) loop.after(wait) { answer(key, direct, channel, FilePacket.Done(key.id)) }
            return
        }
        cancelled.remove(key)
        val i = find(key, direct, channel, packet.count) ?: return
        touch(i)
        if (i.answering) return
        i.answering = true
        i.askedByOthers.clear()
        loop.after(wait) {
            i.answering = false
            if (key in complete) answer(key, direct, channel, FilePacket.Done(key.id))
            else if (incoming[key] === i) {
                val missing = i.missing() - i.askedByOthers
                if (missing.isNotEmpty()) answer(key, direct, channel, FilePacket.Need(key.id, i.pieces.size, missing))
            }
        }
    }

    private fun answer(key: Key, direct: Boolean, channel: Int, packet: FilePacket) {
        if (radio.isReady()) radio.send(packet, if (direct) key.from else null, channel, direct) {}
    }

    private fun find(key: Key, direct: Boolean, channel: Int, count: Int): Incoming? {
        incoming[key]?.let { return if (it.pieces.size == count) it else null }
        while (incoming.size >= MAX_INCOMING) {
            val oldest = incoming.values.minByOrNull { it.lastAt } ?: break
            incoming.remove(oldest.key)
            if (!oldest.stopped) events.onReceiveStopped(oldest.key.from, oldest.key.id, INTERRUPTED)
        }
        return Incoming(key, direct, channel, count).also {
            it.lastAt = loop.now()
            incoming[key] = it
            watch(it, SILENCE_MS)
        }
    }

    private fun touch(i: Incoming) {
        i.lastAt = loop.now()
        if (!i.stopped) return
        i.stopped = false
        watch(i, SILENCE_MS)
    }

    private fun watch(i: Incoming, ms: Long) {
        loop.after(ms) {
            if (incoming[i.key] !== i || i.stopped) return@after
            val left = i.lastAt + SILENCE_MS - loop.now()
            if (left > 0) {
                watch(i, left)
            } else {
                i.stopped = true
                events.onReceiveStopped(i.key.from, i.key.id, INTERRUPTED)
            }
        }
    }

    companion object {
        const val MAX_INCOMING = 6
        const val CANCELLED = "annulé"
        const val INTERRUPTED = "interrompu"
        const val NO_ANSWER = "pas de réponse"
        private const val MAX_BACKLOG = 2
        private const val STUCK_LIMIT_MS = 60_000L
        private const val SILENCE_MS = 180_000L
        /** On a channel, answers come within this many short packets. */
        const val ANSWER_SPREAD = 4
        private const val ASKS_UNKNOWN = 5
        private const val ASKS_KNOWN = 8
        /** More questions on a channel once everybody known has the file. */
        const val EXTRA_ASKS = 2
    }
}
