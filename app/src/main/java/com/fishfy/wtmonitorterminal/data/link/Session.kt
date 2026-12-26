package com.fishfy.wtmonitorterminal.data.link

import com.fishfy.wtmonitorterminal.settings.LinkConfig
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.io.*
import java.net.*
import java.util.concurrent.atomic.AtomicLong

private fun message(e: Exception): String = when (e) {
    is Refused -> e.message.orEmpty()
    is SecurityException -> "无网络访问权限"
    is SocketTimeoutException -> "连接或收帧超时"
    is UnknownHostException -> "主机名无法解析"
    is ConnectException -> "服务器拒绝连接或不可达"
    is IOException -> "网络连接已断开"
    else -> "网络数据格式错误"
}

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
    private var issue = ""
    private var lastStat = monotonic()
    private var lastCount = 0L
    private var lastBytes = 0L
    private var rate = 0
    private var bps = 0L
    private var lastReport = 0L
    // 协议协商状态：优先 v3+LZ4；旧 Hub 回 BadVersion 时降级 v2 重连。
    private var version = VERSION_V3
    private var lz4Offer = true
    private var lz4 = false
    private var announcedNick = ""
    private var offeredNick = ""
    @Volatile var latest: Snapshot? = null
        private set

    private fun currentNick() = nick().trim()

    suspend fun run(publish: suspend (LinkStatus) -> Unit) = withContext(Dispatchers.IO) {
        try {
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
                        is Control -> control(event.packet)
                        is Starting -> starting = true
                        is Data -> {
                            previous = event.server
                            server = event.server
                            starting = false
                            fallback = false
                            if (writer != null) issue = ""
                            feed.accept(event.frame, monotonic())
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
                    if (e is Refused && e.permanent) {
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
        latest = feed.snapshot?.takeUnless { feed.stale(now) || (server == null && !fallback) }
        if (timers.graceExpired(now)) {
            closeData()
            timers.graceEnd = null
        }
        if (heartbeat == null && now >= retryAt) {
            val offered = version
            val offeredLz4 = offered == VERSION_V3 && lz4Offer
            offeredNick = currentNick()
            val helloNick = offeredNick
            heartbeat = start(scope) { emit -> heartbeat(config, cid, offered, offeredLz4, helloNick, emit) }
        }
        val peer = writer ?: return
        if (timers.heartbeatExpired(now)) throw SocketTimeoutException()
        if (now >= pingAt) {
            peer.send(PING, "t0=${System.nanoTime()}")
            pingAt = now + interval
        }
        // 昵称变化时用 Stats 上报；Hub 会切换玩家房间、重置 revCache 并下发关键帧。
        val current = currentNick()
        if (current.isNotEmpty()) {
            val encoded = encodeNick(current)
            if (encoded != announcedNick) {
                peer.send(STATS, "nick=$encoded")
                announcedNick = encoded
            }
        }
        if (server != null) return
        if (data == null && servers.isNotEmpty() && now >= probeAt) {
            val list = servers
            val session = sid
            val currentToken = token
            val preferred = previous ?: config.preferredServer
            val protocolVersion = version
            val dataLz4 = version == VERSION_V3 && lz4
            data = start(scope) { emit ->
                stream(list, preferred, session, currentToken, protocolVersion, dataLz4, emit)
            }
        }
        if (data == null && fallbackDecoder == null && timers.closeEnd == null) {
            fallbackDecoder = Decoder(true, version)
            peer.send(FB_ON)
        }
    }

    private fun welcome(event: Welcome) {
        val f = event.fields
        val accepted = f.getValue("v").toInt()
        if (accepted != VERSION_V2 && accepted != VERSION_V3 || accepted > version) throw Refused(1)
        val newSid = f.getValue("sid")
        val newToken = f.getValue("tok")
        val hb = f.getValue("hb").toInt()
        f.getValue("ttl").toLong()
        require(newSid.isNotBlank() && newToken.isNotBlank() && hb in 200..2000)
        servers = parseServers(f["srv"].orEmpty())
        val nextLz4 = accepted == VERSION_V3 && lz4Offer && f["lz4"] == "1"
        val negotiatedChanged = accepted != version || nextLz4 != lz4
        if (sid != newSid || negotiatedChanged || timers.graceExpired(monotonic())) {
            closeData()
            previous = null
        }
        sid = newSid
        token = newToken
        // 以 Welcome 回显为准：v3 可能不带 lz4=1（服务器未开启压缩）。
        version = accepted
        lz4 = nextLz4
        announcedNick = if (offeredNick.isEmpty()) "" else encodeNick(offeredNick)
        writer = event.peer
        interval = hb
        retries = 0
        probeAt = 0
        pingAt = 0
        timers.connected(monotonic())
        issue = if (servers.isEmpty()) "后端没有可用数据口" else ""
        lastReport = 0
    }

    private fun control(packet: Packet) {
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
                        f.getValue("ttl").toLong()
                        token = f.getValue("tok").also { require(it.isNotBlank()) }
                    }
                    "fb_off_ack" -> if (timers.closeEnd != null) {
                        timers.closeEnd = null
                        fallbackDecoder = null
                    }
                }
            }
            META, SNAP -> if (server == null && timers.closeEnd == null) {
                val frame = fallbackDecoder?.feed(packet) ?: return
                if (feed.accept(frame, monotonic())) fallback = true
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
        starting = false
    }

    private fun loseData(error: Exception) {
        val wasStreaming = server != null
        closeData()
        if (error is Refused && error.code in 1..3) throw error
        issue = "数据口 · " + message(error)
        probeAt = monotonic() + if (wasStreaming) 0 else 5000
        lastReport = 0
    }

    private fun loseHeartbeat(error: Exception) {
        // 旧 Hub 不认识 v=3：Bye code=1 只表示版本不支持，降级 v2 后立即重试。
        if (error is Refused && error.code == 1 && version == VERSION_V3) {
            version = VERSION_V2
            lz4Offer = false
            lz4 = false
            heartbeat?.close()
            heartbeat = null
            writer = null
            ping = null
            fallback = false
            fallbackDecoder = null
            announcedNick = ""
            offeredNick = ""
            closeData()
            sid = ""
            token = ""
            servers = emptyList()
            previous = null
            retries = 0
            val now = monotonic()
            timers.lost(now, false)
            timers.graceEnd = null
            retryAt = now
            lastReport = 0
            return
        }
        if (error is Refused && error.permanent) throw error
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
        val stale = feed.stale(now)
        val label = when {
            stale -> "数据已过期"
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
        // The UI retains a frozen last frame. Only 'latest' is eligible for live consumers.
        return LinkStatus(label, true, writer != null, ping, server, fallback, stale, feed.age(now),
            feed.count, rate, bps, feed.snapshot, issue, timers.closeEnd != null, feed.stream,
            if (writer != null || server != null) version else 0,
            lz4 && (writer != null || server != null))
    }
}
