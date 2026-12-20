package com.fishfy.wtmonitorterminal.data.maps

import com.fishfy.wtmonitorterminal.BuildConfig
import com.fishfy.wtmonitorterminal.settings.isMapUpdateUrl
import org.json.JSONObject
import java.net.URI

internal const val MAP_INDEX = "dma_map_config.json"
internal const val MAP_MANIFEST = "manifest.json"
internal const val MAX_EXPANDED = 1024L * 1024 * 1024
internal const val MAX_MAP_JSON = 2L * 1024 * 1024

internal fun mapFileLimit(name: String): Long = when (name) {
    "base.png" -> 64L * 1024 * 1024
    "thumb.png" -> 8L * 1024 * 1024
    "meta.json" -> MAX_MAP_JSON
    else -> throw IllegalArgumentException("未知地图文件")
}

internal fun validMapName(name: String) = name.isNotBlank() && name == name.trim() &&
    !name.endsWith('.') && name.none { it.isISOControl() || it in "/\\:\uFFFD" } &&
    name.toByteArray().size <= 255

internal class MapResource(val path: String, val size: Long, val sha256: String, val url: URI?)

internal class MapManifest(
    val resourceVersion: Long,
    val files: List<MapResource>,
    val scenes: List<MapZipScene>
)

private val sha256Pattern = Regex("[0-9a-fA-F]{64}")

private fun JSONObject.positiveNumber(key: String): Long {
    val value = opt(key)
    require(value is Int || value is Long) { "地图清单 $key 必须是正整数" }
    return (value as Number).toLong().also { require(it > 0) { "地图清单 $key 必须是正整数" } }
}

private fun JSONObject.text(key: String): String =
    (opt(key) as? String)?.takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("地图清单 $key 无效")

// 只允许清单指定站点的资源。URI 仅用于请求，绝不用于拼接本地文件名。
private fun downloadUrl(base: URI, value: String): URI {
    require(value.length <= 4096) { "地图文件下载地址过长" }
    val url = try { base.resolve(value) } catch (_: IllegalArgumentException) {
        throw IllegalArgumentException("地图文件下载地址无效")
    }
    fun URI.effectivePort() = if (port != -1) port else if (scheme.equals("https", true)) 443 else 80
    require(isMapUpdateUrl(url.toString()) && base.scheme.equals(url.scheme, true) &&
        base.host.equals(url.host, true) && base.effectivePort() == url.effectivePort()) {
        "地图文件须使用与清单同源的 HTTP(S) 地址"
    }
    return url
}

/** ZIP 的 url 不参与读取。两种入口统一成 maps/<场景>/<文件>，同一场景不能重复覆盖。 */
internal fun readMapManifest(bytes: ByteArray, base: URI? = null): MapManifest {
    require(base == null || isMapUpdateUrl(base.toString())) { "地图清单地址无效" }
    require(bytes.size.toLong() <= MAX_MAP_JSON) { "地图清单过大" }
    val json = try {
        mapJson(bytes.decodeToString(throwOnInvalidSequence = true))
    } catch (_: Exception) {
        throw IllegalArgumentException("地图清单 JSON 无效")
    }
    require(json.positiveNumber("formatVersion") == 1L) { "不支持的地图清单格式" }
    val version = json.positiveNumber("resourceVersion")
    require(json.positiveNumber("minAppVersion") <= BuildConfig.VERSION_CODE) { "请先升级应用再更新地图" }
    val entries = requireNotNull(json.optJSONArray("files")) { "地图清单缺少 files" }
    require(entries.length() in 1..8192) { "地图清单文件数量无效" }
    val paths = mutableSetOf<String>()
    val scenes = mutableMapOf<String, MutableSet<String>>()
    var total = 0L
    val files = List(entries.length()) { i ->
        val entry = requireNotNull(entries.optJSONObject(i)) { "地图清单文件项无效" }
        val raw = entry.text("path")
        val path = if (raw.startsWith("data/maps/")) raw.removePrefix("data/") else raw
        require(paths.add(path)) { "地图清单路径重复" }
        val limit = if (path == MAP_INDEX) MAX_MAP_JSON else {
            val parts = path.split('/')
            require(parts.size == 3 && parts[0] == "maps" && validMapName(parts[1])) { "地图清单路径无效" }
            scenes.getOrPut(parts[1]) { mutableSetOf() }.add(parts[2])
            mapFileLimit(parts[2])
        }
        val size = entry.positiveNumber("size")
        require(size <= limit) { "地图文件过大：$path" }
        total += size
        require(total <= MAX_EXPANDED) { "地图清单文件总量过大" }
        val hash = entry.text("sha256")
        require(sha256Pattern.matches(hash)) { "地图文件摘要无效：$path" }
        MapResource(path, size, hash.lowercase(), base?.let { downloadUrl(it, entry.text("url")) })
    }
    val maps = scenes.map { (scene, names) ->
        require("base.png" in names && "meta.json" in names) { "清单缺少底图或元数据：$scene" }
        MapZipScene(scene, "thumb.png" in names)
    }
    return MapManifest(version, files, maps)
}
