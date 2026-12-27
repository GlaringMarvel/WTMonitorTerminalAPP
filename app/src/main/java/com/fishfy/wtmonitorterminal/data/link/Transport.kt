package com.fishfy.wtmonitorterminal.data.link

import com.fishfy.wtmonitorterminal.settings.LinkConfig
import kotlinx.coroutines.*
import java.io.*
import java.net.*
import java.util.concurrent.atomic.AtomicLong

internal fun monotonic() = System.nanoTime() / 1_000_000

internal class Peer(val socket: Socket, private val bye: Int, private val total: AtomicLong) {
    private val reader = DataInputStream(socket.getInputStream().buffered())
    private val writer = socket.getOutputStream()
    fun send(kind: Int, body: String = "") = writer.send(kind, body)

    fun receive(deadline: Long, vararg allowed: Int): Packet {
        val remaining = deadline - monotonic()
        if (remaining <= 0) throw SocketTimeoutException()
        socket.soTimeout = remaining.toInt()
        return reader.receive(*allowed) {
            total.addAndGet(it.toLong())
            if (monotonic() >= deadline) throw SocketTimeoutException()
        }
    }

    fun close() {
        runCatching { send(bye) }
        runCatching { socket.close() }
    }
}

/** One group per connection attempt. Closing a group also interrupts blocking socket reads. */
internal class Connections(
    private val bytes: AtomicLong,
    private val endpoint: (String, Int) -> InetSocketAddress
) {
    private val sockets = mutableMapOf<Socket, Peer?>()
    private var done = false

    fun open(host: String, port: Int, deadline: Long, bye: Int): Peer {
        val socket = Socket()
        synchronized(this) {
            if (done) throw CancellationException()
            sockets[socket] = null
        }
        try {
            val address = endpoint(host, port)
            val remaining = deadline - monotonic()
            if (remaining <= 0) throw SocketTimeoutException()
            socket.tcpNoDelay = true
            socket.connect(address, remaining.toInt())
            val peer = Peer(socket, bye, bytes)
            synchronized(this) {
                if (done) throw CancellationException()
                sockets[socket] = peer
            }
            return peer
        } catch (e: Exception) {
            synchronized(this) { sockets.remove(socket) }
            runCatching { socket.close() }
            throw e
        }
    }

    fun drop(peer: Peer) {
        if (synchronized(this) { sockets.remove(peer.socket) } != null) peer.close()
    }

    fun close() {
        val pending = synchronized(this) {
            done = true
            sockets.toMap().also { sockets.clear() }
        }
        for ((socket, peer) in pending) {
            if (peer != null) peer.close() else runCatching { socket.close() }
        }
    }
}

internal sealed interface Event
internal class Welcome(val peer: Peer, val fields: Map<String, String>) : Event
internal class Control(val packet: Packet, val receivedAt: Long = monotonic()) : Event
internal class Data(val frame: Snapshot, val server: Int, val receivedAt: Long) : Event
internal class Failure(val error: Exception) : Event
internal data object Starting : Event

internal suspend fun Connections.heartbeat(
    config: LinkConfig, cid: String, version: Int, lz4: Boolean, nick: String, emit: suspend (Event) -> Unit
) {
    val deadline = monotonic() + 3000
    val peer = open(config.host, config.port, deadline, BYE)
    val hello = buildString {
        append("v=").append(version)
        append(" key=").append(config.key)
        append(" cid=").append(cid)
        // lz4 只在 v3 协商；nick 用 RFC 3986 百分号编码（空格=%20，字面 + 原样）。
        if (version == VERSION_V3 && lz4) append(" lz4=1")
        if (nick.isNotBlank()) append(" nick=").append(encodeNick(nick))
    }
    peer.send(HELLO, hello)
    emit(Welcome(peer, peer.receive(deadline, WELCOME).fields()))
    while (true) emit(Control(peer.receive(monotonic() + HEARTBEAT_MS, PONG, CTRL, META, SNAP)))
}

private class Probe(val peer: Peer, val server: Server, val latency: Long, val acknowledged: Long)

private fun Connections.probe(server: Server, sid: String, token: String, version: Int, lz4: Boolean): Probe {
    val deadline = monotonic() + 2000
    val peer = open(server.host, server.port, deadline, DBYE)
    try {
        val start = System.nanoTime()
        val hello = buildString {
            append("v=").append(version)
            append(" sid=").append(sid)
            append(" tok=").append(token)
            append(" srv=").append(server.id)
            if (version == VERSION_V3 && lz4) append(" lz4=1")
        }
        peer.send(DHELLO, hello)
        val ack = peer.receive(deadline, DACK).fields()
        if (ack["ok"] != "1") throw Refused(ack["code"]?.toIntOrNull() ?: 5)
        // v3 的 DataAck 追加 v=3（可选 lz4=1）；v2 没有该字段。
        if (version == VERSION_V3 && ack["v"] != "3") throw Refused(5)
        return Probe(peer, server, System.nanoTime() - start, monotonic())
    } catch (e: Exception) {
        drop(peer)
        throw e
    }
}

private fun Peer.next(decoder: Decoder, server: Int, last: Snapshot?): Data {
    val deadline = monotonic() + STALE_MS
    while (true) {
        val packet = receive(deadline, META, SNAP)
        val receivedAt = monotonic()
        val frame = decoder.feed(packet) ?: continue
        if (last == null || frame.seq != last.seq || frame.mode != last.mode ||
            frame.modeVersion != last.modeVersion || frame.fallback != last.fallback) return Data(frame, server, receivedAt)
    }
}

internal suspend fun Connections.stream(
    servers: List<Server>, preferred: Int?, sid: String, token: String,
    version: Int, lz4: Boolean, emit: suspend (Event) -> Unit
) = coroutineScope {
    val attempts = servers.map { server -> async(Dispatchers.IO) {
        runCatching { probe(server, sid, token, version, lz4) }
    } }.awaitAll()
    val errors = attempts.mapNotNull { it.exceptionOrNull() }
    errors.filterIsInstance<Refused>().firstOrNull { it.code in 1..3 }?.let { throw it }
    val choices = attempts.mapNotNull { it.getOrNull() }.sortedWith(
        compareBy<Probe>({ it.server.load >= it.server.quota }, { it.server.id != preferred }, { it.latency })
    )
    var failure: Throwable = errors.lastOrNull() ?: ConnectException()
    for (choice in choices) {
        ensureActive()
        var peer = choice.peer
        val decoder = Decoder(version = version)
        val first = try {
            emit(Starting)
            if (monotonic() - choice.acknowledged >= 8000) {
                drop(peer)
                peer = probe(choice.server, sid, token, version, lz4).peer
            }
            peer.send(DSTART)
            peer.next(decoder, choice.server.id, null)
        } catch (e: Exception) {
            if (e is CancellationException || (e is Refused && e.code in 1..3)) throw e
            failure = e
            drop(peer)
            continue
        }
        choices.filter { it !== choice }.forEach { drop(it.peer) }
        var frame = first
        while (isActive) {
            emit(frame)
            frame = peer.next(decoder, choice.server.id, frame.frame)
        }
        return@coroutineScope
    }
    throw failure
}
