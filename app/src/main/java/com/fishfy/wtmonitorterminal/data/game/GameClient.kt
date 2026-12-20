package com.fishfy.wtmonitorterminal.data.game

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.fishfy.wtmonitorterminal.data.link.monotonic
import com.fishfy.wtmonitorterminal.settings.isHost
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.*

data class Point(val x: Double, val y: Double)
data class Geometry(val generation: Long, val hud: Int, val min: Point, val max: Point,
                    val origin: Point, val steps: Point, val grid: Point)
data class LiveMap(val info: Geometry, val image: Bitmap, val compressed: ByteArray,
                   val geometryTrusted: Boolean = true)
data class ObjectFrame(val info: Geometry, val rows: JSONArray, val received: Long)

data class GameStatus(
    val online: Boolean = false, val flying: Boolean = false, val info: Geometry? = null,
    val map: LiveMap? = null, val objects: ObjectFrame? = null, val frames: Long = 0,
    val mission: String = "", val problem: String = "", val epoch: Long = 0, val testing: Boolean = false,
    val battleClosed: Boolean = false,
    val eta: String = "", val airborne: Boolean = false, val deaths: List<GameDeath> = emptyList(),
    val groundBattle: Boolean = false
) {
    val short get() = when {
        testing -> "连接中"
        !online -> if (problem.isEmpty()) "未连接" else "离线"
        info != null -> "局内"
        else -> "在线"
    }
    val label get() = when {
        testing -> "正在连接游戏电脑"
        !online -> problem.ifEmpty { "未连接" }
        info == null -> "在线 · 未取得有效战场"
        flying -> "在线 · 已出击"
        else -> "在线 · 地图有效 · 未出击"
    }
}

internal fun geometry(raw: JSONObject): Geometry? {
    if (!raw.getBoolean("valid")) return null
    fun point(key: String): Point {
        val a = raw.getJSONArray(key)
        return Point(a.getDouble(0), a.getDouble(1)).also { require(it.x.isFinite() && it.y.isFinite()) }
    }
    val info = Geometry(raw.optLong("map_generation"), raw.optInt("hud_type"),
        point("map_min"), point("map_max"), point("grid_zero"), point("grid_steps"), point("grid_size"))
    require(info.min.x < info.max.x && info.min.y < info.max.y &&
        (info.max.x - info.min.x).isFinite() && (info.max.y - info.min.y).isFinite())
    return info
}

private class HttpError(val status: Int) : IOException()
internal fun gameError(e: Exception) = when {
    e.message?.contains("cleartext", true) == true -> "系统限制了 8111 明文 HTTP"
    e is SecurityException || e.message?.contains("EACCES") == true || e.message?.contains("EPERM") == true ->
        "局域网访问被拒绝，请检查权限"
    e is HttpError -> "8111 返回 HTTP ${e.status}"
    e is UnknownHostException -> "找不到游戏电脑，请检查地址"
    e is SocketTimeoutException -> "8111 超时，请检查同一局域网和防火墙"
    e is IOException -> "8111 不可达，请检查游戏是否运行及电脑地址"
    else -> "8111 返回的数据格式异常"
}

private class GameHttp(private val host: String) {
    // Host is user-configured. Only fixed game endpoints on port 8111 are used, with no proxy/redirect.
    fun read(path: String, limit: Int): ByteArray {
        val conn = URL("http", host, 8111, path).openConnection(Proxy.NO_PROXY) as HttpURLConnection
        conn.connectTimeout = 1300
        conn.readTimeout = if (path.startsWith("/map.img")) 4000 else 1500
        conn.useCaches = false
        conn.instanceFollowRedirects = false
        try {
            if (conn.responseCode != 200) throw HttpError(conn.responseCode)
            return conn.inputStream.use { input ->
                val bytes = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    require(bytes.size() + n <= limit)
                    bytes.write(buffer, 0, n)
                }
                bytes.toByteArray()
            }
        } finally {
            conn.disconnect()
        }
    }
}

internal class GameClient(
    val host: String,
    private val clock: () -> Long = ::monotonic,
    private val fetch: (String, Int) -> ByteArray = GameHttp(host)::read
) {
    init { require(isHost(host)) }
    private val imageOwnership = MapImageOwnership(clock)
    // collectLatest serializes retries. Cursors, clocks, counters and side evidence belong to the PC,
    // not the lifetime of a single polling coroutine.
    private val battle = Battle()
    private var status = GameStatus(testing = true)
    private val seenHuds = mutableSetOf<Int>()
    private var wasClosed = false

    private fun read(path: String, limit: Int = 2 * 1024 * 1024) = fetch(path, limit)
    private fun json(path: String) = JSONObject(read(path).decodeToString())
    fun probe() = json("/state").getBoolean("valid")
    private fun info() = geometry(json("/map_info.json"))

    private fun loadMap(g: Geometry): LiveMap {
        val bytes = read("/map.img?gen=${g.generation}", 16 * 1024 * 1024)
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true; inSampleSize = 1 }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        require(options.outWidth > 0 && options.outHeight > 0)
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 2048) {
            options.inSampleSize *= 2
        }
        options.inJustDecodeBounds = false
        return LiveMap(g, requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)), bytes)
    }

    /** One scheduler per game PC. Slow requests skip a tick instead of growing a queue. */
    suspend fun run(nickname: () -> String, publish: suspend (GameStatus) -> Unit) = withContext(Dispatchers.IO) {
        var nextState = 0L
        var nextMap = 0L
        var nextImage = 0L
        var nextObjects = 0L
        var nextHud = 0L
        var nextMission = 0L
        var nextReport = 0L
        var imageError = ""
        var objectError = ""
        // Keep the last trusted fingerprint on retry, but reverify the pixels against current info.
        var reverify = status.info != null
        imageOwnership.newEpoch()
        var immediate = false

        fun syncBattle() {
            // A finish advances the epoch on the results screen, not on entry to the
            // next map. Re-arm on reopening even if the results map was verified again.
            if (status.epoch != battle.epoch || wasClosed != battle.closed) immediate = true
            if (status.epoch != battle.epoch || (wasClosed && !battle.closed)) {
                seenHuds.clear()
                imageOwnership.newEpoch()
                status = status.copy(epoch = battle.epoch, objects = null, map = null, info = null)
                nextMap = 0
                imageError = ""
                objectError = ""
            }
            wasClosed = battle.closed
        }

        fun updateInfo(value: Geometry?, now: Long) {
            battle.map(value != null, now, value?.hud)
            syncBattle()
            if (value != null) seenHuds.add(value.hud)
            if (value != status.info || reverify) {
                reverify = false
                if (battle.closed) imageOwnership.newEpoch() else imageOwnership.resetPending()
                status = status.copy(info = value, map = null, objects = null)
                nextImage = 0
                nextObjects = 0
                imageError = ""
                objectError = ""
            }
            nextMap = now + 500
        }
        while (isActive) {
            val now = clock()
            val previousFrames = status.frames
            if (now >= nextState) {
                val wasOnline = battle.online
                try {
                    val active = probe()
                    battle.state(true, clock())
                    syncBattle()
                    if (!wasOnline) { nextMap = 0; nextMission = 0; nextHud = 0 }
                    status = status.copy(online = true, testing = false, flying = active, problem = "")
                } catch (e: Exception) {
                    battle.state(false, clock())
                    status = if (battle.online) status.copy(problem = gameError(e))
                        else GameStatus(frames = status.frames, problem = gameError(e), epoch = battle.epoch)
                }
                nextState = now + if (battle.online) 200 else 1000
            }
            if (status.online && status.problem.isEmpty()) {
                try {
                    if (now >= nextMap) {
                        updateInfo(info(), clock())
                        objectError = ""
                    }
                    val before = status.info
                    if (before != null && now >= nextObjects) {
                        nextObjects = now + 125
                        val rows = JSONArray(read("/map_obj.json").decodeToString().ifBlank { "[]" })
                        val received = clock()
                        if (seenHuds.size > 1 || received >= nextMap) updateInfo(info(), received)
                        if (status.info == before) status = status.copy(
                            objects = ObjectFrame(before, rows, received), frames = status.frames + 1)
                        objectError = ""
                    }
                } catch (e: Exception) {
                    objectError = "地图 · " + gameError(e)
                    nextMap = now + 500
                    nextObjects = now + 500
                    status = status.copy(objects = null)
                }
                if (now >= nextMission) {
                    nextMission = now + if (status.info != null) 1000 else 5000
                    try {
                        val mission = json("/mission.json").optString("status").trim().lowercase()
                        battle.mission(mission)
                        status = status.copy(mission = mission)
                    } catch (_: Exception) { /* Optional signal; keep the last known mission. */ }
                }
                if (now >= nextHud) {
                    nextHud = now + 500
                    try {
                        val bytes = read("/hudmsg?lastEvt=${battle.eventId}&lastDmg=${battle.damageId}")
                        val hud = JSONTokener(bytes.decodeToString()).nextValue()
                        battle.hud(hud, nickname(), clock())
                    } catch (_: Exception) { /* A missing HUD must not stop map polling. */ }
                }
                // Apply every signal for this tick before committing a new fingerprint.
                syncBattle()
                val current = status.info
                if (current != null && now >= nextImage &&
                    (status.map?.geometryTrusted != true || imageOwnership.needsRecheck)) {
                    nextImage = now + if (status.map == null) 1000 else 3000
                    var candidate: LiveMap? = null
                    try {
                        val photo = loadMap(current)
                        candidate = photo
                        ensureActive()
                        updateInfo(info(), clock())
                        ensureActive()
                        if (status.info == current) {
                            val trusted = imageOwnership.accept(photo)
                            val shown = status.map
                            if (shown == null || shown.geometryTrusted != trusted ||
                                !shown.compressed.contentEquals(photo.compressed)) {
                                status = status.copy(map = photo.copy(geometryTrusted = trusted),
                                    objects = if (shown == null) status.objects else null)
                                candidate = null
                            }
                        }
                        imageError = ""
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (e: Exception) {
                        // Don't turn a one-off verification into an endless retry loop.
                        if (status.map?.geometryTrusted == true) imageOwnership.resetPending()
                        else imageError = "原图 · " + gameError(e)
                    } finally { candidate?.image?.recycle() }
                }
            }
            if (status.frames != previousFrames) {
                // Only a frame still valid after this tick's HUD, mission and image checks is usable.
                status.objects?.let { battle.observe(it) }
                immediate = true
            }
            val reportAt = clock()
            if (immediate || reportAt >= nextReport) {
                val live = status.online && !battle.closed
                publish(status.copy(battleClosed = battle.closed,
                    airborne = live && battle.airborne, groundBattle = battle.groundBattle,
                    eta = if (live && status.objects != null) battle.eta(reportAt) else "",
                    deaths = if (live) battle.deaths(reportAt) else emptyList(),
                    problem = status.problem.ifBlank { imageError.ifBlank { objectError } }))
                nextReport = reportAt + 240
                immediate = false
            }
            delay(20)
        }
    }
}

/** A map-info transition can precede the game's redraw of map.img. */
internal class MapImageOwnership(private val now: () -> Long = ::monotonic) {
    private var previousInfo: Geometry? = null
    private var previousPixels: IntArray? = null
    private var acrossEpoch = false
    private var pending: Geometry? = null
    private var pendingSince = 0L
    private var verifyAt: Long? = null

    val needsRecheck get() = pending != null || verifyAt?.let { now() >= it } == true

    // A small same-generation refinement can move the edges by a fraction of a
    // sample cell. A jump to a different world extent must wait for a redraw.
    private fun Geometry.nearBounds(other: Geometry): Boolean {
        val dx = (max.x - min.x) / 32
        val dy = (max.y - min.y) / 32
        return kotlin.math.abs(min.x - other.min.x) <= dx && kotlin.math.abs(max.x - other.max.x) <= dx &&
            kotlin.math.abs(min.y - other.min.y) <= dy && kotlin.math.abs(max.y - other.max.y) <= dy
    }

    fun accept(photo: LiveMap): Boolean {
        val sampled = Bitmap.createScaledBitmap(photo.image, 32, 32, true)
        val pixels = IntArray(1024)
        try { sampled.getPixels(pixels, 0, 32, 0, 0, 32, 32) }
        finally { if (sampled !== photo.image) sampled.recycle() }
        val old = previousInfo
        val samePicture = previousPixels?.let { saved ->
            var delta = 0L
            for (index in pixels.indices) {
                var shift = 0
                while (shift <= 16) {
                    delta += kotlin.math.abs(((pixels[index] ushr shift) and 255) - ((saved[index] ushr shift) and 255))
                    shift += 8
                }
            }
            delta / (pixels.size * 3.0) <= 1.2
        } == true
        val info = photo.info
        if (old != null && samePicture && (acrossEpoch || old != info)) {
            if (pending != info) {
                pending = info
                pendingSince = now()
            }
            if (acrossEpoch) {
                // Repeated battles may differ in generation, not in HUD, bounds or grid.
                if (old.copy(generation = info.generation) != info) return false
            } else if (old.hud != info.hud || old.generation != info.generation || !old.nearBounds(info)) {
                return false
            }
            if (now() - pendingSince < 2000) return false
        }
        // A different scene can share the same geometry. Check once more after
        // provisional reuse, without polling map.img on every object frame.
        verifyAt = if (samePicture && acrossEpoch) now() + 5_000 else null
        pending = null
        acrossEpoch = false
        previousInfo = info
        previousPixels = pixels
        return true
    }

    fun resetPending() {
        // Time spent without valid map info cannot count towards a stable correction.
        pending = null
        verifyAt = null
    }

    fun newEpoch() {
        // Only keep the last trusted 32×32 fingerprint and geometry, never the bitmap.
        acrossEpoch = previousInfo != null
        resetPending()
    }
}
