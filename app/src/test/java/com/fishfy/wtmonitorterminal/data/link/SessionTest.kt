package com.fishfy.wtmonitorterminal.data.link

import com.fishfy.wtmonitorterminal.settings.LinkConfig
import com.fishfy.wtmonitorterminal.settings.newClientId
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicReference

class SessionTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private fun listener() = ServerSocket(0, 4, loopback).apply { soTimeout = 11000 }
    private fun client(port: Int, nick: () -> String = { "" }) = Session(
        LinkConfig("test.invalid", port, "ab".repeat(16), true, 4), newClientId(), nick
    ) { _, actual -> InetSocketAddress(loopback, actual) }

    private fun OutputStream.packet(packet: Packet) {
        val length = packet.payload.size + 2
        for (i in 0..3) write(length ushr (8 * i))
        write(packet.type)
        write(packet.flags)
        write(packet.payload)
        flush()
    }

    private fun Socket.reader() = DataInputStream(getInputStream().buffered()).also { soTimeout = 7000 }

    private fun DataInputStream.hello(type: Int): Map<String, String> {
        val packet = receive(type)
        val words = packet.payload.decodeToString().split(' ')
        assertEquals(listOf("v=4"), words.filter { it.substringBefore('=') == "v" })
        assertEquals(listOf("snap_layout=2"), words.filter { it.substringBefore('=') == "snap_layout" })
        assertFalse(words.any { it.startsWith("snap_v=") })
        val fields = packet.fields()
        if (type == HELLO) assertEquals("1", fields["lz4"])
        return fields
    }

    @Test fun duplicatesExpireAndRollbackReplacesStream() {
        val feed = Feed()
        val decoder = Decoder()
        val frame = decoder.feed(snap(95))!!
        assertTrue(feed.accept(frame, 2000))
        assertFalse(feed.accept(frame, 4999))
        assertFalse(feed.stale(4999))
        assertTrue(feed.stale(5000))
        assertSame(frame, feed.snapshot)
        assertEquals(1L, feed.count)
        feed.accept(decoder.feed(snap(1))!!, 5100)
        assertFalse(feed.stale(5100))
        assertEquals(1L, feed.stream)
        assertEquals(2L, feed.count)
    }

    @Test fun sameSequenceInADifferentModeVersionOrFallbackIsANewFrame() {
        val feed = Feed()
        val first = Decoder().feed(snap(7))!!
        assertTrue(feed.accept(first, 1000))
        assertTrue(feed.accept(first.copy(modeVersion = first.modeVersion + (1uL shl 32)), 1100))
        assertEquals(1L, feed.stream)
        assertTrue(feed.accept(first.copy(fallback = true), 1200))
        assertEquals(2L, feed.stream)
        assertFalse(feed.accept(first.copy(fallback = true), 3999))
        assertTrue(feed.stale(4200))
        assertEquals(3L, feed.count)
    }

    @Test fun heartbeatAndFallbackDeadlinesNeverExtendGraceOnFailedRetry() {
        val time = Deadlines()
        time.connected(10)
        assertFalse(time.heartbeatExpired(5009))
        assertTrue(time.heartbeatExpired(5010))
        time.lost(5010, true)
        time.lost(8000, true)
        assertFalse(time.graceExpired(15009))
        assertTrue(time.graceExpired(15010))
        time.connected(15500)
        assertFalse(time.graceExpired(50000))
        time.closeEnd = 20500
        time.lastPong = 20400
        assertTrue(time.heartbeatExpired(20500))
        time.lost(20501, false)
        assertNull(time.graceEnd)
    }

    @Test fun keyRejectionStopsSessionRatherThanRetrying() = runBlocking {
        listener().use { hb ->
            val report = MutableStateFlow(LinkStatus())
            val session = launch { client(hb.localPort).run { report.value = it } }
            withContext(Dispatchers.IO) {
                hb.accept().use { peer ->
                    val hello = peer.reader().hello(HELLO)
                    assertEquals("4", hello["v"])
                    assertEquals("1", hello["lz4"])
                    assertEquals(32, hello["cid"]?.length)
                    peer.getOutputStream().send(BYE, "code=2")
                }
            }
            withTimeout(3000) { session.join() }
            assertFalse(report.value.active)
            assertEquals("客户端密钥错误", report.value.problem)
        }
    }

    @Test fun missingPongsRetainOnlyTheLiveStreamForTenMoreSeconds() = runBlocking {
        listener().use { hb -> listener().use { data ->
            val report = MutableStateFlow(LinkStatus())
            val instance = client(hb.localPort)
            val session = launch { instance.run { report.value = it } }
            val heart = launch(Dispatchers.IO) {
                hb.accept().use { peer ->
                    val input = peer.reader()
                    input.hello(HELLO)
                    peer.getOutputStream().send(WELCOME,
                        "v=4 snap_layout=2 sid=fake tok=test ttl=60 hb=400 srv=4,test.invalid,${data.localPort},1,0")
                    // Drain PINGs without answering; subsequent HELLOs never receive WELCOME.
                    try { while (isActive) input.receive(PING) }
                    catch (e: Refused) { assertEquals(0, e.code) }
                }
            }
            val stream = launch(Dispatchers.IO) {
                data.accept().use { peer ->
                    val input = peer.reader()
                    input.hello(DHELLO)
                    val out = peer.getOutputStream()
                    out.send(DACK, "ok=1 v=4 snap_layout=2")
                    input.receive(DSTART)
                    var seq = 1
                    while (isActive) {
                        try { out.packet(snap(seq, flags = if (seq == 1) 1 else 0)) } catch (_: IOException) { break }
                        seq++
                        delay(150)
                    }
                }
            }
            try {
                withTimeout(23000) {
                    report.first { it.full && it.heartbeat }
                    val start = monotonic()
                    val recovering = report.first { it.full && !it.heartbeat }
                    val lost = monotonic()
                    assertTrue(lost - start in 4000..7000)
                    val stopped = report.first { it.server == null && !it.heartbeat }
                    assertTrue(monotonic() - lost in 9000..12000)
                    assertTrue(stopped.count > recovering.count + 15)
                    assertNull(instance.latest)
                    assertFalse(stopped.full)
                }
            } finally {
                session.cancelAndJoin()
                heart.cancelAndJoin()
                stream.cancelAndJoin()
            }
        } }
    }

    @Test fun quotaFallbackAndRecoveryRequireRealSnapshotAndCloseAcknowledgement() = runBlocking {
        listener().use { hb -> listener().use { data ->
            val report = MutableStateFlow(LinkStatus())
            val session = launch { client(hb.localPort).run { report.value = it } }
            val askedToStop = CompletableDeferred<Unit>()
            val allowAck = CompletableDeferred<Unit>()
            val firstAck = CompletableDeferred<Unit>()
            val reject = CompletableDeferred<Unit>()
            val heart = launch(Dispatchers.IO) {
                hb.accept().use { peer ->
                    val input = peer.reader()
                    input.hello(HELLO)
                    val out = peer.getOutputStream()
                    out.send(WELCOME, "v=4 snap_layout=2 lz4=1 sid=s tok=initial ttl=60 hb=300 srv=4,test.invalid,${data.localPort},1,0")
                    try {
                        while (isActive) {
                            val packet = input.receive(PING, FB_ON, FB_OFF)
                            when (packet.type) {
                                PING -> out.send(PONG, packet.payload.decodeToString())
                                FB_ON -> {
                                    out.send(CTRL, "cmd=token tok=renewed ttl=60")
                                    out.packet(meta("fallback"))
                                    out.packet(Packet(SNAP, lz4Literal(snap(1, 2).payload), FRAME_FLAG_LZ4))
                                }
                                FB_OFF -> {
                                    out.packet(snap(600, 2))
                                    askedToStop.complete(Unit)
                                    allowAck.await()
                                    out.send(CTRL, "cmd=fb_off_ack")
                                }
                            }
                        }
                    } catch (e: Refused) { assertEquals(0, e.code) }
                }
            }
            val stream = launch(Dispatchers.IO) {
                repeat(2) { index ->
                    data.accept().use { peer ->
                        val input = peer.reader()
                        val hello = input.hello(DHELLO)
                        assertEquals(if (index == 0) "initial" else "renewed", hello["tok"])
                        assertEquals("1", hello["lz4"])
                        val out = peer.getOutputStream()
                        out.send(DACK, "ok=1 v=4 snap_layout=2 lz4=$index")
                        input.receive(DSTART)
                        if (index == 0) {
                            firstAck.complete(Unit)
                            reject.await()
                            out.send(DBYE, "code=4")
                        } else {
                            out.packet(meta("normal"))
                            out.packet(snap(2, flags = 1, extra = true))
                            try { input.receive(DSTART) } catch (e: Refused) { assertEquals(0, e.code) }
                        }
                    }
                }
            }
            try {
                withTimeout(13500) {
                    firstAck.await()
                    val waiting = report.first { it.heartbeat && it.label == "等待正式首帧" }
                    assertFalse(waiting.full)
                    assertNull(waiting.snapshot)
                    reject.complete(Unit)
                    val degraded = report.first { it.fallback && !it.stale }
                    assertTrue(requireNotNull(degraded.receivedAt) <= monotonic())
                    assertEquals("fallback", degraded.snapshot!!.players.single().name)
                    assertTrue(degraded.heartbeatLz4)
                    assertFalse(degraded.dataLz4)
                    assertTrue(degraded.snapshot.units.isEmpty())
                    assertTrue(degraded.problem.contains("配额"))
                    assertFalse(degraded.full)
                    val expired = report.first { it.stale }
                    assertEquals(degraded.receivedAt, expired.receivedAt)
                    assertEquals(1L, expired.snapshot?.seq)
                    askedToStop.await()
                    val full = report.first { it.full && it.closingFallback }
                    assertTrue(requireNotNull(full.receivedAt) > requireNotNull(degraded.receivedAt))
                    assertEquals("normal", full.snapshot!!.players.single().name)
                    assertTrue(full.heartbeatLz4 && full.dataLz4)
                    assertEquals(1, full.snapshot.units.size)
                    assertEquals(2L, full.snapshot.seq)
                    allowAck.complete(Unit)
                    val ready = report.first { it.full && !it.closingFallback }
                    assertEquals(2L, ready.count)
                    assertEquals(4, ready.server)
                }
            } finally {
                allowAck.complete(Unit)
                reject.complete(Unit)
                session.cancelAndJoin()
                heart.cancelAndJoin()
                stream.cancelAndJoin()
            }
        } }
    }

    private suspend fun checkNickUpdates(nick: AtomicReference<String>, stats: Channel<String>) {
        val name = "切换 / 玩家+"
        val expected = "nick=${encodeNick(name)}"
        withTimeout(4000) {
            nick.set(name)
            assertEquals(expected, stats.receive())
            nick.set("")
            assertEquals("nick=", stats.receive())
            nick.set(name)
            assertEquals(expected, stats.receive())
        }
    }

    @Test fun clearDuringHandshakeIsSentOnlyOnceOnTheFallbackHeartbeat() = runBlocking {
        listener().use { hb ->
            val nick = AtomicReference("Pilot One")
            val session = launch { client(hb.localPort) { nick.get() }.run {} }
            try {
                withContext(Dispatchers.IO) {
                    hb.accept().use { peer ->
                        val input = peer.reader()
                        val out = peer.getOutputStream()
                        assertEquals("Pilot%20One", input.hello(HELLO)["nick"])
                        nick.set("  ")
                        out.send(WELCOME, "v=4 snap_layout=2 sid=s tok=t ttl=60 hb=200")
                        val updates = mutableListOf<String>()
                        var pings = 0
                        var fallback = false
                        while (pings < 3) {
                            val packet = input.receive(PING, STATS, FB_ON)
                            when (packet.type) {
                                PING -> {
                                    out.send(PONG, packet.payload.decodeToString())
                                    pings++
                                }
                                STATS -> updates.add(packet.payload.decodeToString())
                                FB_ON -> {
                                    fallback = true
                                    out.packet(snap(1, flags = 3))
                                }
                            }
                        }
                        assertTrue(fallback)
                        assertEquals(listOf("nick="), updates)
                    }
                }
            } finally {
                session.cancelAndJoin()
            }
        }
    }

    @Test fun layoutTwoLz4SessionDecodesCompressedAndPlainFramesAndReportsNick() = runBlocking {
        listener().use { hb -> listener().use { data ->
            val report = MutableStateFlow(LinkStatus())
            val seen = java.util.Collections.synchronizedList(mutableListOf<Snapshot>())
            val nick = AtomicReference("Test Pilot+1")
            val helloFields = CompletableDeferred<Map<String, String>>()
            val dhelloFields = CompletableDeferred<Map<String, String>>()
            val stats = Channel<String>(Channel.UNLIMITED)
            val session = launch {
                client(hb.localPort) { nick.get() }.run {
                    report.value = it
                    it.snapshot?.let(seen::add)
                }
            }
            val heart = launch(Dispatchers.IO) {
                hb.accept().use { peer ->
                    val input = peer.reader()
                    helloFields.complete(input.hello(HELLO))
                    val out = peer.getOutputStream()
                    out.send(WELCOME,
                        "v=4 snap_layout=2 sid=s3 tok=t3 ttl=60 hb=300 mode=1 mver=5 srv=4,test.invalid,${data.localPort},1,0 lz4=1")
                    try {
                        while (isActive) {
                            val packet = input.receive(PING, STATS, FB_ON, FB_OFF)
                            when (packet.type) {
                                PING -> out.send(PONG, packet.payload.decodeToString())
                                STATS -> stats.send(packet.payload.decodeToString())
                                FB_ON -> { }
                                FB_OFF -> out.send(CTRL, "cmd=fb_off_ack")
                            }
                        }
                    } catch (e: Refused) { assertEquals(0, e.code) }
                }
            }
            val stream = launch(Dispatchers.IO) {
                data.accept().use { peer ->
                    val input = peer.reader()
                    dhelloFields.complete(input.hello(DHELLO))
                    val out = peer.getOutputStream()
                    out.send(DACK, "ok=1 code=0 t1=1 mode=1 mver=5 v=4 snap_layout=2 lz4=1")
                    input.receive(DSTART)
                    out.packet(meta("Pilot One"))
                    val compressed = snap(1, flags = 1, observers = 4, confidence = 3)
                    out.packet(Packet(SNAP, lz4Literal(compressed.payload), FRAME_FLAG_LZ4))
                    delay(150)
                    var seq = 2
                    while (isActive) {
                        try { out.packet(snap(seq++, observers = 2, confidence = 0)) }
                        catch (_: IOException) { break }
                        delay(150)
                    }
                }
            }
            try {
                withTimeout(8000) {
                    while (seen.none { it.version == 4 && it.seq == 1L }) delay(20)
                    while (seen.none { it.version == 4 && it.seq == 2L }) delay(20)
                }
                val first = seen.first { it.version == 4 && it.seq == 1L }
                assertEquals(4, first.players.single().observerCount)
                assertEquals(3, first.players.single().confidenceFlags)
                assertEquals("Pilot One", first.players.single().name)
                val second = seen.first { it.version == 4 && it.seq == 2L }
                assertEquals(0, second.players.single().confidenceFlags)

                withTimeout(4000) { report.first { it.protocol == 4 && it.lz4 && it.full } }
                val hello = withTimeout(2000) { helloFields.await() }
                assertEquals("4", hello["v"])
                assertEquals("1", hello["lz4"])
                assertEquals("Test%20Pilot+1", hello["nick"])
                val dhello = withTimeout(2000) { dhelloFields.await() }
                assertEquals("4", dhello["v"])
                assertEquals("1", dhello["lz4"])
                assertEquals("s3", dhello["sid"])

                checkNickUpdates(nick, stats)
            } finally {
                session.cancelAndJoin()
                heart.cancelAndJoin()
                stream.cancelAndJoin()
            }
        } }
    }

    @Test fun incompatibleWelcomeOrExplicitRejectionEndsTheRequestWithoutDowngrade() = runBlocking {
        for (reply in listOf(null, "v=4", "v=4 snap_layout=1", "v=3 snap_layout=2", "v=2 snap_layout=2",
            "v=4 snap_layout=2 snap_layout=2", "v=4 v=4 snap_layout=2", "v=4 snap_layout=", "v=4 snap_layout=2 lz4=")) {
            listener().use { hb ->
                val report = MutableStateFlow(LinkStatus())
                val job = launch { client(hb.localPort).run { report.value = it } }
                try {
                    withContext(Dispatchers.IO) {
                        hb.accept().use { peer ->
                            assertFalse(peer.reader().hello(HELLO).containsKey("nick"))
                            val out = peer.getOutputStream()
                            if (reply == null) out.send(BYE, "code=1")
                            else out.send(WELCOME, "$reply sid=s tok=t ttl=60000 hb=400 mver=0")
                            withTimeout(2000) { job.join() }
                        }
                    }
                    assertFalse(report.value.active)
                    assertTrue(report.value.problem.contains("v4 布局 2"))
                    assertEquals(0L, report.value.count)
                    assertNull(report.value.snapshot)
                } finally { job.cancelAndJoin() }
            }
        }
    }

    @Test fun failedProbeOrInvalidFirstFrameNeverReplacesTheGoodCompressedNode() = runBlocking {
        val invalidAcks = listOf("ok=1 v=4", "ok=1 v=3 snap_layout=2", "ok=1 v=4 snap_layout=2 ok=1",
            "ok=1 v=4 snap_layout=2 code=0 code=0", "ok=1 v=4 snap_layout=2 lz4=1 lz4=1")
        for (bad in invalidAcks + listOf("delta", "unauthorized")) {
            listener().use { hb -> listener().use { preferred -> listener().use { alternative ->
                val report = MutableStateFlow(LinkStatus())
                val job = launch { client(hb.localPort).run { report.value = it } }
                try {
                    withContext(Dispatchers.IO) {
                        hb.accept().use { heart ->
                            heart.reader().hello(HELLO)
                            val nodes = "4,test.invalid,${preferred.localPort},1,0;5,test.invalid,${alternative.localPort},1,0"
                            heart.getOutputStream().send(WELCOME,
                                "v=4 snap_layout=2 lz4=1 sid=s tok=t ttl=60000 hb=400 srv=$nodes")
                            preferred.accept().use { first -> alternative.accept().use { second ->
                                val a = first.reader()
                                val b = second.reader()
                                assertEquals("4", a.hello(DHELLO)["srv"])
                                assertEquals("5", b.hello(DHELLO)["srv"])
                                val out = first.getOutputStream()
                                out.send(DACK, if (bad in invalidAcks) bad else "ok=1 v=4 snap_layout=2")
                                second.getOutputStream().send(DACK, "ok=1 code=0 v=4 snap_layout=2 lz4=1")
                                if (bad !in invalidAcks) {
                                    a.receive(DSTART)
                                    out.write(ViewerFixtures.bytes(if (bad == "delta") "17-d1-v4.bin" else "02-ground-v4-lz4.bin"))
                                }
                                // A rejected acknowledgement must close before a DataStart is sent.
                                assertEquals(DBYE, assertThrows(Refused::class.java) { a.receive(DSTART) }.messageType)
                                b.receive(DSTART)
                                second.getOutputStream().write(ViewerFixtures.bytes("02-ground-v4-lz4.bin"))
                                val full = withTimeout(2000) { report.first { it.full } }
                                assertEquals(5, full.server)
                                assertEquals(1L, full.count)
                                assertTrue(full.heartbeatLz4 && full.dataLz4)
                                assertEquals("一号", full.snapshot!!.players.first().name)
                            } }
                        }
                    }
                } finally { job.cancelAndJoin() }
            } } }
        }
    }

    @Test fun v4SameSequenceRoomTransitionSurvivesBothDeduplicationChecks() = runBlocking {
        listener().use { hb -> listener().use { data ->
            val reports = Channel<LinkStatus>(Channel.UNLIMITED)
            val session = launch { client(hb.localPort).run { if (it.full) reports.send(it) } }
            try {
                withContext(Dispatchers.IO) {
                    hb.accept().use { heart ->
                        assertEquals("4", heart.reader().hello(HELLO)["v"])
                        heart.getOutputStream().send(WELCOME,
                            "v=4 snap_layout=2 sid=s tok=t ttl=60 hb=400 lz4=1 srv=4,test.invalid,${data.localPort},1,0")
                        data.accept().use { socket ->
                            val reader = socket.reader()
                            val hello = reader.hello(DHELLO)
                            assertEquals("4", hello["v"])
                            assertEquals("1", hello["lz4"])
                            val out = socket.getOutputStream()
                            out.send(DACK, "ok=1 v=4 snap_layout=2")
                            reader.receive(DSTART)
                            out.write(ViewerFixtures.bytes("10-room-switch-v4.bin"))
                            val first = withTimeout(3000) { reports.receive() }
                            val second = withTimeout(3000) {
                                var next = reports.receive()
                                while (next.count == first.count) next = reports.receive()
                                next
                            }
                            assertEquals(first.stream + 1, second.stream)
                            assertTrue(second.heartbeatLz4)
                            assertFalse(second.dataLz4)
                            assertFalse(second.lz4)
                            assertEquals(first.snapshot!!.seq, second.snapshot!!.seq)
                            assertNotEquals(first.snapshot.players[0].name, second.snapshot.players[0].name)
                        }
                    }
                }
            } finally { session.cancelAndJoin() }
        } }
    }

    @Test fun dataByeAndRuntimeByeCannotNegotiateVersion() = runBlocking {
        listener().use { hb ->
            val session = launch { client(hb.localPort).run {} }
            try {
                withContext(Dispatchers.IO) {
                    repeat(3) { index ->
                        hb.accept().use { peer ->
                            assertEquals("4", peer.reader().hello(HELLO)["v"])
                            val out = peer.getOutputStream()
                            if (index == 1) out.send(WELCOME, "v=4 snap_layout=2 sid=s tok=t ttl=60 hb=400")
                            if (index < 2) out.send(if (index == 0) DBYE else BYE, "code=1")
                        }
                    }
                }
            } finally { session.cancelAndJoin() }
        }
    }

    @Test fun wrongDataAckUsesCompressedHeartbeatFallbackWithoutChangingTheVersion() = runBlocking {
        listener().use { hb -> listener().use { data ->
            val report = MutableStateFlow(LinkStatus())
            val job = launch { client(hb.localPort).run { report.value = it } }
            try {
                withContext(Dispatchers.IO) {
                    hb.accept().use { peer ->
                        val reader = peer.reader()
                        assertEquals("4", reader.hello(HELLO)["v"])
                        val out = peer.getOutputStream()
                        out.send(WELCOME, "v=4 snap_layout=2 sid=s tok=t ttl=60 hb=400 lz4=1 srv=4,test.invalid,${data.localPort},1,0")
                        data.accept().use { socket ->
                            assertEquals("4", socket.reader().hello(DHELLO)["v"])
                            socket.getOutputStream().send(DACK, "ok=1 v=3 lz4=1")
                        }
                        while (true) {
                            val packet = reader.receive(PING, FB_ON)
                            if (packet.type == FB_ON) break
                            out.packet(Packet(PONG, packet.payload))
                        }
                        out.packet(meta("fallback"))
                        out.packet(Packet(SNAP, lz4Literal(snap(9, flags = 2).payload), FRAME_FLAG_LZ4))
                        val received = withTimeout(3000) { report.first { it.fallback } }
                        assertEquals(4, received.protocol)
                        assertEquals("fallback", received.snapshot!!.players.single().name)
                        assertTrue(received.heartbeatLz4)
                        assertFalse(received.dataLz4)
                        assertFalse(received.full)
                    }
                }
            } finally { job.cancelAndJoin() }
        } }
    }

    @Test fun revokedHeartbeatCompressionDropsTheOldDataAndUsesTheNewToken() = runBlocking {
        listener().use { hb -> listener().use { data ->
            val report = MutableStateFlow(LinkStatus())
            val job = launch { client(hb.localPort).run { report.value = it } }
            try {
                withContext(Dispatchers.IO) {
                    fun Socket.welcome(revision: Int) {
                        reader().hello(HELLO)
                        getOutputStream().send(WELCOME, "v=4 snap_layout=2 sid=s tok=t$revision ttl=60 hb=400 " +
                            "lz4=${1 - revision} srv=4,test.invalid,${data.localPort},1,0")
                    }
                    hb.accept().use { first ->
                        first.welcome(0)
                        data.accept().use { old ->
                            val a = old.reader()
                            assertEquals("1", a.hello(DHELLO)["lz4"])
                            old.getOutputStream().send(DACK, "ok=1 v=4 snap_layout=2 lz4=1")
                            a.receive(DSTART)
                            old.getOutputStream().packet(meta("old"))
                            old.getOutputStream().packet(snap(1, 1))
                            val before = withTimeout(2000) { report.first { it.full && it.dataLz4 } }
                            first.close()
                            hb.accept().use { second ->
                                second.welcome(1)
                                assertEquals(DBYE, assertThrows(Refused::class.java) { a.receive(DSTART) }.messageType)
                                data.accept().use { fresh ->
                                    val b = fresh.reader()
                                    val hello = b.hello(DHELLO)
                                    assertNull(hello["lz4"])
                                    assertEquals("t1", hello["tok"])
                                    fresh.getOutputStream().send(DACK, "ok=1 v=4 snap_layout=2")
                                    b.receive(DSTART)
                                    fresh.getOutputStream().packet(snap(1, 1))
                                    val now = withTimeout(2000) { report.first { it.full && it.count == 2L } }
                                    assertEquals(before.stream + 1, now.stream)
                                    assertFalse(now.heartbeatLz4 || now.dataLz4)
                                    assertNull(now.snapshot!!.players.single().name)
                                }
                            }
                        }
                    }
                }
            } finally { job.cancelAndJoin() }
        } }
    }

    @Test fun nicknameChangeAndClearHideOldFrameUntilNewKeyframeWithFreshMetadata() = runBlocking {
        listener().use { hb -> listener().use { data ->
            val report = MutableStateFlow(LinkStatus())
            val nick = AtomicReference("Before")
            val job = launch { client(hb.localPort) { nick.get() }.run { report.value = it } }
            try {
                withContext(Dispatchers.IO) {
                    hb.accept().use { heart ->
                        val control = heart.reader()
                        assertEquals("Before", control.hello(HELLO)["nick"])
                        val hbOut = heart.getOutputStream()
                        hbOut.send(WELCOME, "v=4 snap_layout=2 sid=s tok=t ttl=60000 hb=300 srv=4,test.invalid,${data.localPort},1,0")
                        data.accept().use { socket ->
                            val input = socket.reader()
                            input.hello(DHELLO)
                            val out = socket.getOutputStream()
                            out.send(DACK, "ok=1 code=0 v=4 snap_layout=2")
                            input.receive(DSTART)
                            out.packet(meta("Before"))
                            out.packet(snap(1, flags = 1))
                            var current = withTimeout(2000) { report.first { it.full } }
                            for (name in listOf("新 玩家+", "")) {
                                nick.set(name)
                                while (true) {
                                    val packet = control.receive(PING, STATS)
                                    if (packet.type == STATS) {
                                        assertEquals("nick=${encodeNick(name)}", packet.payload.decodeToString())
                                        break
                                    }
                                    hbOut.packet(Packet(PONG, packet.payload))
                                }
                                withTimeout(2000) { report.first { it.label == "等待新数据" && it.snapshot == null } }
                                delay(10)
                                out.packet(meta("stale"))
                                out.packet(snap(2))
                                if (name.isNotEmpty()) out.packet(meta(name))
                                out.packet(snap(1, flags = 1))
                                val next = withTimeout(2000) { report.first { it.full && it.count > current.count } }
                                assertEquals(current.count + 1, next.count)
                                assertEquals(current.stream + 1, next.stream)
                                assertEquals(name.ifEmpty { null }, next.snapshot!!.players.single().name)
                                current = next
                            }
                        }
                    }
                }
            } finally { job.cancelAndJoin() }
        } }
    }

    @Test fun sameSessionRecoveryRequiresNewBytesAndRetainsAuthorizedDataNames() = runBlocking {
        listener().use { hb -> listener().use { data ->
            val report = MutableStateFlow(LinkStatus())
            val instance = client(hb.localPort) { "玩家 +1" }
            val job = launch { instance.run { report.value = it } }
            try {
                withContext(Dispatchers.IO) {
                    val welcome = "v=4 snap_layout=2 sid=s tok=t ttl=60000 hb=400 srv=4,test.invalid,${data.localPort},1,0"
                    hb.accept().use { first ->
                        val hello = first.reader().hello(HELLO)
                        assertEquals(encodeNick("玩家 +1"), hello["nick"])
                        first.getOutputStream().send(WELCOME, welcome)
                        data.accept().use { socket ->
                            val reader = socket.reader()
                            reader.hello(DHELLO)
                            val out = socket.getOutputStream()
                            out.send(DACK, "ok=1 v=4 snap_layout=2")
                            reader.receive(DSTART)
                            out.packet(meta("玩家 +1"))
                            out.packet(snap(30, flags = 1))
                            val old = withTimeout(2500) { report.first { it.full } }
                            first.close()
                            hb.accept().use { second ->
                                val heart = second.reader()
                                assertEquals("4", heart.hello(HELLO)["v"])
                                second.getOutputStream().send(WELCOME, welcome.replace("tok=t", "tok=new"))
                                heart.receive(PING)
                                val pending = withTimeout(1500) {
                                    report.first { it.heartbeat && it.server == 4 && !it.full }
                                }
                                assertNull(pending.snapshot)
                                assertNull(instance.latest)
                                delay(10)
                                out.packet(snap(31))
                                val fresh = withTimeout(1500) { report.first { it.full && it.count == 2L } }
                                assertEquals(old.stream, fresh.stream)
                                assertEquals("玩家 +1", fresh.snapshot!!.players.single().name)
                                assertEquals(31L, fresh.snapshot.seq)
                            }
                        }
                    }
                }
            } finally { job.cancelAndJoin() }
        } }
    }
}
