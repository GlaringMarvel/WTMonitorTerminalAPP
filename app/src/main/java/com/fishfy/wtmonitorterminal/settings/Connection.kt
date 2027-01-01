package com.fishfy.wtmonitorterminal.settings

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private val label = Regex("[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?")
private val keyFormat = Regex("[a-fA-F0-9]{32}")

fun isHost(host: String): Boolean {
    if (host.length !in 1..253 || host.equals("localhost", true)) return false
    val parts = host.split('.')
    if (host.all { it.isDigit() || it == '.' }) {
        return parts.size == 4 && parts.all {
            it.length in 1..3 && (it.length == 1 || it.first() != '0') && it.toIntOrNull() in 0..255
        } && parts.first() !in listOf("127", "0")
    }
    return parts.all { label.matches(it) }
}

fun newClientId(): String = UUID.randomUUID().toString().replace("-", "")

data class LinkConfig(
    val host: String,
    val port: Int,
    val key: String,
    val autoConnect: Boolean,
    val preferredServer: Int?
) {
    init {
        require(isHost(host)) { "请填写心跳主机名或 IPv4 地址" }
        require(port in 1..65535) { "端口范围为 1～65535" }
        require(keyFormat.matches(key)) { "连接密钥需为 32 位十六进制字符" }
        require(preferredServer == null || preferredServer >= 0) { "首选服务器应为非负整数" }
    }

    override fun toString() = "LinkConfig(已隐藏连接信息)"
}

enum class LinkSource(val caption: String, val field: String) {
    HUB("Hub", "hub"), FRP("FRP 直连", "frp")
}

enum class Orientation(val caption: String) {
    Portrait("竖屏"), Landscape("横屏"), System("跟随系统")
}

enum class MapSource(val caption: String) {
    AUTO("自动跟随"), GROUND("固定陆战"), AIR("固定空战")
}

data class Preferences(
    val gameHost: String = "",
    val link: LinkConfig? = null,
    val nickname: String = "",
    val light: Boolean = false,
    val orientation: Orientation = Orientation.Portrait,
    val keepAwake: Boolean = false,
    val mapSource: MapSource = MapSource.AUTO,
    val fullMap: Boolean = true,
    val fixedCrop: Boolean = false,
    val squad: Set<String> = emptySet(),
    val effects: LinkEffects = LinkEffects(),
    val display: MapDisplay = MapDisplay(),
    val info: InfoOptions = InfoOptions(),
    val mapUpdateUrl: String = "",
    val followSystemTheme: Boolean = false,
    val linkFollow: LinkFollowOptions = LinkFollowOptions(),
    val frpLink: LinkConfig? = null
) {
    val hasLink get() = link != null || frpLink != null
    fun connection(source: LinkSource) = if (source == LinkSource.HUB) link else frpLink
    fun withConnection(source: LinkSource, config: LinkConfig?) =
        if (source == LinkSource.HUB) copy(link = config) else copy(frpLink = config)
}

data class LinkFollowOptions(val enabled: Boolean = false, val pauseSeconds: Int = 3, val zoom: Double = 2.0) {
    companion object {
        val PAUSE = 1..30
        val ZOOM = 0.25..50.0
    }

    fun normalized() = copy(pauseSeconds = pauseSeconds.takeIf { it in PAUSE } ?: 3,
        zoom = zoom.takeIf { it in ZOOM } ?: 2.0)
}

internal val VEHICLE_SIZE_RANGE = 6..48

/** Display options for data-link entities and static map symbols. */
data class LinkEffects(
    val edgeArrows: Boolean = false,
    val enemyCross: Boolean = false,
    val allyCross: Boolean = false,
    val ghosts: Boolean = false,
    val persistentGhosts: Boolean = false,
    val enemySeconds: Int = 120,
    val allySeconds: Int = 120,
    val ghostSeconds: Int = 30,
    val airSize: Int = 18,
    val groundSize: Int = 24,
    val airOpacity: Int = 50,
    val groundOpacity: Int = 20
) {
    fun normalized() = copy(
        enemySeconds = enemySeconds.takeIf { it in 5..1800 } ?: 120,
        allySeconds = allySeconds.takeIf { it in 5..1800 } ?: 120,
        ghostSeconds = ghostSeconds.takeIf { it in 5..600 } ?: 30,
        airSize = airSize.takeIf { it in VEHICLE_SIZE_RANGE } ?: 18,
        groundSize = groundSize.takeIf { it in VEHICLE_SIZE_RANGE } ?: 24,
        airOpacity = airOpacity.takeIf { it in 0..100 } ?: 50,
        groundOpacity = groundOpacity.takeIf { it in 0..100 } ?: 20
    )
}

/** Long-lived map view preferences. Camera position itself stays runtime-only. */
data class MapDisplay(
    val follow: Boolean = false,
    val autoZoom: Boolean = true,
    val edgePan: Boolean = true,
    val showEta: Boolean = true,
    val warning: Boolean = true,
    val selfTrail: Boolean = true,
    val allyTrails: Boolean = false,
    val allyDeaths: Boolean = false,
    val shotDown: Boolean = true,
    val directions: Boolean = false,
    val followZoom: Double = 1.0,
    val fill: Int = 80,
    val warningPercent: Int = 10
) {
    fun normalized() = copy(
        followZoom = followZoom.takeIf { it.isFinite() && it in 1.0..10.0 } ?: 1.0,
        fill = fill.takeIf { it in 30..100 } ?: 80,
        warningPercent = warningPercent.takeIf { it in 1..50 } ?: 10
    )
}

internal fun Preferences.normalized() = copy(
    light = light && !followSystemTheme,
    squad = squad.map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
    effects = effects.normalized(),
    display = display.normalized(),
    linkFollow = linkFollow.normalized(),
    info = info.normalized()
)

data class ConnectionProfile(val link: LinkConfig, val gameHost: String?) {
    fun merge(current: Preferences, useGameHost: Boolean) = current.copy(
        link = link,
        gameHost = if (useGameHost && gameHost != null) gameHost else current.gameHost
    )

    override fun toString() = "ConnectionProfile(已隐藏连接信息)"
}

private fun JSONObject.requiredText(field: String) = (opt(field) as? String)?.trim()
    ?: throw IllegalArgumentException("缺少或无效的 $field")

private fun readLink(json: JSONObject): LinkConfig {
    fun int(field: String) = json.opt(field) as? Int
        ?: throw IllegalArgumentException("$field 应为整数")
    val auto = json.opt("auto_connect") as? Boolean
        ?: throw IllegalArgumentException("auto_connect 应为布尔值")
    // A bad optional legacy server choice must not discard the remaining saved connection.
    val preferred = if (json.isNull("preferred_server")) null
        else (json.opt("preferred_server") as? Int)?.takeIf { it >= 0 }
    return LinkConfig(json.requiredText("heartbeat_host"), int("heartbeat_port"),
        json.requiredText("client_key"), auto, preferred)
}

internal fun LinkConfig.toJson() = JSONObject().apply {
    put("heartbeat_host", host)
    put("heartbeat_port", port)
    put("client_key", key)
    put("auto_connect", autoConnect)
    put("preferred_server", preferredServer ?: JSONObject.NULL)
}

// Local settings never contain the installation ID, live data or map resources.
fun Preferences.toLocalJson(): String {
    val p = normalized()
    return JSONObject().apply {
        put("schemaVersion", CONFIG_SCHEMA_VERSION)
        put("kind", "full")
        put("game_host", p.gameHost)
        put("nickname", p.nickname)
        put("light", p.light)
        put("follow_system_theme", p.followSystemTheme)
        put("map_update_url", p.mapUpdateUrl)
        put("orientation", p.orientation.name)
        put("keep_awake", p.keepAwake)
        put("map_source", p.mapSource.name)
        put("full_map", p.fullMap)
        put("fixed_crop", p.fixedCrop)
        if (p.linkFollow != LinkFollowOptions()) put("link_follow", JSONObject().apply {
            put("enabled", p.linkFollow.enabled)
            put("pause_s", p.linkFollow.pauseSeconds)
            put("zoom", p.linkFollow.zoom)
        })
        put("squad", JSONArray(p.squad.toList()))
        put("effects", JSONObject().apply {
            put("edge_arrows", p.effects.edgeArrows)
            put("enemy_cross", p.effects.enemyCross)
            put("ally_cross", p.effects.allyCross)
            put("ghosts", p.effects.ghosts)
            put("persistent_ghosts", p.effects.persistentGhosts)
            put("enemy_seconds", p.effects.enemySeconds)
            put("ally_seconds", p.effects.allySeconds)
            put("ghost_seconds", p.effects.ghostSeconds)
            put("air_size", p.effects.airSize)
            put("ground_size", p.effects.groundSize)
            put("air_opacity", p.effects.airOpacity)
            put("ground_opacity", p.effects.groundOpacity)
        })
        put("display", JSONObject().apply {
            put("follow", p.display.follow)
            put("auto_zoom", p.display.autoZoom)
            put("edge_pan", p.display.edgePan)
            put("show_eta", p.display.showEta)
            put("warning", p.display.warning)
            put("self_trail", p.display.selfTrail)
            put("ally_trails", p.display.allyTrails)
            put("ally_deaths", p.display.allyDeaths)
            put("shot_down", p.display.shotDown)
            put("directions", p.display.directions)
            put("follow_zoom", p.display.followZoom)
            put("fill", p.display.fill)
            put("warning_percent", p.display.warningPercent)
        })
        put("info", p.info.toJson())
        put("links", JSONObject().apply {
            for (source in LinkSource.entries) put(source.field, p.connection(source)?.toJson() ?: JSONObject.NULL)
        })
    }.toString()
}

fun readLocalJson(text: String, onRepair: (String) -> Unit = {}): Preferences {
    val root = parseConfigRoot(text)
    if (root["schemaVersion"] == JsonNumber("3")) return readFullConfig(root, 3, true, onRepair)
    if (root["schemaVersion"] == JsonNumber("2")) return readFullConfig(root, 2, repairLocalIconSizes = true)
    val json = JSONObject(text)
    require(json.opt("schemaVersion") == 1 && json.opt("kind") == "full") { "不支持的本地配置版本或类型" }
    val effectsJson = json.optJSONObject("effects") ?: JSONObject()
    val displayJson = json.optJSONObject("display") ?: JSONObject()
    return Preferences(
        gameHost = json.optString("game_host"),
        nickname = json.optString("nickname"),
        light = json.optBoolean("light") && !json.booleanOr("follow_system_theme", false),
        followSystemTheme = json.booleanOr("follow_system_theme", false),
        mapUpdateUrl = json.optString("map_update_url").takeIf { it.isEmpty() || isMapUpdateUrl(it) }.orEmpty(),
        keepAwake = json.optBoolean("keep_awake"),
        mapSource = MapSource.entries.firstOrNull { it.name == json.optString("map_source") } ?: MapSource.AUTO,
        fullMap = json.optBoolean("full_map", true),
        fixedCrop = json.optBoolean("fixed_crop"),
        linkFollow = readLinkFollow(root),
        squad = readSquad(json.optJSONArray("squad")),
        effects = LinkEffects(
            edgeArrows = effectsJson.booleanOr("edge_arrows", false),
            enemyCross = effectsJson.booleanOr("enemy_cross", false),
            allyCross = effectsJson.booleanOr("ally_cross", false),
            ghosts = effectsJson.booleanOr("ghosts", false),
            persistentGhosts = effectsJson.booleanOr("persistent_ghosts", false),
            enemySeconds = effectsJson.intOr("enemy_seconds", 120),
            allySeconds = effectsJson.intOr("ally_seconds", 120),
            ghostSeconds = effectsJson.intOr("ghost_seconds", 30),
            airSize = effectsJson.intOr("air_size", 18),
            groundSize = effectsJson.intOr("ground_size", 24),
            airOpacity = effectsJson.intOr("air_opacity", 50),
            groundOpacity = effectsJson.intOr("ground_opacity", 20)
        ).normalized(),
        display = MapDisplay(
            follow = displayJson.booleanOr("follow", false),
            autoZoom = displayJson.booleanOr("auto_zoom", true),
            edgePan = displayJson.booleanOr("edge_pan", true),
            showEta = displayJson.booleanOr("show_eta", true),
            warning = displayJson.booleanOr("warning", true),
            selfTrail = displayJson.booleanOr("self_trail", true),
            allyTrails = displayJson.booleanOr("ally_trails", false),
            allyDeaths = displayJson.booleanOr("ally_deaths", false),
            shotDown = displayJson.booleanOr("shot_down", true),
            directions = displayJson.booleanOr("directions", false),
            followZoom = displayJson.doubleOr("follow_zoom", 1.0),
            fill = displayJson.intOr("fill", 80),
            warningPercent = displayJson.intOr("warning_percent", 10)
        ).normalized(),
        info = readInfoOptions(json.optJSONObject("info")),
        orientation = Orientation.entries.firstOrNull { it.name == json.optString("orientation") }
            ?: Orientation.Portrait,
        link = if (json.has("heartbeat_host")) readLink(json) else null
    )
}

private fun readSquad(array: JSONArray?): Set<String> {
    if (array == null) return emptySet()
    return buildSet {
        for (i in 0 until array.length()) {
            val value = array.opt(i) as? String ?: continue
            value.trim().takeIf { it.isNotEmpty() }?.let(::add)
        }
    }
}

internal fun JSONObject.booleanOr(field: String, default: Boolean): Boolean =
    (opt(field) as? Boolean) ?: default

internal fun JSONObject.intOr(field: String, default: Int): Int {
    val value = (opt(field) as? Number)?.toDouble() ?: return default
    return if (value.isFinite() && value in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble() && value % 1.0 == 0.0)
        value.toInt() else default
}

internal fun JSONObject.doubleOr(field: String, default: Double): Double =
    (opt(field) as? Number)?.toDouble() ?: default
