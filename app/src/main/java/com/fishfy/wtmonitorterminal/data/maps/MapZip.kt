package com.fishfy.wtmonitorterminal.data.maps

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.security.MessageDigest
import java.util.zip.ZipInputStream

enum class MapIndexSource { ZIP, ACTIVE, BUNDLED }

data class MapZipScene(val scene: String, val hasThumbnail: Boolean)

data class MapZipPreview(
    val root: String,
    val scenes: List<MapZipScene>,
    val index: List<MapArea>,
    val indexSource: MapIndexSource,
    val expandedBytes: Long,
    val resourceVersion: Long? = null
)

// 部分 Android 版本的 ZipFile 在构造或按名称回查时会把混合编码的目录解错。
// 直接按本地文件头逐项读。UTF-8 标志优先，其余按制包环境的 GBK 解释。
fun inspectMapZip(
    file: File,
    bundledIndex: List<MapArea>,
    activeIndex: List<MapArea>? = null
) = readMapZip(file, bundledIndex, activeIndex)

internal fun readMapZip(
    file: File,
    bundledIndex: List<MapArea>,
    activeIndex: List<MapArea>?,
    stage: File? = null,
    availableBytes: Long = Long.MAX_VALUE,
    checkCancelled: () -> Unit = {}
): MapZipPreview {
    val count = centralDirectoryCount(file)
    val files = mutableSetOf<String>()
    val scenes = mutableMapOf<String, MutableSet<String>>()
    val extras = mutableSetOf<String>()
    val contents = mutableMapOf<String, Pair<Long, String>>()
    var manifest: MapManifest? = null
    var root: String? = null
    var supplied: List<MapArea>? = null
    var expanded = 0L
    var entries = 0
    val buffer = ByteArray(64 * 1024)
    ZipInputStream(file.inputStream().buffered(65536), Charset.forName("GBK")).use { zip ->
        while (true) {
            checkCancelled()
            val entry = zip.nextEntry ?: break
            entries++
            val path = entry.name.removeSuffix("/")
            val parts = path.split('/')
            require('\\' !in path && ':' !in path && '\u0000' !in path && '\uFFFD' !in path &&
                parts.none { it.isBlank() || it == "." || it == ".." }
            ) { "地图包路径无效" }
            val name = parts.last()
            val extra = if (!entry.isDirectory && (name == MAP_INDEX || name == MAP_MANIFEST))
                ByteArrayOutputStream() else null
            var target: File? = null
            var logicalPath: String? = null
            var limit = 0L
            if (!entry.isDirectory) {
                require(files.add(path)) { "地图包路径重复：$path" }
                if (extra != null) {
                    extras.add(parts.dropLast(1).joinToString("/"))
                    limit = MAX_MAP_JSON
                    if (name == MAP_INDEX) {
                        require(supplied == null) { "地图包有重复索引" }
                        logicalPath = MAP_INDEX
                    } else require(manifest == null) { "地图包有重复清单" }
                } else {
                    val dirs = parts.dropLast(2)
                    require(dirs.lastOrNull() == "maps" && (dirs.size <= 2 ||
                        (dirs.size == 3 && dirs[1] == "data"))) { "地图目录应为 maps 或 data/maps" }
                    val parent = dirs.joinToString("/")
                    require(root == null || root == parent) { "地图根目录不唯一" }
                    root = parent
                    val scene = parts[parts.lastIndex - 1]
                    require(validMapName(scene)) { "地图场景目录无效" }
                    limit = mapFileLimit(name)
                    logicalPath = "maps/$scene/$name"
                    val names = scenes.getOrPut(scene) { mutableSetOf() }
                    if (stage != null) {
                        val dir = stage.resolve("maps").resolve(scene)
                        if (names.isEmpty()) check(dir.mkdir()) { "无法创建地图目录：$scene" }
                        target = dir.resolve(name)
                    }
                    names.add(name)
                }
            }
            var size = 0L
            val digest = logicalPath?.let { MessageDigest.getInstance("SHA-256") }
            // 读至条目末尾让 ZipInputStream 完成 CRC 校验，不信任文件头声明的长度。
            (extra ?: target?.outputStream()).use { output ->
                while (true) {
                    checkCancelled()
                    val n = zip.read(buffer)
                    if (n < 0) break
                    size += n
                    expanded += n
                    require(size <= limit && expanded <= MAX_EXPANDED) { "地图包文件过大：$path" }
                    require(expanded <= availableBytes) { "地图存储空间不足" }
                    digest?.update(buffer, 0, n)
                    output?.write(buffer, 0, n)
                }
            }
            require(entry.isDirectory || size > 0) { "文件为空：$path" }
            if (logicalPath != null) contents[logicalPath] = size to checkNotNull(digest).digest().toHexString()
            if (extra != null && name == MAP_MANIFEST) {
                manifest = readMapManifest(extra.toByteArray())
            } else if (extra != null) {
                val bytes = extra.toByteArray()
                supplied = readMapIndexBytes(bytes)
                stage?.resolve(MAP_INDEX)?.writeBytes(bytes)
            }
        }
    }
    require(entries == count) { "地图包目录不完整" }
    manifest?.let { release ->
        require(release.files.size == contents.size) { "地图包与清单的文件数量不符" }
        for (item in release.files) {
            require(contents[item.path] == (item.size to item.sha256)) { "清单文件缺失、大小或摘要不符：${item.path}" }
        }
    }
    // 完整发布可只送新版索引；其引用须由 MapStore 在合并本地地图后逐一检查。
    val base = root ?: if (manifest != null && supplied != null) {
        require(extras.size == 1) { "索引或清单位置错误" }
        val folder = extras.single()
        require(folder.isEmpty() || folder.count { it == '/' } <= 1) { "索引或清单位置错误" }
        when {
            folder.isEmpty() -> "maps"
            folder == "maps" || folder.endsWith("/maps") -> folder
            else -> "$folder/maps"
        }
    } else throw IllegalArgumentException("地图包没有底图")
    val wrapper = base.split('/').dropLast(if (base.endsWith("/data/maps") || base == "data/maps") 2 else 1).joinToString("/")
    require(extras.all { it.isEmpty() || it == wrapper || it == base }) { "索引或清单位置错误" }
    val maps = scenes.map { (scene, names) ->
        require("base.png" in names && "meta.json" in names) { "底图或元数据缺失：$scene" }
        MapZipScene(scene, "thumb.png" in names)
    }
    val source = when {
        supplied != null -> MapIndexSource.ZIP
        activeIndex != null -> MapIndexSource.ACTIVE
        else -> MapIndexSource.BUNDLED
    }
    return MapZipPreview(base, maps, supplied ?: activeIndex ?: bundledIndex, source, expanded, manifest?.resourceVersion)
}

// 顺序读到 EOF 不代表包完整，核对 ZIP 尾记录，避免把截断的包当作增量包。
private fun centralDirectoryCount(file: File): Int = RandomAccessFile(file, "r").use { input ->
    val tail = ByteArray(minOf(file.length(), 65535L + 22).toInt())
    input.seek(file.length() - tail.size)
    input.readFully(tail)
    fun u16(pos: Int) = (tail[pos].toInt() and 255) or ((tail[pos + 1].toInt() and 255) shl 8)
    for (i in tail.size - 22 downTo 0) {
        if (u16(i) == 0x4b50 && u16(i + 2) == 0x0605 && i + 22 + u16(i + 20) == tail.size) {
            return@use u16(i + 10)
        }
    }
    throw IllegalArgumentException("ZIP 目录损坏或文件不完整")
}
