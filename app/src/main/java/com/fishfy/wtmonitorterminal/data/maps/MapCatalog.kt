package com.fishfy.wtmonitorterminal.data.maps

import org.json.JSONObject
import java.io.File

enum class MapKind(val title: String) { GROUND("地面"), AIR("空战"), NAVAL("海战"), OTHER("其他") }

data class LibraryMap(
    val scene: String,
    val title: String,
    val kind: MapKind,
    val area: MapArea?,
    val directory: File?,
    val aliases: List<String>,
    val layouts: List<PublicLayout> = emptyList()
) {
    fun matches(query: String) = title.contains(query, true) || scene.contains(query, true) ||
        aliases.any { it.contains(query, true) }
}

// 浏览和手选保留完整目录。自动识别与配对只用本次生效索引和已安装目录的交集。
internal fun MapLibraryState.recognitionCandidates(): Map<String, LibraryMap> {
    val index = areas.associateBy { it.scene }
    return catalog.filter { map ->
        map.directory?.name == map.scene && map.area != null && map.area == index[map.scene]
    }.associateBy { it.scene }
}

// 已安装的实际目录才可打开。索引独有的条目保留供查询，排在已安装地图后面。
internal fun mapCatalog(root: File?, areas: List<MapArea>): List<LibraryMap> {
    val installed = root?.listFiles().orEmpty().filter { it.isDirectory && it.resolve("base.png").isFile }
        .associateBy { it.name }
    val index = areas.associateBy { it.scene }
    return (index.keys + installed.keys.sorted()).map { scene ->
        val dir = installed[scene]
        val area = index[scene]
        val meta = dir?.let {
            runCatching { JSONObject(it.resolve("meta.json").readText().removePrefix("\uFEFF")) }.getOrNull()
        } ?: JSONObject()
        val kind = when (area?.air) {
            true -> MapKind.AIR
            false -> MapKind.GROUND
            null -> when (meta.optJSONArray("kinds")?.optString(0) ?: meta.optString("kind")) {
                "air" -> MapKind.AIR
                "ground" -> MapKind.GROUND
                "naval" -> MapKind.NAVAL
                else -> MapKind.OTHER
            }
        }
        val aliases = buildList {
            for (key in listOf("name", "name_en", "english_name", "alias", "public_level", "public_image")) {
                meta.optString(key).takeIf { it.isNotBlank() }?.let { add(it) }
            }
            meta.optJSONArray("aliases")?.let { names ->
                repeat(names.length()) { add(names.optString(it)) }
            }
        }
        val layouts = readPublicLayouts(meta)
        val title = area?.name ?: meta.optString("name").ifBlank { scene }
        LibraryMap(scene, title, kind, area, dir, aliases, layouts)
    }.sortedBy { it.directory == null }
}
