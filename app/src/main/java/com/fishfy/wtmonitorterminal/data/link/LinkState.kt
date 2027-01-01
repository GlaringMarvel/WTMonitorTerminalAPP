package com.fishfy.wtmonitorterminal.data.link

import com.fishfy.wtmonitorterminal.settings.isHost
import com.fishfy.wtmonitorterminal.settings.LinkSource

internal data class Server(val id: Int, val host: String, val port: Int, val quota: Int, val load: Int)
internal fun parseServers(text: String): List<Server> {
    if (text.isBlank()) return emptyList()
    return text.split(';').map {
        val a = it.split(',')
        require(a.size == 5)
        Server(a[0].toInt(), a[1], a[2].toInt(), a[3].toInt(), a[4].toInt()).also { s ->
            require(isHost(s.host) && s.port in 1..65535 && s.quota > 0 && s.load >= 0)
        }
    }
}

data class LinkStatus(
    val label: String = "未连接", val active: Boolean = false, val heartbeat: Boolean = false,
    val ping: Long? = null, val server: Int? = null, val fallback: Boolean = false,
    val stale: Boolean = false, val age: Long? = null, val count: Long = 0, val rate: Int = 0,
    val bytesPerSecond: Long = 0, val snapshot: Snapshot? = null, val problem: String = "",
    val closingFallback: Boolean = false, val stream: Long = 0,
    /** 观看口仅支持 v4 布局 2。0 表示尚无有效握手。 */
    val protocol: Int = 0, val lz4: Boolean = false,
    /** SNAP read time on the local monotonic clock, before decoding and either delivery queue. */
    val receivedAt: Long? = null,
    val heartbeatLz4: Boolean = false, val dataLz4: Boolean = false,
    val source: LinkSource = LinkSource.HUB
) {
    val full get() = server != null && !stale && snapshot?.fallback == false
    val short get() = when {
        stale -> "已过期"
        full -> if (heartbeat) "正式流" else "恢复中"
        fallback -> "仅玩家"
        active && heartbeat -> "等首帧"
        active -> "连接中"
        problem.isNotBlank() -> "异常"
        else -> "未连接"
    }
}

internal const val STALE_MS = 3000L
internal const val HEARTBEAT_MS = 5000L
internal const val GRACE_MS = 10000L

// Each decoded formal keyframe is a new arrival, even when two rooms use identical numbers.
internal fun Snapshot.duplicates(previous: Snapshot) = sameLayout(previous) && seq == previous.seq &&
    (fallback || !keyframe || this === previous)
internal class Feed {
    var snapshot: Snapshot? = null
        private set
    var changedAt: Long? = null
        private set
    var count = 0L
        private set
    var stream = 0L
        private set

    private var channel: Any? = null

    fun accept(frame: Snapshot, now: Long, channel: Any? = null): Boolean {
        val previous = snapshot
        if (previous != null) {
            val switched = this.channel !== channel
            if (!switched && frame.duplicates(previous)) return false
            if (switched || !frame.sameLayout(previous) || frame.seq < previous.seq ||
                frame.keyframe && !frame.fallback) stream++
        }
        this.channel = channel
        snapshot = frame
        changedAt = now
        count++
        return true
    }

    fun age(now: Long) = changedAt?.let { (now - it).coerceAtLeast(0L) }
    fun stale(now: Long) = (age(now) ?: 0L) >= STALE_MS
}

internal class Deadlines {
    var lastPong = 0L
    var graceEnd: Long? = null
    var closeEnd: Long? = null
    fun connected(now: Long) {
        lastPong = now
        graceEnd = null
    }
    fun lost(now: Long, keepData: Boolean) {
        if (keepData && graceEnd == null) graceEnd = now + GRACE_MS
        closeEnd = null
    }
    fun heartbeatExpired(now: Long) = now - lastPong >= HEARTBEAT_MS || closeEnd?.let { now >= it } == true
    fun graceExpired(now: Long) = graceEnd?.let { now >= it } == true
}
