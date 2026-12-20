package com.fishfy.wtmonitorterminal.data.maps

import com.fishfy.wtmonitorterminal.settings.validateMapJson
import org.json.JSONException
import org.json.JSONObject
import java.nio.charset.CharacterCodingException

data class MapArea(
    val name: String,
    val scene: String,
    val air: Boolean,
    val left: Double,
    val bottom: Double,
    val width: Double,
    val height: Double,
    val pairedScene: String? = null
)

internal fun mapJson(source: String): JSONObject = try {
    validateMapJson(source)
    JSONObject(source.removePrefix("\uFEFF"))
} catch (_: JSONException) {
    throw IllegalArgumentException("地图 JSON 无效")
}

internal fun readMapIndexBytes(bytes: ByteArray): List<MapArea> {
    val text = try { bytes.decodeToString(throwOnInvalidSequence = true) } catch (_: CharacterCodingException) {
        throw IllegalArgumentException("地图索引编码无效")
    }
    return readMapIndex(text).also { require(it.isNotEmpty()) { "地图索引没有有效场景" } }
}

fun readMapIndex(source: String): List<MapArea> = try {
    parseMapIndex(source)
} catch (_: JSONException) {
    throw IllegalArgumentException("地图索引结构无效")
}

private fun parseMapIndex(source: String): List<MapArea> = buildList {
    val json = mapJson(source)
    require(json.opt("version") == 1) { "不支持的地图索引格式" }
    val seen = mutableSetOf<String>()
    fun sceneOf(area: JSONObject): String? {
        require(area.has("scene")) { "地图索引缺少场景名称" }
        if (area.isNull("scene")) return null
        val scene = (area.get("scene") as? String)?.trim() ?: throw IllegalArgumentException("场景名称无效")
        if (scene.isEmpty()) return null
        require(validMapName(scene)) { "场景名称无效" }
        return scene
    }
    fun append(label: String, area: JSONObject, air: Boolean, other: JSONObject? = null) {
        val scene = sceneOf(area) ?: return
        fun number(key: String) = (area.get(key) as? Number)?.toDouble()
            ?: throw IllegalArgumentException("地图坐标无效：$scene")
        val left = number("x_min")
        val bottom = number("y_min")
        val width = number("width")
        val height = number("height")
        require(listOf(left, bottom, width, height).all { it.isFinite() } && width > 0 && height > 0 &&
            (left + width).isFinite() && (bottom + height).isFinite() &&
            left + width > left && bottom + height > bottom && seen.add(scene)) { "地图坐标无效或场景重复：$scene" }
        add(MapArea(label.ifBlank { scene }, scene, air, left, bottom, width, height, other?.let(::sceneOf)))
    }
    val pairs = json.getJSONArray("pairs")
    repeat(pairs.length()) { i ->
        val pair = pairs.getJSONObject(i)
        val ground = pair.getJSONObject("ground")
        val air = pair.getJSONObject("air")
        append(pair.optString("label"), ground, false, air)
        append(pair.optString("label"), air, true, ground)
    }
    val singles = json.getJSONArray("singles")
    repeat(singles.length()) { i ->
        val area = singles.getJSONObject(i)
        require(!area.has("side") || area.optString("side") in listOf("ground", "air") || sceneOf(area) == null) { "地图类型无效" }
        append(area.optString("label"), area, area.optString("side") == "air")
    }
}
