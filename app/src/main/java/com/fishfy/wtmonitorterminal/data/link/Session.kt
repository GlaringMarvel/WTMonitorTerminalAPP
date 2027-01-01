package com.fishfy.wtmonitorterminal.data.link

import com.fishfy.wtmonitorterminal.settings.LinkConfig
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.io.*
import java.net.*
import java.util.concurrent.atomic.AtomicLong

private fun message(e: Exception): String = when (e) {
    is HelloRejected, is InvalidNick -> e.message.orEmpty()
    is Refused -> e.message.orEmpty()
    is SecurityException -> "无网络访问权限"
    is SocketTimeoutException -> "连接或收帧超时"
    is UnknownHostException -> "主机名无法解析"
    is ConnectException -> "服务器拒绝连接或不可达"
    is IOException -> "网络连接已断开"
    else -> "网络数据格式错误"
}

private class InvalidNick : IOException("本人昵称超过 64 个 UTF-8 字节，请修改")

/** The single event loop owns all protocol state. Readers only enqueue fully decoded messages. */
internal class Session(
    private val config: LinkConfig,
    private val cid: String,
    private val nick: () -> String = { "" },
    private val endpoint: (String, Int) -> InetSocketAddress = ::InetSocketAddress
) {
    private val events = Channel<Pair<Connections, Event>>(capacity = 32)
    private val bytes = AtomicLong()
    private val feed = Feed()
    private val timers = Deadlines()
    private var heartbeat: Connections? = null
    private var data: Connections? = null
    private var writer: Peer? = null
    private var sid = ""
    private var token = ""
    private var servers = emptyList<Server>()
    private var server: Int? = null
    private var previous: Int? = null
    private var retries = 0
    private var retryAt = 0L
    private var pingAt = 0L
    private var interval = 1000
    private var ping: Long? = null
    private var probeAt = 0L
    private var starting = false
    private var fallbackDecoder: Decoder? = null
    private var fallback = false
    private var fallbackStarted = 0L
    private var issue = ""
    private var lastStat = monotonic()
    private var lastCount = 0L
    private var lastBytes = 0L
    private var rate = 0
    private var bps = 0L
    private var lastReport = 0L
    private var lz4 = false
    private var dataLz4 = false
    private var acceptAfter: Long? = null
    private var needBaseline = false
    private var announcedNick = ""
    private var offeredNick = ""
    @Volatile private var liveAt = 0L
    @Volatile var latest: Snapshot? = null
        get() = field?.takeIf { monotonic() - liveAt in 0L until STALE_MS }
        private set

    // The publisher checks again after suspension to the main thread.
    fun matchesViewer(name: String) = announcedNick == name.trim()

    private fun currentNick() = nick().trim().also {
        if (it.toByteArray().size > 64) throw InvalidNick()
    }

    suspend fun run(publish: suspend (LinkStatus) -> Unit) = withContext(Dispatchers.IO) {
        try {
            require(cid.toByteArray().size in 1..64 && cid.none { it.isWhitespace() })
            while (isActive) {
                try {
                    tick(this, monotonic())
                    val now = monotonic()
                    if (now - lastReport >= 200) {
                        publish(report(now))
                        lastReport = now
                    }
                    val (source, event) = withTimeoutOrNull(80) { events.receive() } ?: continue
                    if (source !== heartbeat && source !== data) continue
                    val before = feed.count
                    when (event) {
                        is Failure -> {
                            if (source === heartbeat) loseHeartbeat(event.error)
                            else loseData(event.error)
                        }
                        is Welcome -> welcome(event)
                        is Control -> control(event.packet, event.receivedAt)
                        is Starting -> starting = true
                        is Data -> {
                            if (monotonic() - event.receivedAt !in 0L until STALE_MS) {
                                if (event.frame.keyframe) {
                                    // The missed reset must not let the next delta inherit an old room.
                                    closeData()
                                    probeAt = 0
                                }
                                continue
                            }
                            if (acceptAfter?.let { event.receivedAt <= it } == true) {
                                if (event.frame.keyframe) needBaseline = true
                                continue
                            }
                            if (needBaseline && !event.frame.keyframe) continue
                            if (!feed.accept(event.frame, event.receivedAt, source)) continue
                            acceptAfter = null
                            needBaseline = false
                            dataLz4 = event.compressed
                            previous = event.server
                            server = event.server
                            starting = false
                            fallback = false
                            if (writer != null) issue = ""
                            closeFallback()
                        }
                    }
                    // Deliver every accepted frame in order before the next event is read.
                    if (feed.count != before) {
                        val received = monotonic()
                        publish(report(received))
                        lastReport = received
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e is InvalidNick) {
                        closeData()
                        loseHeartbeat(e)
                        publish(LinkStatus(label = message(e), active = true, problem = message(e)))
                        while (isActive && nick().trim().toByteArray().size > 64) delay(200)
                        continue
                    }
                    if (e is HelloRejected || e is Refused && e.permanent) {
                        publish(LinkStatus(label = message(e), problem = message(e)))
                        break
                    }
                    loseHeartbeat(e)
                }
            }
        } finally {
            closeData()
            heartbeat?.close()
            latest = null
            events.cancel()
        }
    }

    private fun start(scope: CoroutineScope, fn: suspend Connections.(suspend (Event) -> Unit) -> Unit): Connections {
        val group = Connections(bytes, endpoint)
        scope.launch {
            try {
                group.fn { events.send(group to it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                events.send(group to Failure(e))
            } finally {
                group.close()
            }
        }
        return group
    }

    private fun tick(scope: CoroutineScope, now: Long) {
        if (needBaseline && acceptAfter?.let { now - it >= STALE_MS } == true) {
            closeData()
            probeAt = 0
        }
        if (writer == null && server != null && !matchesViewer(nick())) {
            // A viewer change during heartbeat grace cannot be applied to the old data connection.
            closeData()
        }
        latest = visibleFrame()?.takeUnless { feed.stale(now) }
        if (timers.graceExpired(now)) {
            closeData()
            timers.graceEnd = null
        }
        if (heartbeat == null && now >= retryAt) {
            offeredNick = currentNick()
            val helloNick = offeredNick
            heartbeat = start(scope) { emit -> heartbeat(config, cid, true, helloNick, emit) }
        }
        val peer = writer ?: return
        if (timers.heartbeatExpired(now)) throw SocketTimeoutException()
        if (now >= pingAt) {
            peer.send(PING, "t0=${System.nanoTime()}")
            pingAt = now + interval
        }
        // 连接中清空昵称要显式发送 nick=，省略该字段会让 Hub 保留旧昵称。
        val current = currentNick()
        if (current != announcedNick) {
            peer.send(STATS, "nick=" + encodeNick(current))
            announcedNick = current
            resetNickname()
        }
        if (server != null) return
        if (data == null && servers.isNotEmpty() && now >= probeAt) {
            val list = servers
            val session = sid
            val currentToken = token
            val preferred = previous ?: config.preferredServer
            val requestLz4 = lz4
            data = start(scope) { emit ->
                stream(list, preferred, session, currentToken, requestLz4, emit)
            }
        }
        if (data == null && fallbackDecoder == null && timers.closeEnd == null) {
            fallbackDecoder = Decoder(fallback = true, lz4 = lz4)
            fallbackStarted = monotonic()
            peer.send(FB_ON)
        }
    }

    private fun resetNickname() {
        latest = null
        lastReport = 0
        if (server != null) {
            acceptAfter = monotonic()
            needBaseline = true
        } else {
            closeData()
            probeAt = 0
        }
        if (fallbackDecoder != null) {
            fallback = false
            closeFallback()
        }
    }

    private fun welcome(event: Welcome) {
        val f = event.fields
        val newSid = f.getValue("sid")
        val newToken = f.getValue("tok")
        val hb = f.getValue("hb").toInt()
        require(f.getValue("ttl").toLong() >= 0)
        require(newSid.isNotBlank() && newToken.isNotBlank() && hb in 200..2000)
        servers = parseServers(f["srv"].orEmpty())
        val nextLz4 = f["lz4"] == "1"
        if (sid != newSid || announcedNick != offeredNick || nextLz4 != lz4 || timers.graceExpired(monotonic())) {
            closeData()
            previous = null
        } else if (server != null) {
            // Retain the live decoder, but never republish a pre-recovery event.
            acceptAfter = monotonic()
            latest = null
        }
        sid = newSid
        token = newToken
        lz4 = nextLz4
        // 以 Hello 实际携带的昵称为准，握手期间的修改由下一次 tick 补发。
        announcedNick = offeredNick
        writer = event.peer
        interval = hb
        retries = 0
        probeAt = 0
        pingAt = 0
        timers.connected(monotonic())
        issue = if (servers.isEmpty()) "后端没有可用数据口" else ""
        lastReport = 0
    }

    private fun control(packet: Packet, receivedAt: Long) {
        when (packet.type) {
            PONG -> {
                val delta = System.nanoTime() - packet.fields().getValue("t0").toLong()
                if (delta in 0..5_000_000_000L) {
                    timers.lastPong = monotonic()
                    ping = delta / 1_000_000
                }
            }
            CTRL -> {
                val f = packet.fields()
                when (f["cmd"]) {
                    "token" -> {
                        require(f.getValue("ttl").toLong() >= 0)
                        val next = f.getValue("tok").also { require(it.isNotBlank()) }
                        if (token != next && server == null && data != null) closeData()
                        token = next
                    }
                    "fb_off_ack" -> if (timers.closeEnd != null) {
                        timers.closeEnd = null
                        fallbackDecoder = null
                    }
                }
            }
            META, SNAP -> if (server == null && timers.closeEnd == null && receivedAt >= fallbackStarted) {
                val decoder = fallbackDecoder ?: return
                val frame = decoder.feed(packet) ?: return
                if (monotonic() - receivedAt in 0L until STALE_MS &&
                    feed.accept(frame, receivedAt, decoder)) fallback = true
            }
        }
    }

    private fun closeFallback() {
        if (fallbackDecoder != null && timers.closeEnd == null) {
            writer?.send(FB_OFF)
            timers.closeEnd = monotonic() + HEARTBEAT_MS
        }
    }

    private fun closeData() {
        data?.close()
        data = null
        server = null
        dataLz4 = false
        acceptAfter = null
        needBaseline = false
        if (!fallback) latest = null
        lastReport = 0
        starting = false
    }

    private fun loseData(error: Exception) {
        val wasStreaming = server != null
        closeData()
        if (error is Refused && error.code in 2..3) throw error
        issue = "数据口 · " + message(error)
        probeAt = monotonic() + if (wasStreaming) 0 else 5000
        lastReport = 0
    }

    private fun loseHeartbeat(error: Exception) {
        if (error is HelloRejected || error is Refused && error.permanent) throw error
        issue = "心跳 · " + message(error)
        heartbeat?.close()
        heartbeat = null
        writer = null
        ping = null
        fallback = false
        fallbackDecoder = null
        val now = monotonic()
        timers.lost(now, server != null)
        if (server == null) closeData()
        val wait = longArrayOf(0, 1000, 2000, 4000)[retries.coerceAtMost(3)]
        retryAt = now + if (error is Refused && error.code == 3) maxOf(1000L, wait) else wait
        retries++
        lastReport = 0
    }

    private fun visibleFrame() = feed.snapshot?.takeIf {
        if (it.fallback) fallback else server != null && acceptAfter == null
    }

    private fun report(now: Long): LinkStatus {
        val span = now - lastStat
        if (span >= 1000) {
            val received = bytes.get()
            rate = ((feed.count - lastCount) * 1000 / span).toInt()
            bps = (received - lastBytes) * 1000 / span
            lastStat = now
            lastCount = feed.count
            lastBytes = received
        }
        val frame = visibleFrame()
        val stale = frame != null && feed.stale(now)
        latest = frame?.takeUnless { stale }
        liveAt = feed.changedAt ?: 0L
        val label = when {
            stale -> "数据已过期"
            acceptAfter != null -> "等待新数据"
            server != null && writer == null -> "心跳恢复中 · 正式流继续接收"
            server != null && (feed.age(now) ?: 0) >= 1000 -> "正式数据延迟"
            server != null -> "正式数据接收中"
            fallback -> "降级 · 仅玩家"
            writer == null -> if (retries > 0) "正在重连心跳" else "正在连接"
            timers.closeEnd != null -> "等待降级关闭确认"
            starting -> "等待正式首帧"
            fallbackDecoder != null -> "等待降级数据"
            else -> "正在选择数据服务器"
        }
        return LinkStatus(label, true, writer != null, ping, server, fallback, stale, feed.age(now),
            feed.count, rate, bps, frame, issue, timers.closeEnd != null, feed.stream,
            if (writer != null || server != null) VERSION_V4 else 0,
            if (server != null) dataLz4 else lz4 && writer != null,
            receivedAt = feed.changedAt.takeIf { frame != null },
            heartbeatLz4 = lz4 && writer != null, dataLz4 = dataLz4)
    }
}
