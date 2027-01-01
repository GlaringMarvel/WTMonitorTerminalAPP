package com.fishfy.wtmonitorterminal.settings

import org.json.JSONObject
import java.io.InputStream
import java.net.URI

const val CONFIG_SCHEMA_VERSION = 3

enum class ConfigKind { CONNECTION, FULL }

/** Preview has no side effects. Applying next remains an explicit caller action. */
data class ConfigPreview(
    val kind: ConfigKind,
    val sourceVersion: Int,
    val next: Preferences,
    val summary: List<String>
) {
    override fun toString() = "ConfigPreview(kind=$kind, sourceVersion=$sourceVersion, 变更项=${summary.size})"
}

enum class SettingsSection {
    CONNECTION, IDENTITY, MAP, PLAYER_FIELDS, ROCKET_FIELDS, BOMB_FIELDS,
    AMMO_FILTERS, APPLICATION, QUICK_AND_CIRCLE, ALL
}

/** URL validation never resolves a host or accesses the network. */
fun isMapUpdateUrl(value: String): Boolean {
    if (value.isEmpty() || value != value.trim() || value.length > 4096) return false
    val uri = try { URI(value) } catch (_: Exception) { return false }
    if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.isOpaque ||
        uri.rawUserInfo != null || uri.rawFragment != null) return false
    val authority = uri.rawAuthority ?: return false
    val host = uri.host ?: return false
    if (host.isEmpty() || '@' in authority || authority.endsWith(':')) return false
    if (uri.port != -1 && uri.port !in 1..65535) return false
    if (host.startsWith('[') && host.endsWith(']')) {
        // URI has already validated the IPv6 literal. Zone identifiers are not portable URLs.
        return '%' !in host
    }
    val plain = host.removeSuffix(".")
    if (plain.length !in 1..253) return false
    val parts = plain.split('.')
    if (plain.all { it in '0'..'9' || it == '.' }) {
        return parts.size == 4 && parts.all {
            it.length in 1..3 && (it.length == 1 || it.first() != '0') && it.toIntOrNull() in 0..255
        }
    }
    val label = Regex("[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?")
    return parts.all(label::matches)
}

fun prepareConfig(text: String, current: Preferences, useGameHost: Boolean = false): ConfigPreview {
    val root = parseConfigRoot(text)
    val (kind, version) = configHeader(root)
    val next = when (kind) {
        ConfigKind.FULL -> readFullConfig(root, version).let { if (version < 3) it.copy(frpLink = current.frpLink) else it }
        ConfigKind.CONNECTION -> readConnectionConfig(root, version, current, useGameHost)
    }
    // A preview is applicable only if the fully merged/migrated value can use the saved format.
    fullConfigText(next)
    val source = if (kind == ConfigKind.CONNECTION) {
        if (version < 3) LinkSource.HUB else connectionSource(root)
    } else null
    return ConfigPreview(kind, version, next, configSummary(current, next, version, source))
}

/** Exports intentionally contain the ordinary connection key. Callers warn before sharing. */
fun exportConfig(current: Preferences, kind: ConfigKind, includeGameHost: Boolean = false,
                 source: LinkSource = LinkSource.HUB): String {
    require(current == current.normalized()) { "设置包含无效值，请先检查设置" }
    if (kind == ConfigKind.FULL) return fullConfigText(current)
    val link = requireNotNull(current.connection(source)) { "请先配置数据链再导出连接资料" }
    val json = link.toJson().apply {
        put("kind", "connection")
        put("schemaVersion", if (source == LinkSource.HUB) 2 else CONFIG_SCHEMA_VERSION)
        if (source == LinkSource.FRP) put("source", source.field)
        if (includeGameHost) put("game_host", current.gameHost)
    }
    val text = json.toString(2)
    // The writer and editor share validation. Never silently repair an invalid export.
    prepareConfig(text, current, useGameHost = true)
    return text
}

private fun fullConfigText(current: Preferences): String {
    require(current == current.normalized()) { "设置包含无效值，请先检查设置" }
    val text = JSONObject(current.toLocalJson()).toString(2)
    // Includes canonical whitespace and migrated defaults in the exact same size/type check.
    readFullConfig(parseConfigRoot(text), CONFIG_SCHEMA_VERSION)
    return text
}

/** Existing public-connection entry remains version 1, including its ignored extra fields. */
fun readProfile(input: InputStream): ConnectionProfile = readLegacyProfile(readConfigText(input))
fun readProfile(bytes: ByteArray): ConnectionProfile = readLegacyProfile(decodeConfigText(bytes))

private fun readLegacyProfile(text: String): ConnectionProfile {
    val root = parseConfigRoot(text)
    val (kind, version) = configHeader(root)
    require(kind == ConfigKind.CONNECTION && version == 1) { "请选择版本 1 的安卓连接资料" }
    val fields = ConfigFields(root)
    val link = readLinkConfig(fields, null, requireComplete = true, legacy = true)
    val game = if (root["game_host"] == null) null else fields.text("game_host", "").trim().also {
        require(isHost(it)) { "游戏电脑地址无效" }
    }
    return ConnectionProfile(link, game)
}

private fun configHeader(root: ConfigObject): Pair<ConfigKind, Int> {
    val fields = ConfigFields(root)
    val version = fields.int("schemaVersion", 0)
    require(version in 1..CONFIG_SCHEMA_VERSION) { "不支持的配置版本，请使用版本 1、2 或 3" }
    val kind = when (fields.text("kind", "")) {
        "connection" -> ConfigKind.CONNECTION
        "full" -> ConfigKind.FULL
        else -> throw IllegalArgumentException("配置类型应为 connection 或 full")
    }
    return kind to version
}

private val LINK_FIELDS = setOf("heartbeat_host", "heartbeat_port", "client_key", "auto_connect", "preferred_server")
private val HEADER_FIELDS = setOf("schemaVersion", "kind")
private val FULL_FIELDS = setOf("game_host", "nickname", "light", "follow_system_theme", "orientation", "keep_awake",
    "map_source", "full_map", "fixed_crop", "squad", "effects", "display", "info", "map_update_url")

private fun connectionSource(root: ConfigObject) = requireNotNull(LinkSource.entries.firstOrNull {
    root["source"] == it.field
}) { "请选择有效的连接资料来源" }

private fun readConnectionConfig(root: ConfigObject, version: Int, current: Preferences, useGameHost: Boolean): Preferences {
    val fields = ConfigFields(root)
    // Version 1 public files historically carried unrelated desktop/identity metadata.
    val source = if (version < 3) LinkSource.HUB else connectionSource(root)
    val existing = current.connection(source)
    if (version >= 2) fields.checkKeys(HEADER_FIELDS + LINK_FIELDS + "game_host" +
        if (version >= 3) setOf("source") else emptySet())
    if (version >= 3) fields.requireKeys(LINK_FIELDS)
    require(root.keys.any { it in LINK_FIELDS || it == "game_host" }) { "连接资料未包含可应用的连接字段" }
    val link = if (root.keys.any { it in LINK_FIELDS }) {
        readLinkConfig(fields, existing, requireComplete = version != 2, legacy = version == 1)
    } else existing
    val game = if (version == 1 && root["game_host"] == null) null else if (root.containsKey("game_host")) fields.text("game_host", "").also {
        require(it.isEmpty() || isHost(it)) { "游戏电脑地址无效" }
    } else null
    return current.withConnection(source, link).copy(gameHost = if (useGameHost && game != null) game else current.gameHost)
}

private fun readLinkConfig(fields: ConfigFields, current: LinkConfig?, requireComplete: Boolean, legacy: Boolean): LinkConfig {
    if (requireComplete) fields.requireKeys(LINK_FIELDS - "preferred_server")
    fun requiredText(name: String, old: String?): String {
        val text = if (fields.has(name)) fields.text(name, "") else old
            ?: throw IllegalArgumentException("连接资料缺少必要字段")
        return if (legacy) text.trim() else text
    }
    val host = requiredText("heartbeat_host", current?.host)
    val key = requiredText("client_key", current?.key)
    val port = if (fields.has("heartbeat_port")) fields.int("heartbeat_port", 0)
        else current?.port ?: throw IllegalArgumentException("连接资料缺少必要字段")
    val auto = if (fields.has("auto_connect")) fields.boolean("auto_connect", false)
        else current?.autoConnect ?: throw IllegalArgumentException("连接资料缺少必要字段")
    val preferred = if (!fields.has("preferred_server")) {
        if (requireComplete) null else current?.preferredServer
    } else fields.nullableInt("preferred_server")
    return LinkConfig(host, port, key, auto, preferred)
}

// P5 could persist dormant flags. Preserve the mode it actually displayed: follow > crop > zoom.
internal fun Preferences.migrateCamera(): Preferences = when {
    display.follow && (fixedCrop || display.autoZoom) -> copy(fixedCrop = false, display = display.copy(autoZoom = false))
    fixedCrop && display.autoZoom -> copy(display = display.copy(autoZoom = false))
    else -> this
}

// External imports fail atomically. Only local storage may repair an isolated, newly added group.
private fun <T> localGroup(repair: ((String) -> Unit)?, name: String, default: T, read: () -> T): T =
    try { read() } catch (e: IllegalArgumentException) {
        if (repair == null) throw e
        repair("${name}异常，已暂用默认值。")
        default
    }

internal fun readFullConfig(root: ConfigObject, version: Int, repairLocalIconSizes: Boolean = false,
                            repair: ((String) -> Unit)? = null): Preferences {
    require(root["kind"] == "full") { "请选择完整配置" }
    val fields = ConfigFields(root)
    fields.checkKeys(HEADER_FIELDS + FULL_FIELDS + "link_follow" + if (version >= 3) setOf("links") else LINK_FIELDS)
    val links = if (version >= 3) requireNotNull(fields.child("links")) else null
    if (links != null) ConfigFields(links).checkKeys(setOf("hub", "frp"))
    fun profile(source: LinkSource): LinkConfig? {
        if (links == null) return null
        return localGroup(repair, source.caption + " 连接资料", null) {
            require(links.containsKey(source.field)) { "完整配置缺少连接来源" }
            if (links[source.field] == null) null else {
                val group = ConfigFields(requireNotNull(ConfigFields(links).child(source.field)))
                group.checkKeys(LINK_FIELDS, true)
                readLinkConfig(group, null, true, false)
            }
        }
    }
    if (version >= 2) fields.requireKeys(FULL_FIELDS)
    val defaults = Preferences()
    val hasLink = root.keys.any { it in LINK_FIELDS }
    if (hasLink && version >= 2) fields.requireKeys(LINK_FIELDS)
    val value = Preferences(
        gameHost = fields.text("game_host", defaults.gameHost),
        link = if (hasLink) readLinkConfig(fields, null, true, version == 1) else profile(LinkSource.HUB),
        frpLink = profile(LinkSource.FRP),
        nickname = fields.text("nickname", defaults.nickname),
        light = fields.boolean("light", defaults.light),
        followSystemTheme = fields.boolean("follow_system_theme", defaults.followSystemTheme),
        orientation = fields.enum("orientation", defaults.orientation, Orientation.entries),
        keepAwake = fields.boolean("keep_awake", defaults.keepAwake),
        mapSource = fields.enum("map_source", defaults.mapSource, MapSource.entries),
        fullMap = fields.boolean("full_map", defaults.fullMap),
        fixedCrop = fields.boolean("fixed_crop", defaults.fixedCrop),
        linkFollow = readLinkFollow(root),
        squad = fields.strings("squad", defaults.squad).also { squad ->
            require(squad.all { it.isNotEmpty() && it == it.trim() }) { "队友名单不能含空名称或首尾空白" }
        },
        effects = fields.child("effects")?.let { readEffects(it, version) } ?: defaults.effects,
        display = fields.child("display")?.let { readDisplay(it, version) } ?: defaults.display,
        info = fields.child("info")?.let { readInfo(it, version, repairLocalIconSizes, repair) } ?: defaults.info,
        mapUpdateUrl = fields.text("map_update_url", defaults.mapUpdateUrl)
    )
    require(value.gameHost.isEmpty() || isHost(value.gameHost)) { "游戏电脑地址无效" }
    require(!value.light || !value.followSystemTheme) { "浅色主题与跟随系统主题不能同时启用" }
    require(value.mapUpdateUrl.isEmpty() || isMapUpdateUrl(value.mapUpdateUrl)) { "地图更新地址应为无凭据和片段的有效 HTTP 或 HTTPS 地址" }
    if (version == 1) return value.migrateCamera()
    require(value.migrateCamera() == value) { "固定裁切、自动放大和跟随本人不能同时启用，请只保留一项或全部关闭" }
    return value
}

internal fun readLinkFollow(root: ConfigObject): LinkFollowOptions {
    val f = ConfigFields(ConfigFields(root).child("link_follow") ?: return LinkFollowOptions())
    f.checkKeys(setOf("enabled", "pause_s", "zoom"), complete = true)
    return LinkFollowOptions(f.boolean("enabled", false), f.int("pause_s", 3, LinkFollowOptions.PAUSE),
        f.double("zoom", 2.0, LinkFollowOptions.ZOOM))
}

private fun readEffects(root: ConfigObject, version: Int): LinkEffects {
    val f = ConfigFields(root)
    f.checkKeys(setOf("edge_arrows", "enemy_cross", "ally_cross", "ghosts", "persistent_ghosts",
        "enemy_seconds", "ally_seconds", "ghost_seconds", "air_size", "ground_size", "air_opacity", "ground_opacity"), version >= 2)
    val d = LinkEffects()
    return LinkEffects(f.boolean("edge_arrows", d.edgeArrows), f.boolean("enemy_cross", d.enemyCross),
        f.boolean("ally_cross", d.allyCross), f.boolean("ghosts", d.ghosts), f.boolean("persistent_ghosts", d.persistentGhosts),
        f.int("enemy_seconds", d.enemySeconds, 5..1800), f.int("ally_seconds", d.allySeconds, 5..1800),
        f.int("ghost_seconds", d.ghostSeconds, 5..600), f.int("air_size", d.airSize, VEHICLE_SIZE_RANGE),
        f.int("ground_size", d.groundSize, VEHICLE_SIZE_RANGE), f.int("air_opacity", d.airOpacity, 0..100),
        f.int("ground_opacity", d.groundOpacity, 0..100))
}

private fun readDisplay(root: ConfigObject, version: Int): MapDisplay {
    val f = ConfigFields(root)
    f.checkKeys(setOf("follow", "auto_zoom", "edge_pan", "show_eta", "warning", "self_trail", "ally_trails",
        "ally_deaths", "shot_down", "directions", "follow_zoom", "fill", "warning_percent"), version >= 2)
    val d = MapDisplay()
    return MapDisplay(f.boolean("follow", d.follow), f.boolean("auto_zoom", d.autoZoom), f.boolean("edge_pan", d.edgePan),
        f.boolean("show_eta", d.showEta), f.boolean("warning", d.warning), f.boolean("self_trail", d.selfTrail),
        f.boolean("ally_trails", d.allyTrails), f.boolean("ally_deaths", d.allyDeaths), f.boolean("shot_down", d.shotDown),
        f.boolean("directions", d.directions), f.double("follow_zoom", d.followZoom, 1.0..10.0),
        f.int("fill", d.fill, 30..100), f.int("warning_percent", d.warningPercent, 1..50))
}

private fun readInfo(root: ConfigObject, version: Int, repairLocalIconSizes: Boolean,
                     repair: ((String) -> Unit)?): InfoOptions {
    val f = ConfigFields(root)
    val original = setOf("players", "rockets", "bombs", "circle_enabled", "radius_percent", "hold", "priority", "collapsed")
    f.checkKeys(if (version >= 3) original + setOf("aim_warning", "missile_warning") else original)
    if (version >= 2) f.requireKeys(original)
    val d = InfoOptions()
    return InfoOptions(
        players = f.child("players")?.let {
            readGroups(it, d.players, PlayerField.entries, version, retiredPlayerFields)
        } ?: d.players,
        rockets = f.child("rockets")?.let { readAmmo(it, d.rockets, version, repairLocalIconSizes) } ?: d.rockets,
        bombs = f.child("bombs")?.let { readAmmo(it, d.bombs, version, repairLocalIconSizes) } ?: d.bombs,
        circleEnabled = f.boolean("circle_enabled", d.circleEnabled),
        radiusPercent = f.int("radius_percent", d.radiusPercent, InfoOptions.RADIUS_RANGE),
        hold = f.boolean("hold", d.hold), priority = f.enum("priority", d.priority, QuickPriority.entries),
        collapsed = f.boolean("collapsed", d.collapsed),
        aimWarning = if (version < 3) d.aimWarning else localGroup(repair, "瞄准告警", d.aimWarning) {
            readAim(requireNotNull(f.child("aim_warning")) { "缺少瞄准告警" })
        },
        missileWarning = if (version < 3) d.missileWarning else localGroup(repair, "导弹告警", d.missileWarning) {
            readMissiles(requireNotNull(f.child("missile_warning")) { "缺少导弹告警" })
        }
    )
}

private fun readAmmo(root: ConfigObject, d: AmmoOptions, version: Int, repairLocalIconSizes: Boolean): AmmoOptions {
    val f = ConfigFields(root)
    // Older v2 backups contain all the original keys but no icon_size.
    val originalKeys = setOf("draw", "speed_on", "closure_on", "distance_on", "min_speed", "min_closure", "max_distance_km", "fields")
    f.checkKeys(originalKeys + "icon_size")
    if (version >= 2) f.requireKeys(originalKeys)
    val iconSize = try {
        f.int("icon_size", d.iconSize, AmmoOptions.ICON_SIZE_RANGE)
    } catch (e: IllegalArgumentException) {
        if (!repairLocalIconSizes) throw e
        d.iconSize
    }
    return AmmoOptions(f.boolean("draw", d.draw), f.boolean("speed_on", d.speedOn), f.boolean("closure_on", d.closureOn),
        f.boolean("distance_on", d.distanceOn), f.int("min_speed", d.minSpeed, AmmoOptions.SPEED_RANGE),
        f.int("min_closure", d.minClosure, AmmoOptions.CLOSURE_RANGE),
        f.double("max_distance_km", d.maxDistanceKm, AmmoOptions.DISTANCE_KM_RANGE),
        f.child("fields")?.let { readGroups(it, d.fields, AmmoField.entries, version) } ?: d.fields, iconSize)
}

private fun <T : Enum<T>> readGroups(
    root: ConfigObject, d: FieldGroups<T>, entries: List<T>, version: Int, retired: Set<String> = emptySet()
): FieldGroups<T> {
    val f = ConfigFields(root)
    f.checkKeys(setOf("normal", "quick", "circle"), version >= 2)
    fun group(name: String, default: Set<T>): Set<T> {
        val requested = f.strings(name, default.map { it.name }.toSet()) - retired
        return requested.mapTo(linkedSetOf()) { field ->
            entries.firstOrNull { it.name == field } ?: throw IllegalArgumentException("显示字段包含不支持的枚举值")
        }
    }
    return FieldGroups(group("normal", d.normal), group("quick", d.quick), group("circle", d.circle))
}

/** Field names in errors are exclusively the constant names passed by the schema reader. */
internal class ConfigFields(private val values: ConfigObject) {
    fun has(name: String) = values.containsKey(name)
    fun checkKeys(allowed: Set<String>, complete: Boolean = false) {
        require(values.keys.all { it in allowed }) { "配置包含不支持的字段" }
        if (complete) requireKeys(allowed)
    }
    fun requireKeys(required: Set<String>) {
        require(values.keys.containsAll(required)) { "配置缺少必要字段" }
    }
    private fun bad(name: String): Nothing = throw IllegalArgumentException("配置字段 $name 的类型或取值无效")
    fun text(name: String, default: String): String = if (!has(name)) default else values[name] as? String ?: bad(name)
    fun boolean(name: String, default: Boolean): Boolean = if (!has(name)) default else values[name] as? Boolean ?: bad(name)
    fun int(name: String, default: Int, range: IntRange = Int.MIN_VALUE..Int.MAX_VALUE): Int {
        if (!has(name)) return default
        val raw = (values[name] as? JsonNumber)?.text ?: bad(name)
        if (raw.any { it == '.' || it == 'e' || it == 'E' }) bad(name)
        return raw.toIntOrNull()?.takeIf { it in range } ?: bad(name)
    }
    fun nullableInt(name: String): Int? = if (values[name] == null) null else int(name, 0, 0..Int.MAX_VALUE)
    fun double(name: String, default: Double, range: ClosedFloatingPointRange<Double>): Double {
        if (!has(name)) return default
        val value = (values[name] as? JsonNumber)?.text?.toDoubleOrNull() ?: bad(name)
        return value.takeIf { it.isFinite() && it in range } ?: bad(name)
    }
    fun <T : Enum<T>> enum(name: String, default: T, entries: List<T>): T {
        if (!has(name)) return default
        return entries.firstOrNull { it.name == text(name, "") } ?: bad(name)
    }
    fun strings(name: String, default: Set<String>): Set<String> {
        if (!has(name)) return default
        val array = values[name] as? List<*> ?: bad(name)
        val strings = array.map { it as? String ?: bad(name) }
        if (strings.size != strings.toSet().size) bad(name)
        return strings.toSet()
    }
    @Suppress("UNCHECKED_CAST")
    fun child(name: String): ConfigObject? = if (!has(name)) null else values[name] as? ConfigObject ?: bad(name)
}

private fun configSummary(old: Preferences, next: Preferences, sourceVersion: Int, source: LinkSource?): List<String> = buildList {
    if (sourceVersion < CONFIG_SCHEMA_VERSION) add("旧版资料将迁移至 Hub，保留 FRP 直连资料")
    for (slot in LinkSource.entries) {
        if (source != null && slot != source) continue
        val before = old.connection(slot)
        val after = next.connection(slot)
        val action = when {
            before == after -> "保持不变"
            after == null -> "将清除"
            before == null -> "将新增"
            else -> "将覆盖"
        }
        add("${slot.caption} 连接资料$action" + if (after == null) "" else "（含密钥）")
        if (before?.key != after?.key) add("${slot.caption} 连接密钥已变更")
    }
    add(if (old.gameHost == next.gameHost) "8111 地址保持不变" else "8111 地址将更新")
    if (old.nickname != next.nickname) add("本人昵称将更新")
    if (old.squad != next.squad) add("队友名单将更新")
    if (old.mapSource != next.mapSource || old.fullMap != next.fullMap || old.fixedCrop != next.fixedCrop) add("地图绘制与固定视角将更新")
    if (old.effects != next.effects) add("数据链图层与图标将更新")
    if (old.display != next.display) add("8111 显示与跟随偏好将更新")
    if (old.linkFollow != next.linkFollow) add("数据链跟随本人、暂停时间或倍率将更新")
    if (old.info.players != next.info.players) add("玩家显示字段将更新")
    if (old.info.rockets != next.info.rockets) add("火箭弹显示与筛选将更新")
    if (old.info.bombs != next.info.bombs) add("炸弹显示与筛选将更新")
    if (old.info.aimWarning != next.info.aimWarning) add("瞄准告警将更新")
    if (old.info.missileWarning != next.info.missileWarning) add("导弹告警将更新")
    if (old.info.copy(aimWarning = next.info.aimWarning, missileWarning = next.info.missileWarning, players = next.info.players, rockets = next.info.rockets, bombs = next.info.bombs) != next.info) add("快捷区与探测圈偏好将更新")
    if (old.light != next.light || old.followSystemTheme != next.followSystemTheme) add("主题将更新")
    if (old.orientation != next.orientation) add("屏幕方向将更新")
    if (old.keepAwake != next.keepAwake) add("屏幕常亮将更新")
    if (old.mapUpdateUrl != next.mapUpdateUrl) add("地图更新地址将更新")
    if (old == next) add("配置与当前设置一致")
}

fun Preferences.reset(section: SettingsSection): Preferences {
    val d = Preferences()
    return when (section) {
        SettingsSection.CONNECTION -> copy(gameHost = d.gameHost, link = null, frpLink = null)
        SettingsSection.IDENTITY -> copy(nickname = d.nickname, squad = d.squad)
        SettingsSection.MAP -> copy(mapSource = d.mapSource, fullMap = d.fullMap, fixedCrop = d.fixedCrop,
            effects = d.effects, display = d.display, linkFollow = d.linkFollow)
        SettingsSection.PLAYER_FIELDS -> copy(info = info.copy(players = d.info.players))
        SettingsSection.ROCKET_FIELDS -> copy(info = info.copy(rockets = info.rockets.copy(fields = d.info.rockets.fields)))
        SettingsSection.BOMB_FIELDS -> copy(info = info.copy(bombs = info.bombs.copy(fields = d.info.bombs.fields)))
        SettingsSection.AMMO_FILTERS -> copy(info = info.copy(
            rockets = d.info.rockets.copy(draw = info.rockets.draw, fields = info.rockets.fields, iconSize = info.rockets.iconSize),
            bombs = d.info.bombs.copy(draw = info.bombs.draw, fields = info.bombs.fields, iconSize = info.bombs.iconSize)))
        SettingsSection.APPLICATION -> copy(light = d.light, followSystemTheme = d.followSystemTheme,
            orientation = d.orientation, keepAwake = d.keepAwake, mapUpdateUrl = d.mapUpdateUrl)
        SettingsSection.QUICK_AND_CIRCLE -> copy(info = info.copy(circleEnabled = d.info.circleEnabled,
            radiusPercent = d.info.radiusPercent, hold = d.info.hold, priority = d.info.priority, collapsed = d.info.collapsed))
        SettingsSection.ALL -> d
    }
}
