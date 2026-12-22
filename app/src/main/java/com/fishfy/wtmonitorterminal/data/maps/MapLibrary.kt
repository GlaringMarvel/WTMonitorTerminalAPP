package com.fishfy.wtmonitorterminal.data.maps

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipException
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicBoolean

enum class MapImportPhase {
    IDLE, PICKING, READING, PREPARING, CONFIRMING, CHECKING, UPDATE_READY, DOWNLOADING, COMMITTING, CANCELLING
}

data class MapUpdatePreview(val resourceVersion: Long, val changedCount: Int, val downloadBytes: Long)

data class MapImportPreview(
    val mapCount: Int,
    val added: Int,
    val replaced: Int,
    val indexCount: Int,
    val indexSource: MapIndexSource,
    val missingCoordinates: Int,
    val generatedThumbnails: Int,
    val resourceVersion: Long? = null
)

data class MapLibraryState(
    val loading: Boolean = true,
    val areas: List<MapArea> = emptyList(),
    val catalog: List<LibraryMap> = emptyList(),
    val phase: MapImportPhase = MapImportPhase.IDLE,
    val preview: MapImportPreview? = null,
    val message: String? = null,
    val error: String? = null,
    val resourceVersion: Long? = null,
    val update: MapUpdatePreview? = null,
    internal val isCurrent: () -> Boolean = { true }
) {
    val mapCount get() = catalog.count { it.directory != null }
    val busy get() = phase != MapImportPhase.IDLE
    val versionLabel get() = when {
        loading -> "读取资源版本中"
        resourceVersion != null -> "当前资源版本 $resourceVersion"
        mapCount > 0 -> "本地地图包 · 无发布版本"
        else -> "仅有内置坐标索引"
    }
}

/** Serialize access to the active pointer and coordinate cleanup across ViewModel recreation. */
private object MapLibraryProcessState {
    val storageLock = Any()
    @Volatile var initializedStorage: String? = null
    @Volatile var commitCompletion: CompletableDeferred<Unit>? = null
    val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
}

/** 由 TerminalModel 持有。入口方法在主线程调用，文件操作全部在 IO 线程执行。 */
class MapLibrary(context: Context, private val scope: CoroutineScope) {
    private val store = MapStore(context.applicationContext)
    private val resolver = context.applicationContext.contentResolver
    private val temporaryDir = context.cacheDir.resolve("map-import")
    private val current = MutableStateFlow(MapLibraryState())
    private val sourceStream = AtomicReference<InputStream?>(null)
    private val closing = AtomicBoolean(false)
    val state = current.asStateFlow()
    private var operation: Job? = null
    private var pending: MapStore.Pending? = null
    private var updatePlan: MapUpdatePlan? = null
    private var disconnect: Job? = null

    init {
        scope.launch {
            try {
                // A confirmed commit may outlive its ViewModel. Observe its final pointer before showing a snapshot.
                MapLibraryProcessState.commitCompletion?.await()
                val loaded = withContext(Dispatchers.IO) {
                    synchronized(MapLibraryProcessState.storageLock) {
                        val storage = store.root.canonicalPath + "|" + temporaryDir.canonicalPath
                        if (MapLibraryProcessState.initializedStorage != storage) {
                            // Only the first library instance of this process removes leftovers from a prior process.
                            store.discardUncommitted()
                            temporaryDir.deleteRecursively()
                            MapLibraryProcessState.initializedStorage = storage
                        }
                        snapshot()
                    }
                }
                current.value = loaded
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                current.update { it.copy(loading = false, error = "地图库读取失败，请重新打开应用重试") }
            }
        }
    }

    private fun snapshot(): MapLibraryState {
        val areas = store.index()
        val catalog = mapCatalog(store.maps(), areas)
        // A matching job can finish before the main-thread collector sees COMMITTING
        // or the replacement catalog. Check the publisher's current state as well.
        return MapLibraryState(loading = false, areas = areas, catalog = catalog,
            resourceVersion = store.resourceVersion(), isCurrent = {
                val active = current.value
                active.phase != MapImportPhase.COMMITTING && active.catalog === catalog
            })
    }

    fun checkUpdate(url: String) {
        if (closing.get() || state.value.loading || state.value.busy) return
        current.update { it.copy(phase = MapImportPhase.CHECKING, message = null, error = null) }
        transfer { checkCancelled ->
            val plan = withContext(Dispatchers.IO) {
                synchronized(MapLibraryProcessState.storageLock) { store.checkUpdate(url, checkCancelled) }
            }
            if (plan.changedCount == 0 && plan.resourceVersion == state.value.resourceVersion) {
                current.update { it.copy(phase = MapImportPhase.IDLE,
                    message = "已是最新版本 ${plan.resourceVersion} · 变化 0 个文件 · 0 字节") }
            } else {
                updatePlan = plan
                current.update { it.copy(phase = MapImportPhase.UPDATE_READY,
                    update = MapUpdatePreview(plan.resourceVersion, plan.changedCount, plan.downloadBytes)) }
            }
        }
    }

    fun confirmUpdate() {
        if (closing.get() || state.value.phase != MapImportPhase.UPDATE_READY) return
        val plan = updatePlan ?: return
        updatePlan = null
        current.update { it.copy(phase = MapImportPhase.DOWNLOADING, update = null) }
        transfer { checkCancelled ->
            var prepared: MapStore.Pending? = null
            try {
                withContext(Dispatchers.IO) {
                    prepared = synchronized(MapLibraryProcessState.storageLock) {
                        store.prepareUpdate(plan, checkCancelled)
                    }
                }
                checkCancelled()
                commit(checkNotNull(prepared), online = true)
                prepared = null
            } finally {
                prepared?.let { stage -> withContext(NonCancellable + Dispatchers.IO) { stage.close() } }
            }
        }
    }

    private fun transfer(block: suspend (() -> Unit) -> Unit) {
        operation = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val job = coroutineContext.job
            try {
                block { job.ensureActive() }
            } catch (failure: Exception) {
                withContext(NonCancellable) {
                    // Never let a delayed disconnect close the next attempt's socket.
                    disconnect?.join()
                    disconnect = null
                    current.update {
                        if (!job.isActive || failure is CancellationException)
                            it.copy(phase = MapImportPhase.IDLE, message = "已取消地图更新")
                        else it.copy(phase = MapImportPhase.IDLE, error = updateError(failure))
                    }
                }
            }
        }
    }

    fun cancelNetworkTransfer() {
        if (state.value.phase != MapImportPhase.CHECKING && state.value.phase != MapImportPhase.DOWNLOADING) return
        current.update { it.copy(phase = MapImportPhase.CANCELLING) }
        val stop = MapLibraryProcessState.cleanupScope.launch(start = CoroutineStart.LAZY) { store.cancelUpdate() }
        disconnect = stop
        operation?.cancel()
        stop.start()
    }

    fun cancelUpdate() {
        if (state.value.phase == MapImportPhase.UPDATE_READY) {
            updatePlan = null
            current.update { it.copy(phase = MapImportPhase.IDLE, update = null, message = "已取消地图更新") }
        } else cancelNetworkTransfer()
    }

    fun beginSelection(): Boolean {
        if (closing.get() || state.value.loading || state.value.busy) return false
        current.update { it.copy(phase = MapImportPhase.PICKING, message = null, error = null) }
        return true
    }

    fun selectionFailed() {
        if (state.value.phase != MapImportPhase.PICKING) return
        current.update { it.copy(phase = MapImportPhase.IDLE, error = "无法打开系统文件选择器，请确认设备有可用的文件管理器") }
    }

    fun select(uri: Uri?) {
        if (closing.get() || state.value.phase != MapImportPhase.PICKING) return
        if (uri == null) {
            current.update { it.copy(phase = MapImportPhase.IDLE) }
            return
        }
        current.update { it.copy(phase = MapImportPhase.READING) }
        operation = scope.launch {
            var temporary: File? = null
            var prepared: MapStore.Pending? = null
            var wasCancelled = false
            var failureMessage: String? = null
            try {
                withContext(Dispatchers.IO) {
                    check(temporaryDir.isDirectory || temporaryDir.mkdirs()) { "无法创建地图包临时目录" }
                    val file = File.createTempFile("maps-", ".zip", temporaryDir)
                    temporary = file
                    val job = currentCoroutineContext()
                    job.ensureActive()
                    val input = resolver.openInputStream(uri) ?: throw IOException("无法读取地图包")
                    sourceStream.set(input)
                    job.ensureActive()
                    val availableBytes = store.availableBytes(temporaryDir)
                    input.use { source ->
                        file.outputStream().use { target ->
                            val buffer = ByteArray(64 * 1024)
                            var bytesCopied = 0L
                            while (true) {
                                job.ensureActive()
                                val count = source.read(buffer)
                                if (count < 0) break
                                bytesCopied += count
                                require(bytesCopied <= MAX_MAP_ZIP_BYTES) { "地图 ZIP 文件过大" }
                                require(bytesCopied <= availableBytes) { "地图存储空间不足" }
                                target.write(buffer, 0, count)
                            }
                        }
                    }
                }
                current.update { it.copy(phase = MapImportPhase.PREPARING) }
                withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()
                    val file = checkNotNull(temporary)
                    // 在 IO 块内记录所有权，避免返回主线程时取消造成暂存目录泄漏。
                    prepared = synchronized(MapLibraryProcessState.storageLock) {
                        store.prepare(file) { job.ensureActive() }
                    }
                    file.delete()
                }
                currentCoroutineContext().ensureActive()
                val candidate = checkNotNull(prepared)
                val preview = candidate.preview
                val indexed = preview.index.mapTo(mutableSetOf()) { it.scene }
                val summary = MapImportPreview(preview.scenes.size, candidate.added, candidate.replaced,
                    preview.index.size, preview.indexSource,
                    preview.scenes.count { it.scene !in indexed }, preview.scenes.count { !it.hasThumbnail },
                    preview.resourceVersion)
                pending = candidate
                prepared = null
                current.update { it.copy(phase = MapImportPhase.CONFIRMING, preview = summary) }
            } catch (_: CancellationException) {
                wasCancelled = true
            } catch (failure: Exception) {
                failureMessage = importError(failure)
            } finally {
                withContext(NonCancellable) {
                    withContext(Dispatchers.IO) {
                        try { sourceStream.getAndSet(null)?.close() } catch (_: Exception) { }
                        prepared?.close()
                        temporary?.delete()
                    }
                    if (wasCancelled) {
                        current.update { it.copy(phase = MapImportPhase.IDLE, preview = null, message = "已取消地图导入") }
                    } else if (failureMessage != null) {
                        current.update { it.copy(phase = MapImportPhase.IDLE, preview = null, error = failureMessage) }
                    }
                }
            }
        }
    }

    fun confirmImport() {
        if (closing.get() || state.value.phase != MapImportPhase.CONFIRMING) return
        val candidate = pending ?: return
        pending = null
        commit(candidate, online = false)
    }

    private fun commit(candidate: MapStore.Pending, online: Boolean) {
        val completion = CompletableDeferred<Unit>()
        MapLibraryProcessState.commitCompletion = completion
        current.update { it.copy(phase = MapImportPhase.COMMITTING, preview = null) }
        operation = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                // 确认后让指针切换与资源释放完成，避免生命周期取消打断启用。
                val loaded = withContext(NonCancellable + Dispatchers.IO) {
                    synchronized(MapLibraryProcessState.storageLock) {
                        candidate.use { it.commit() }
                        snapshot()
                    }
                }
                current.value = loaded.copy(message = if (online) "地图更新成功 · ${loaded.versionLabel}" else "地图导入成功")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                current.update { it.copy(phase = MapImportPhase.IDLE,
                    error = if (online) updateError(failure) else importError(failure)) }
            } finally {
                completion.complete(Unit)
                if (MapLibraryProcessState.commitCompletion === completion) {
                    MapLibraryProcessState.commitCompletion = null
                }
            }
        }
    }

    fun cancelImport() {
        if (closing.get()) return
        when (state.value.phase) {
            MapImportPhase.READING, MapImportPhase.PREPARING -> {
                current.update { it.copy(phase = MapImportPhase.CANCELLING) }
                sourceStream.get()?.let { stream -> MapLibraryProcessState.cleanupScope.launch {
                    try { stream.close() } catch (_: Exception) { }
                } }
                operation?.cancel()
            }
            MapImportPhase.CONFIRMING -> {
                val candidate = pending ?: return
                pending = null
                current.update { it.copy(phase = MapImportPhase.CANCELLING, preview = null) }
                MapLibraryProcessState.cleanupScope.launch(start = CoroutineStart.UNDISPATCHED) {
                    withContext(Dispatchers.IO) {
                        synchronized(MapLibraryProcessState.storageLock) { candidate.close() }
                    }
                    current.update { it.copy(phase = MapImportPhase.IDLE, message = "已取消地图导入") }
                }
            }
            else -> Unit
        }
    }

    fun close() {
        closing.set(true)
        cancelUpdate()
        operation?.cancel()
        sourceStream.get()?.let { stream -> MapLibraryProcessState.cleanupScope.launch {
            try { stream.close() } catch (_: Exception) { }
        } }
        val candidate = pending
        pending = null
        if (candidate != null) MapLibraryProcessState.cleanupScope.launch {
            synchronized(MapLibraryProcessState.storageLock) { candidate.close() }
        }
    }
}

private const val MAX_MAP_ZIP_BYTES = 1024L * 1024 * 1024

private fun updateError(failure: Exception): String = "地图更新失败，" + when (failure) {
    is SecurityException -> "无法访问此地址，请检查网络与局域网权限"
    is IOException -> "请检查网络、清单地址及存储空间后重试"
    is IllegalArgumentException, is IllegalStateException -> failure.message?.take(160) ?: "资源未通过校验"
    else -> "请检查清单及地图文件后重试"
}

private fun importError(failure: Exception): String = "地图导入失败，" + when (failure) {
    is SecurityException -> "无法访问这个地图包，请重新选择"
    is ZipException -> "地图包不是可读取的 ZIP 文件"
    is IOException -> "地图包读写失败，请确认文件可用且存储空间充足"
    else -> failure.message?.take(200)?.takeIf { it.isNotBlank() } ?: "请检查地图图片、元数据和坐标索引"
}
