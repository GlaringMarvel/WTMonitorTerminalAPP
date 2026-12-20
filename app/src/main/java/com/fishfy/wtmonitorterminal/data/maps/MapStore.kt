package com.fishfy.wtmonitorterminal.data.maps

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.storage.StorageManager
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** 在后台线程调用。每个版本的底图和坐标索引一起切换。 */
class MapStore(context: Context) {
    internal val root = context.noBackupFilesDir.resolve("map-library")
    private val current = root.resolve("current")
    private val assets = context.assets
    private val storage = context.getSystemService(StorageManager::class.java)
    private val downloads = MapDownloads()
    private val bundled by lazy {
        assets.open(MAP_INDEX).bufferedReader().use { readMapIndex(it.readText()) }
    }

    private fun activeDir(): File? = if (current.exists()) {
        root.resolve(UUID.fromString(current.readText()).toString())
    } else null

    private fun storedIndex(dir: File?): List<MapArea>? = try {
        dir?.resolve(MAP_INDEX)?.takeIf { it.isFile }?.let { readInstalledIndex(it) }
    } catch (_: IllegalArgumentException) {
        null // 仅已安装的无效索引可回退；新包显式提供的索引必须通过校验。
    } catch (_: IOException) {
        null
    }

    fun index(): List<MapArea> = storedIndex(activeDir()) ?: bundled
    fun maps(): File? = activeDir()?.resolve("maps")

    private fun version(dir: File?, name: String): Long? {
        val file = dir?.resolve(name)?.takeIf { it.isFile } ?: return null
        return checkNotNull(file.readText().toLongOrNull()?.takeIf { it > 0 }) { "地图库版本记录无效" }
    }

    fun resourceVersion(): Long? = version(activeDir(), "resource-version")

    private fun checkVersion(old: File?, proposed: Long?): Long? {
        val floor = version(old, "version-floor") ?: version(old, "resource-version")
        require(proposed == null || floor == null || proposed >= floor) { "地图资源版本低于已安装版本，不支持降级" }
        return proposed ?: floor
    }

    fun checkUpdate(url: String, checkCancelled: () -> Unit = {}): MapUpdatePlan {
        checkCancelled()
        val old = activeDir()
        val manifest = downloads.manifest(url, checkCancelled)
        checkVersion(old, manifest.resourceVersion)
        return manifest.plan(old, checkCancelled)
    }

    fun cancelUpdate() = downloads.cancel()

    fun prepareUpdate(plan: MapUpdatePlan, checkCancelled: () -> Unit = {}): Pending =
        prepareStage(checkCancelled) { old, stage ->
            check(old == plan.original) { "地图库已变化，请重新检查更新" }
            checkVersion(old, plan.resourceVersion)
            val bytes = plan.manifest.files.sumOf { it.size }
            require(availableBytes(root) >= bytes) { "地图存储空间不足" }
            downloads.stage(plan, stage, checkCancelled)
            val indexFile = stage.resolve(MAP_INDEX)
            val supplied = if (indexFile.isFile) readInstalledIndex(indexFile) else null
            val active = if (supplied == null) storedIndex(old) else null
            val source = when {
                supplied != null -> MapIndexSource.ZIP
                active != null -> MapIndexSource.ACTIVE
                else -> MapIndexSource.BUNDLED
            }
            MapZipPreview("maps", plan.manifest.scenes, supplied ?: active ?: bundled, source, bytes, plan.resourceVersion)
        }

    internal fun availableBytes(path: File): Long = try {
        storage.getAllocatableBytes(storage.getUuidForPath(path))
    } catch (_: Exception) {
        usableBytes(path)
    }

    /** 仅在控制器初始化、尚无导入任务时清理进程上次退出留下的未启用版本。 */
    fun discardUncommitted() {
        val active = activeDir()
        root.listFiles()?.filter { it.isDirectory && it != active }?.forEach { it.deleteRecursively() }
    }

    fun prepare(file: File, checkCancelled: () -> Unit = {}): Pending =
        prepareStage(checkCancelled) { old, stage ->
            readMapZip(file, bundled, storedIndex(old), stage, availableBytes(root), checkCancelled)
        }

    private fun prepareStage(
        checkCancelled: () -> Unit,
        populate: (old: File?, stage: File) -> MapZipPreview
    ): Pending {
        checkCancelled()
        val old = activeDir()
        check(root.isDirectory || root.mkdirs()) { "无法创建地图库" }
        val stage = root.resolve(UUID.randomUUID().toString())
        val maps = stage.resolve("maps")
        check(maps.mkdirs()) { "无法创建暂存目录" }
        try {
            val preview = populate(old, stage)
            val floor = checkVersion(old, preview.resourceVersion)
            for (scene in preview.scenes) {
                checkCancelled()
                validateScene(maps.resolve(scene.scene), scene.hasThumbnail)
            }
            val incoming = preview.scenes.mapTo(mutableSetOf()) { it.scene }
            val existing = old?.resolve("maps")?.listFiles()?.filter { it.isDirectory }.orEmpty()
            val keep = existing.filter { it.name !in incoming }
            val retainedBytes = keep.sumOf { dir -> dir.walk().sumOf { it.length() } }
            require(availableBytes(root) >= retainedBytes) { "地图存储空间不足" }
            for (dir in keep) {
                checkCancelled()
                copyMapDirectory(dir, maps.resolve(dir.name), checkCancelled)
            }
            if (preview.indexSource == MapIndexSource.ACTIVE) {
                checkNotNull(old).resolve(MAP_INDEX).copyTo(stage.resolve(MAP_INDEX))
            }
            // 正式发布检查启用后的外部索引（含沿用的索引），不要求装齐 APK 的基线目录。
            if (preview.resourceVersion != null && preview.indexSource != MapIndexSource.BUNDLED) {
                for (area in preview.index) {
                    checkCancelled()
                    if (area.scene in incoming) continue
                    val dir = maps.resolve(area.scene)
                    require(dir.resolve("base.png").isFile && dir.resolve("meta.json").isFile) {
                        "正式地图索引引用了未安装的场景：${area.scene}"
                    }
                    validateScene(dir, dir.resolve("thumb.png").isFile)
                }
            }
            val replaced = existing.size - keep.size
            // 发布版本与最低允许版本均随活动目录原子切换；无版本覆盖不能清除降级保护。
            val activeVersion = preview.resourceVersion ?: if (replaced == 0 && preview.indexSource != MapIndexSource.ZIP)
                version(old, "resource-version") else null
            activeVersion?.let { stage.resolve("resource-version").writeText(it.toString()) }
            floor?.let { stage.resolve("version-floor").writeText(it.toString()) }
            checkCancelled()
            return Pending(stage, old, preview, replaced)
        } catch (failure: Exception) {
            stage.deleteRecursively()
            throw failure
        }
    }

    /** 调用方用 use 管理暂存目录。未确认就关闭即取消。 */
    inner class Pending internal constructor(
        private val stage: File,
        private val old: File?,
        val preview: MapZipPreview,
        val replaced: Int
    ) : Closeable {
        val added = preview.scenes.size - replaced
        private var committed = false

        fun commit() {
            check(!committed && old == activeDir()) { "地图库已变化，请重新导入" }
            val pointer = stage.resolve("current")
            pointer.writeText(stage.name)
            Files.move(pointer.toPath(), current.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            committed = true
            old?.deleteRecursively()
        }

        override fun close() {
            if (!committed) stage.deleteRecursively()
        }
    }
}

@SuppressLint("UsableSpace")
private fun usableBytes(path: File) = path.usableSpace

private fun readInstalledIndex(file: File): List<MapArea> {
    require(file.length() in 1..MAX_MAP_JSON) { "地图索引大小无效" }
    return readMapIndexBytes(file.readBytes())
}

private fun copyMapDirectory(source: File, target: File, checkCancelled: () -> Unit) {
    checkCancelled()
    check(target.mkdir()) { "无法创建地图目录：${source.name}" }
    for (child in source.listFiles().orEmpty()) {
        checkCancelled()
        if (child.isDirectory) {
            copyMapDirectory(child, target.resolve(child.name), checkCancelled)
        } else {
            child.inputStream().use { input ->
                target.resolve(child.name).outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        checkCancelled()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
            }
        }
    }
}

private fun validateScene(target: File, hasThumbnail: Boolean) {
    val source = target.name
    val meta = target.resolve("meta.json")
    try {
        require(meta.length() in 1..MAX_MAP_JSON)
        mapJson(meta.readBytes().decodeToString(throwOnInvalidSequence = true))
    } catch (e: Exception) {
        throw IllegalArgumentException("地图元数据无效：$source/meta.json", e)
    }
    val base = target.resolve("base.png").decodeMapImage()
    try {
        if (hasThumbnail) {
            target.resolve("thumb.png").decodeMapImage().recycle()
        } else {
            val scale = 132.0 / maxOf(base.width, base.height)
            val thumb = Bitmap.createScaledBitmap(base, (base.width * scale).toInt().coerceAtLeast(1),
                (base.height * scale).toInt().coerceAtLeast(1), true)
            target.resolve("thumb.png").outputStream().use {
                check(thumb.compress(Bitmap.CompressFormat.PNG, 100, it)) { "无法生成缩略图：$source" }
            }
            if (thumb !== base) thumb.recycle()
        }
    } finally {
        base.recycle()
    }
}

// 依据内容识别 JPEG 和 PNG，保留原文件。导入校验只需逐张采样解码。
internal fun File.decodeMapImage(maxSide: Int = 1024): Bitmap = try {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(this)) { decoder, info, _ ->
        require(info.mimeType == "image/jpeg" || info.mimeType == "image/png") {
            "不支持的图片格式：${parentFile?.name}/$name"
        }
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val side = maxOf(info.size.width, info.size.height)
        if (side > maxSide) decoder.setTargetSize(
            (info.size.width.toLong() * maxSide / side).toInt().coerceAtLeast(1),
            (info.size.height.toLong() * maxSide / side).toInt().coerceAtLeast(1)
        )
    }
} catch (e: IOException) {
    throw IllegalArgumentException("无法解码地图图片：${parentFile?.name}/$name", e)
}
