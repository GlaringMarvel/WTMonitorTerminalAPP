package com.fishfy.wtmonitorterminal.data.maps

import com.fishfy.wtmonitorterminal.settings.isMapUpdateUrl
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference

/** 固定本次确认的清单与本地快照，不在确认时重新取清单或扩大下载范围。 */
class MapUpdatePlan internal constructor(
    internal val original: File?,
    internal val manifest: MapManifest,
    internal val changed: Set<String>
) {
    val resourceVersion = manifest.resourceVersion
    val changedCount = changed.size
    val downloadBytes = manifest.files.sumOf { if (it.path in changed) it.size else 0L }
}

internal class MapDownloads {
    private val active = AtomicReference<HttpURLConnection?>(null)

    fun cancel() {
        active.get()?.disconnect()
    }

    fun manifest(url: String, checkCancelled: () -> Unit): MapManifest {
        require(isMapUpdateUrl(url)) { "地图清单地址无效" }
        val address = URI(url)
        val bytes = ByteArrayOutputStream()
        request(address, null, checkCancelled) { input, declared ->
            input.transferMapFile(bytes, declared ?: MAX_MAP_JSON, checkCancelled, exact = declared != null)
        }
        checkCancelled()
        return readMapManifest(bytes.toByteArray(), address)
    }

    fun stage(plan: MapUpdatePlan, stage: File, checkCancelled: () -> Unit) {
        for (item in plan.manifest.files) {
            checkCancelled()
            val target = stage.resolve(item.path)
            val parent = checkNotNull(target.parentFile)
            check(parent.isDirectory || parent.mkdir()) { "无法创建地图目录" }
            require(!target.exists()) { "地图文件路径冲突" }
            target.outputStream().use { output ->
                fun copy(input: InputStream) {
                    require(input.transferMapFile(output, item.size, checkCancelled) == item.sha256) {
                        "地图文件摘要不符：${item.path}"
                    }
                }
                if (item.path in plan.changed) {
                    request(checkNotNull(item.url), item.size, checkCancelled) { input, _ -> copy(input) }
                } else {
                    // 重新核验复制的内容；若检查后发生变化，须重新检查，不能暗中补下载。
                    checkNotNull(plan.original).resolve(item.path).inputStream().use(::copy)
                }
            }
        }
    }

    private fun request(
        address: URI, expected: Long?, checkCancelled: () -> Unit, read: (InputStream, Long?) -> Unit
    ) {
        checkCancelled()
        val connection = URI(address.toASCIIString()).toURL().openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        connection.setRequestProperty("Accept-Encoding", "identity")
        check(active.compareAndSet(null, connection)) { "已有地图下载任务" }
        try {
            checkCancelled()
            val status = connection.responseCode
            check(status == HttpURLConnection.HTTP_OK) { "地图请求失败（HTTP $status）" }
            val headers = connection.headerFields
            fun values(name: String) = headers.entries.filter { it.key.equals(name, ignoreCase = true) }.flatMap { it.value }
            require(values("Content-Encoding").all { it.equals("identity", true) } &&
                values("Transfer-Encoding").all { it.equals("chunked", true) }) { "不支持压缩的地图响应" }
            val lengths = values("Content-Length")
            val length = lengths.singleOrNull()?.toLongOrNull()
            if (lengths.isNotEmpty()) {
                require(length != null && length in 1..(expected ?: MAX_MAP_JSON) &&
                    (expected == null || length == expected)) { "地图响应大小不符" }
            }
            checkCancelled()
            connection.inputStream.use { read(it, length) }
        } finally {
            active.compareAndSet(connection, null)
            connection.disconnect()
        }
    }
}

internal fun MapManifest.plan(original: File?, checkCancelled: () -> Unit): MapUpdatePlan {
    val changes = mutableSetOf<String>()
    for (item in files) {
        checkCancelled()
        val local = original?.resolve(item.path)
        if (local == null || !local.isFile || local.length() != item.size ||
            local.inputStream().use { it.transferMapFile(null, item.size, checkCancelled) } != item.sha256) {
            changes.add(item.path)
        }
    }
    checkCancelled()
    return MapUpdatePlan(original, this, changes)
}

private fun InputStream.transferMapFile(
    output: OutputStream?, limit: Long, checkCancelled: () -> Unit, exact: Boolean = true
): String {
    val buffer = ByteArray(minOf(64 * 1024L, limit).toInt())
    val digest = MessageDigest.getInstance("SHA-256")
    var total = 0L
    while (true) {
        checkCancelled()
        val count = read(buffer)
        if (count < 0) break
        total += count
        require(total <= limit) { "地图文件超出大小限制" }
        digest.update(buffer, 0, count)
        output?.write(buffer, 0, count)
    }
    require(!exact || total == limit) { "地图文件大小不符" }
    return digest.digest().toHexString()
}
