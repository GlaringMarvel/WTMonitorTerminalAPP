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
        assertTrue(feed.accept(first.copy(modeVersion = first.modeVersion + 1uL), 1100))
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
                    val hello = peer.reader().receive(HELLO).fields()
                    assertEquals("3", hello["v"])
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
                    input.receive(HELLO)
                    peer.getOutputStream().send(WELCOME,
                        "v=2 sid=fake tok=test ttl=60 hb=400 srv=4,test.invalid,${data.localPort},1,0")
                    // Drain PINGs without answering; subsequent HELLOs never receive WELCOME.
                    try { while (isActive) input.receive(PING) }
                    catch (e: Refused) { assertEquals(0, e.code) }
                }
            }
            val stream = launch(Dispatchers.IO) {
                data.accept().use { peer ->
                    val input = peer.reader()
                    input.receive(DHELLO)
                    val out = peer.getOutputStream()
                    out.send(DACK, "ok=1")
                    input.receive(DSTART)
                    var seq = 1
                    while (isActive) {
                        try { out.packet(snap(seq++)) } catch (_: IOException) { break }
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
                    input.receive(HELLO)
                    val out = peer.getOutputStream()
                    out.send(WELCOME, "v=2 sid=s tok=initial ttl=60 hb=300 srv=4,test.invalid,${data.localPort},1,0")
                    try {
                        while (isActive) {
                            val packet = input.receive(PING, FB_ON, FB_OFF)
                            when (packet.type) {
                                PING -> out.send(PONG, packet.payload.decodeToString())
                                FB_ON -> {
                                    out.send(CTRL, "cmd=token tok=renewed ttl=60")
                                    out.packet(meta("fallback"))
                                    out.packet(snap(1, 2))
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
                        val hello = input.receive(DHELLO).fields()
                        assertEquals(if (index == 0) "initial" else "renewed", hello["tok"])
                        val out = peer.getOutputStream()
                        out.send(DACK, "ok=1")
                        input.receive(DSTART)
                        if (index == 0) {
                            firstAck.complete(Unit)
                            reject.await()
                            out.send(DBYE, "code=4")
                        } else {
                            out.packet(meta("normal"))
                            out.packet(snap(2, extra = true))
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
                        assertEquals("Pilot%20One", input.receive(HELLO).fields()["nick"])
                        nick.set("  ")
                        out.send(WELCOME, "v=3 sid=s tok=t ttl=60 hb=200")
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
                                    out.packet(snap(1, flags = 3, version = 3))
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

    @Test fun v3Lz4SessionDecodesCompressedAndPlainFramesAndReportsNick() = runBlocking {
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
                    helloFields.complete(input.receive(HELLO).fields())
                    val out = peer.getOutputStream()
                    out.send(WELCOME,
                        "v=3 sid=s3 tok=t3 ttl=60 hb=300 mode=1 mver=5 srv=4,test.invalid,${data.localPort},1,0 lz4=1")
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
                    dhelloFields.complete(input.receive(DHELLO).fields())
                    val out = peer.getOutputStream()
                    out.send(DACK, "ok=1 code=0 t1=1 mode=1 mver=5 v=3 lz4=1")
                    input.receive(DSTART)
                    out.packet(meta("Pilot One"))
                    val compressed = snap(1, version = 3, observers = 4, confidence = 3)
                    out.packet(Packet(SNAP, lz4Literal(compressed.payload), FRAME_FLAG_LZ4))
                    delay(150)
                    var seq = 2
                    while (isActive) {
                        try { out.packet(snap(seq++, version = 3, observers = 2, confidence = 0)) }
                        catch (_: IOException) { break }
                        delay(150)
                    }
                }
            }
            try {
                withTimeout(8000) {
                    while (seen.none { it.version == 3 && it.seq == 1L }) delay(20)
                    while (seen.none { it.version == 3 && it.seq == 2L }) delay(20)
                }
                val first = seen.first { it.version == 3 && it.seq == 1L }
                assertEquals(4, first.players.single().observerCount)
                assertEquals(3, first.players.single().confidenceFlags)
                assertEquals("Pilot One", first.players.single().name)
                val second = seen.first { it.version == 3 && it.seq == 2L }
                assertEquals(0, second.players.single().confidenceFlags)

                withTimeout(4000) { report.first { it.protocol == 3 && it.lz4 && it.full } }
                val hello = withTimeout(2000) { helloFields.await() }
                assertEquals("3", hello["v"])
                assertEquals("1", hello["lz4"])
                assertEquals("Test%20Pilot+1", hello["nick"])
                val dhello = withTimeout(2000) { dhelloFields.await() }
                assertEquals("3", dhello["v"])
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

    @Test fun v3RejectedFallsBackToV2AndDecodesLegacyFrame() = runBlocking {
        listener().use { hb -> listener().use { data ->
            val report = MutableStateFlow(LinkStatus())
            val hellos = java.util.concurrent.CopyOnWriteArrayList<Map<String, String>>()
            val dhello = CompletableDeferred<Map<String, String>>()
            val nick = AtomicReference("")
            val stats = Channel<String>(Channel.UNLIMITED)
            val session = launch { client(hb.localPort) { nick.get() }.run { report.value = it } }
            val heart = launch(Dispatchers.IO) {
                hb.accept().use { peer ->
                    hellos.add(peer.reader().receive(HELLO).fields())
                    peer.getOutputStream().send(BYE, "code=1")
                }
                hb.accept().use { peer ->
                    val input = peer.reader()
                    hellos.add(input.receive(HELLO).fields())
                    val out = peer.getOutputStream()
                    out.send(WELCOME,
                        "v=2 sid=s2 tok=t2 ttl=60 hb=300 mode=1 mver=5 srv=4,test.invalid,${data.localPort},1,0")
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
                    dhello.complete(input.receive(DHELLO).fields())
                    val out = peer.getOutputStream()
                    out.send(DACK, "ok=1 code=0 t1=1 mode=1 mver=5")
                    input.receive(DSTART)
                    out.packet(meta("Legacy One"))
                    var seq = 1
                    while (isActive) {
                        try { out.packet(snap(seq++)) } catch (_: IOException) { break }
                        delay(150)
                    }
                }
            }
            try {
                val ready = withTimeout(9000) {
                    report.first { it.full && it.protocol == 2 && it.snapshot?.version == 2 }
                }
                val legacy = ready.snapshot!!
                assertEquals("Legacy One", legacy.players.single().name)
                assertNull(legacy.players.single().observerCount)
                assertFalse(ready.lz4)

                withTimeout(2000) { while (hellos.size < 2) delay(20) }
                assertEquals(listOf("3", "2"), hellos.map { it["v"] })
                assertTrue(hellos.none { it.containsKey("nick") })
                assertEquals("1", hellos[0]["lz4"])
                assertNull(hellos[1]["lz4"])
                val dhelloFields = withTimeout(2000) { dhello.await() }
                assertEquals("2", dhelloFields["v"])
                assertNull(dhelloFields["lz4"])
                checkNickUpdates(nick, stats)
            } finally {
                session.cancelAndJoin()
                heart.cancelAndJoin()
                stream.cancelAndJoin()
            }
        } }
    }
}
