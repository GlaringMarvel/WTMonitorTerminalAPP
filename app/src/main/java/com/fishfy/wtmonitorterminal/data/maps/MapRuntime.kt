package com.fishfy.wtmonitorterminal.data.maps

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import com.fishfy.wtmonitorterminal.data.game.*
import com.fishfy.wtmonitorterminal.data.link.Entity
import com.fishfy.wtmonitorterminal.data.link.Snapshot
import com.fishfy.wtmonitorterminal.data.link.LinkStatus
import com.fishfy.wtmonitorterminal.data.link.STALE_MS
import com.fishfy.wtmonitorterminal.data.link.VERSION_V4
import com.fishfy.wtmonitorterminal.data.link.monotonic
import com.fishfy.wtmonitorterminal.domain.*
import com.fishfy.wtmonitorterminal.settings.MapSource
import com.fishfy.wtmonitorterminal.settings.LinkFollowOptions
import com.fishfy.wtmonitorterminal.settings.Preferences
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

internal enum class MapIdentityStatus { WAITING, RECOGNIZING, MATCHED, UNMATCHED }

internal data class MapRuntimeState(
    val identity: MapIdentityStatus = MapIdentityStatus.WAITING,
    val sourceScene: String? = null,
    val selected: LibraryMap? = null,
    val image: Bitmap? = null,
    val viewKey: String = "",
    val sceneGeneration: Long = 0,
    val cameraGeneration: Long = 0,
    val followMessage: String = "",
    val followSample: FollowSample? = null,
    val followUntil: Long = 0L,
    val targetBounds: WorldBounds? = null,
    val grid: MapGrid? = null,
    val markers: List<MapMarker> = emptyList(),
    val threats: ThreatScene? = null,
    val linkUntil: Long = Long.MAX_VALUE,
    val projectionAllowed: Boolean = false,
    val message: String = "等待 8111 原图",
    val sourceLabel: String = "自动跟随",
    val camera: Camera = Camera(),
    val manualSelection: Boolean = false,
    val pairedMapAvailable: Boolean = false,
    val loading: Boolean = false,
    val problem: String = "",
    val layouts: List<PublicLayout> = emptyList(),
    val layout: PublicLayout? = null,
    val manualCamera: Boolean = false,
    val cropActive: Boolean = false,
    val eta: String = "",
    val airMap: Boolean = false,
    val quickActive: Boolean = false,
    val circleCenter: Offset? = null
) {
    val selectedTitle: String get() = selected?.let {
        if (it.title == it.scene) it.title else "${it.title} · ${it.scene}"
    } ?: "8111 游戏原图"
}

private data class FrameStamp(val stream: Long, val seq: Long, val mode: Int, val version: ULong,
                              val fallback: Boolean, val protocol: Int, val air: Boolean)
private fun LinkStatus.stamp() = snapshot?.let { FrameStamp(stream, it.seq, it.mode, it.modeVersion, it.fallback, it.version, it.air) }
private data class KnownMap(val geometry: Geometry, val segments: JSONArray? = null)
private data class Scene(val epoch: Long, val name: String?, val bounds: WorldBounds?, val raw: Geometry?)
private fun List<MapMarker>.withoutZoneSweeps() = if (none { it.zoneSweep != null }) this else
    map { if (it.zoneSweep == null) it else it.copy(zoneSweep = null) }

private data class RenderInput(
    val view: String, val sourceScene: String?, val sourceFrame: ObjectFrame?, val sourceBounds: WorldBounds?,
    val targetBounds: WorldBounds?, val crossMap: Boolean, val allowObjects: Boolean,
    val targetSegments: JSONArray?
)

/** Main-thread owner of source identity, selection, decoded images and the shared display frame. */
internal class MapRuntime(
    private val scope: CoroutineScope,
    private val match: (suspend (ByteArray, List<LibraryMap>) -> LibraryMap?)? = null,
    private val readImage: (LibraryMap) -> Bitmap = { requireNotNull(it.directory).resolve("base.png").decodeMapImage(2048) },
    private val saveZoom: (LinkFollowOptions, Double) -> Boolean = { _, _ -> true },
    private val now: () -> Long = ::monotonic
) {
    private val current = MutableStateFlow(MapRuntimeState())
    val state = current.asStateFlow()
    private var preferences = Preferences()
    private var library = MapLibraryState()
    private var committing = false
    private var candidates = emptyMap<String, LibraryMap>()
    private var game = GameStatus()
    private var link = LinkStatus()
    private var rawLink = LinkStatus()
    val linkStatus: LinkStatus get() = link
    val directory = PlayerDirectory()
    private val linkTracks = LinkTracks()
    private var assessedFrame: Snapshot? = null
    private var assessedInfo = preferences.info
    private var assessedSelf: Entity? = null
    private var assessment = ThreatAssessment.UNAVAILABLE
    val lockCount: Int? get() = assessment.lockCount.takeIf { liveStream(now()) && !targetBlocked() }

    private fun assess(time: Long) {
        val frame = link.snapshot?.takeIf { liveStream(time) && !targetBlocked() && !game.battleClosed }
        val me = if (frame == null) null else directory.identity.me
        val info = preferences.info
        if (frame === assessedFrame && me === assessedSelf &&
            info.aimWarning == assessedInfo.aimWarning && info.missileWarning == assessedInfo.missileWarning) return
        assessedFrame = frame
        assessedSelf = me
        assessedInfo = info
        assessment = if (frame == null) ThreatAssessment.UNAVAILABLE else assessThreats(frame, me, info)
    }
    private val gameTracks = GameTracks()
    private val autoView = AutoView()
    private var source: LiveMap? = null
    private var epoch = Long.MIN_VALUE
    private var recognized: LibraryMap? = null
    private var recognizedDone = false
    private var manual: String? = null
    private var problem = ""
    private val known = mutableMapOf<String, KnownMap>()
    private val images = LinkedHashMap<String, Bitmap>(3, .75f, true)
    private val failedImages = mutableSetOf<String>()
    private var recognition: Job? = null
    private var recognitionToken: Any? = null
    private var imageJob: Job? = null
    private var imageToken: Any? = null
    private var loadingImage: String? = null
    private var choiceJob: Job? = null
    private var choiceToken: Any? = null
    private var renderJob: Job? = null
    private val projections = ArrayDeque<RenderInput>()
    private var renderInput: RenderInput? = null
    private var blockedFrame: FrameStamp? = null
    private var battleBlockedFrame: FrameStamp? = null
    private var displayKey = ""
    private var scene: Scene? = null
    private val follow = LinkPlayerFollow()
    private var cameraGeneration = 0L
    private var expiryWake: Job? = null
    private var expiryStamp: FrameStamp? = null
    private var followWake: Job? = null
    private var wakeAt: Long? = null
    private var nickChanged: Long? = null
    private var invalidTarget: FrameStamp? = null
    private var mapVisible = true
    private var pendingScene = false
    private var closed = false
    private var paused = false
    private var layout: PublicLayout? = null
    private var manualCamera = false
    private var wholeMap = false
    private var viewportWidth = 0
    private var viewportHeight = 0
    private var rawMarkers: List<MapMarker> = emptyList()
    private var rawInput: RenderInput? = null
    private var gameLayer: List<MapMarker> = emptyList()
    private var linkLayer: List<MapMarker> = emptyList()
    private var layersDirty = true

    fun updatePreferences(value: Preferences) {
        if (preferences == value) return
        if (preferences.info.hold != value.info.hold || preferences.fullMap != value.fullMap) setQuick(false)
        if (preferences.info.collapsed != value.info.collapsed) cancelHold()
        if (preferences.mapSource != value.mapSource) {
            choiceToken = null
            choiceJob?.cancel()
            manual = null
            problem = ""
        }
        if (preferences.fullMap != value.fullMap) {
            layout = null
            gameTracks.clear(game.deaths)
            cancelProjection()
        }
        val before = preferences.linkFollow
        val next = value.linkFollow
        if (preferences.nickname != value.nickname) {
            if (rawLink.active || directory.frame != null) nickChanged = now()
            if (link.snapshot?.version == VERSION_V4) directory.expire()
            invalidateTarget()
        }
        if (before.enabled != next.enabled) {
            resetFollow()
            manualCamera = false
            wholeMap = false
            autoView.reset()
            if (!next.enabled || current.value.cropActive) current.value = current.value.copy(camera = Camera())
        } else if (next.enabled && before.zoom != next.zoom && current.value.manualCamera) {
            current.value = current.value.run { copy(camera = camera.copy(zoom = next.zoom)) }
        }
        if (!next.enabled && (preferences.display.follow != value.display.follow ||
            preferences.display.autoZoom != value.display.autoZoom || preferences.fixedCrop != value.fixedCrop ||
            preferences.display.followZoom != value.display.followZoom || preferences.display.fill != value.display.fill)) {
            manualCamera = false
            wholeMap = false
            autoView.reset()
            if (preferences.fixedCrop != value.fixedCrop) current.value = current.value.copy(camera = Camera())
        }
        preferences = value
        layersDirty = true
        directory.accept(link.snapshot, link.stream, now(), value.nickname, value.squad, receivedAt(link))
        refresh()
    }

    fun updateLibrary(value: MapLibraryState) {
        if (closed || value.loading) return
        val wasCommitting = committing
        committing = value.phase == MapImportPhase.COMMITTING
        if (committing) {
            if (!recognizedDone) {
                cancelRecognition()
                refresh()
            }
            return
        }
        if (value.catalog == library.catalog && value.areas == library.areas) {
            library = value
            if (wasCommitting && recognized == null) {
                recognize()
                refresh()
            }
            return
        }
        library = value
        candidates = value.recognitionCandidates()
        failedImages.clear()
        images.clear()
        cancelImage()
        choiceToken = null
        choiceJob?.cancel()
        problem = ""
        if (manual != null && installed(manual) == null) {
            manual = null
            problem = "手动地图已不可用，已恢复保存的地图来源"
        }
        known.clear()
        recognized = null
        recognize()
        refresh()
    }

    fun updateGame(value: GameStatus) {
        // The results screen can still report its own map and paired geometry after
        // the epoch advances. Never carry those samples into a reopened battle.
        val changedEpoch = epoch != value.epoch || (game.battleClosed && !value.battleClosed)
        val battleBoundary = epoch != Long.MIN_VALUE && epoch != value.epoch || !game.battleClosed && value.battleClosed
        val reopening = game.battleClosed && !value.battleClosed
        val incoming = value.map?.takeIf { it.info == value.info }
        val changedSource = source !== incoming
        if (value.deaths != game.deaths || value.airborne != game.airborne || value.online != game.online) layersDirty = true
        game = value
        if (battleBoundary) clearBattle()
        if (reopening) {
            battleBlockedFrame = rawLink.stamp()
            link = rawLink.copy(snapshot = null, label = "等待新一局数据")
        }
        if (changedEpoch) {
            epoch = value.epoch
            known.clear()
            scene = null
            displayKey = ""
        }
        if (changedEpoch || changedSource || (battleBoundary && !recognizedDone)) {
            source = incoming
            recognized = null
            recognize()
        }
        val scene = recognized?.scene
        val frame = value.objects
        if (scene != null && source?.geometryTrusted == true && frame != null && frame.info == source?.info &&
            now() - frame.received in 0..2000) {
            known[scene] = KnownMap(frame.info, frame.rows)
        }
        refresh()
    }

    fun updateLink(value: LinkStatus): LinkStatus {
        val previous = link
        rawLink = value
        val waiting = game.battleClosed || battleBlockedFrame != null && value.stamp() == battleBlockedFrame
        link = if (waiting && value.snapshot != null) value.copy(snapshot = null, label = "等待新一局数据") else value
        if (!waiting && value.snapshot != null) {
            battleBlockedFrame = null
            val before = directory.epoch
            val accepted = directory.accept(value.snapshot, value.stream, now(), preferences.nickname, preferences.squad,
                receivedAt(value))
            if (directory.epoch != before) current.value = current.value.copy(quickActive = false, circleCenter = null)
            if (accepted !== value.snapshot) link = value.copy(snapshot = accepted)
            val old = previous.snapshot
            if (old != null && (previous.stream != value.stream || !value.snapshot.sameFeed(old) ||
                    value.snapshot.seq < old.seq)) follow.lost()
        }
        if (!liveStream(now())) {
            directory.expire()
            if (link.snapshot != null && directory.stale && !link.stale) {
                link = link.copy(stale = true, label = "数据已过期")
            }
            invalidateTarget()
        }
        scheduleExpiry()
        refresh()
        return link
    }

    private fun cancelExpiry() {
        expiryWake?.cancel()
        expiryWake = null
        expiryStamp = null
    }

    private fun scheduleExpiry() {
        val stamp = if (closed || paused || directory.stale) null else link.stamp()
        if (expiryStamp == stamp) return
        cancelExpiry()
        if (stamp == null) return
        expiryStamp = stamp
        val deadline = directory.receivedAt + STALE_MS
        expiryWake = scope.launch {
            delay((deadline - now()).coerceAtLeast(1L))
            if (!closed && !paused && expiryStamp == stamp && link.stamp() == stamp && now() >= deadline) {
                directory.expire()
                link = link.copy(stale = true, label = "数据已过期")
                invalidateTarget()
                refresh()
            }
        }
    }

    private fun receivedAt(value: LinkStatus) = value.receivedAt ?: (now() - (value.age ?: 0L).coerceAtLeast(0))

    fun refreshDirectory() = refresh()

    // 这两项随 ViewModel 跨旋转，不写入配置或 Activity 保存状态。
    fun setQuick(active: Boolean) {
        if (closed || paused && active || current.value.quickActive == active) return
        current.value = current.value.copy(quickActive = active)
    }

    fun cancelHold() {
        if (preferences.info.hold) setQuick(false)
    }

    fun setCircle(center: Offset) {
        if (!closed && !paused && preferences.info.circleEnabled && center.x.isFinite() && center.y.isFinite())
            current.value = current.value.copy(circleCenter = center)
    }

    fun tick() {
        if (paused || closed) return
        directory.tick(now())
        if (!preferences.fullMap) layersDirty = true
        refresh()
    }

    private fun clearBattle() {
        cancelExpiry()
        resetFollow()
        scene = null
        directory.boundary()
        linkTracks.boundary()
        clearProjection()
        gameTracks.clear(game.deaths)
        blockedFrame = null
        battleBlockedFrame = rawLink.stamp()
        link = if (rawLink.snapshot == null) rawLink else rawLink.copy(snapshot = null, label = "等待新一局数据")
        layout = null
        manualCamera = false
        wholeMap = false
        autoView.reset()
        current.value = current.value.copy(markers = emptyList(), camera = Camera(), layout = null,
            manualCamera = false, eta = "", quickActive = false, circleCenter = null)
    }

    fun resetLinkSource(sameSource: Boolean = false) {
        cancelExpiry()
        directory.expire()
        rawLink = LinkStatus()
        link = rawLink
        blockedFrame = null
        battleBlockedFrame = null
        if (!sameSource) {
            directory.boundary()
            current.value = current.value.copy(quickActive = false, circleCenter = null)
            resetFollow()
            if (preferences.linkFollow.enabled) current.value = current.value.copy(camera = Camera(), manualCamera = false)
        } else follow.lost()
        linkTracks.boundary()
        refresh()
    }

    fun selectLayout(value: PublicLayout?) {
        layout = value?.takeIf { preferences.fullMap && it in current.value.layouts }
        layersDirty = true
        publishMarkers()
    }

    fun clearTrails() {
        gameTracks.clear(game.deaths)
        layersDirty = true
        publishMarkers()
    }

    fun pause() {
        if (paused) return
        finishGesture(cameraGeneration)
        invalidateTarget()
        scheduleFollow(null)
        setQuick(false)
        if (layout != null) selectLayout(null)
        cancelExpiry()
        paused = true
        cancelProjection()
        current.value = current.value.run { copy(markers = markers.withoutZoneSweeps(), threats = null, linkUntil = 0) }
        gameTracks.update(emptyList(), null, game.deaths, preferences.display, false, false, now())
    }

    fun resume() {
        if (!paused) return
        paused = false
        layersDirty = true
        tick()
        scheduleExpiry()
    }

    fun viewport(width: Int, height: Int) {
        if (viewportWidth == width && viewportHeight == height) return
        val first = viewportWidth == 0 || viewportHeight == 0
        if (!first) cancelHold()
        viewportWidth = width
        viewportHeight = height
        // A pure resize uses the saved camera. The next actual frame may update automatic following.
        if (first) publishMarkers()
    }

    fun showWholeMap() {
        if (preferences.linkFollow.enabled) {
            follow.wholeMap(now())
            applyFollow(current.value.copy(camera = Camera()), now())
            return
        }
        wholeMap = true
        manualCamera = true
        current.value = current.value.copy(camera = Camera(), manualCamera = true, cropActive = false)
    }

    fun resumeCamera() {
        if (preferences.linkFollow.enabled) follow.resume()
        manualCamera = false
        wholeMap = false
        autoView.reset()
        refresh()
    }

    fun selectManual(scene: String) {
        val target = installed(scene) ?: run { setProblem("地图未安装，已保留当前选择"); return }
        val token = Any()
        choiceToken = token
        choiceJob?.cancel()
        current.value = current.value.copy(loading = true, problem = "")
        choiceJob = scope.launch {
            var loaded: Bitmap? = null
            var retained = false
            try {
                val cached = images[imageKey(target)]
                if (cached == null) withContext(Dispatchers.IO) { loaded = readImage(target) }
                ensureActive()
                if (choiceToken !== token || installed(scene) != target || closed) return@launch
                if (loaded != null) { rememberImage(target, loaded); retained = true }
                failedImages.remove(imageKey(target))
                manual = scene
                problem = ""
                refresh()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (choiceToken === token) setProblem("底图无法加载，已保留当前选择")
            } finally {
                if (!retained) loaded?.recycle()
                if (choiceToken === token) current.value = current.value.copy(loading = false)
            }
        }
    }

    fun clearManual() {
        choiceToken = null
        choiceJob?.cancel()
        manual = null
        problem = ""
        refresh()
    }

    /** Manual switching never changes the saved source preference. */
    fun swap(): MapSource? {
        val target = current.value.selected ?: return null
        val pair = pairOf(target)?.takeUnless { imageKey(it) in failedImages } ?: return null
        return if (manual != null) { selectManual(pair.scene); null }
        else if (pair.area?.air == true) MapSource.AIR else MapSource.GROUND
    }

    fun setCamera(value: Camera) {
        if (!value.cu.isFinite() || !value.cv.isFinite() || !value.zoom.isFinite()) return
        if (preferences.linkFollow.enabled) {
            transform(cameraGeneration, value, false)
            finishGesture(cameraGeneration)
            return
        }
        manualCamera = true
        current.value = current.value.copy(camera = value.copy(zoom = value.zoom.coerceIn(NORMAL_MAP_ZOOM)), manualCamera = true)
    }

    fun resetCamera() = showWholeMap()

    private fun liveStream(time: Long): Boolean {
        val frame = link.snapshot ?: return false
        if (directory.stale || directory.frame !== frame || directory.stream != link.stream) return false
        val received = directory.receivedAt
        return link.active && !link.stale && time - received in 0L until STALE_MS &&
            (if (frame.fallback) link.fallback else link.server != null)
    }

    private fun invalidateTarget() {
        invalidTarget = link.stamp() ?: invalidTarget
        linkTracks.breakSelfPath()
        follow.lost()
    }

    // A queued pre-rename frame must not become the interpolation origin of the first valid frame either.
    private fun targetBlocked() = invalidTarget == link.stamp() ||
        nickChanged?.let { directory.receivedAt <= it } == true

    private fun resetFollow() {
        cameraGeneration++
        follow.reset()
        scheduleFollow(null)
    }

    fun mapVisible(visible: Boolean) {
        if (mapVisible == visible || closed) return
        mapVisible = visible
        if (!visible) {
            finishGesture(cameraGeneration)
            scheduleFollow(null)
        } else if (!paused && preferences.linkFollow.enabled) applyFollow(current.value, now())
    }

    fun transform(generation: Long, value: Camera, zoomChanged: Boolean) {
        if (closed || paused || generation != cameraGeneration || !preferences.linkFollow.enabled ||
            !value.cu.isFinite() || !value.cv.isFinite() || !value.zoom.isFinite()) return
        val camera = value.copy(zoom = value.zoom.coerceIn(LinkFollowOptions.ZOOM))
        if (camera == current.value.camera) return
        follow.gesture(camera, zoomChanged)
        applyFollow(current.value.copy(camera = camera), now())
    }

    fun finishGesture(generation: Long) {
        if (closed || paused || generation != cameraGeneration || !preferences.linkFollow.enabled) return
        val time = now()
        val zoom = follow.release(time)
        val options = preferences.linkFollow
        if (zoom != null && zoom != options.zoom && saveZoom(options, zoom)) {
            preferences = preferences.copy(linkFollow = options.copy(zoom = zoom))
        }
        applyFollow(current.value, time)
    }

    fun onFollowFrame(generation: Long, time: Long) {
        if (!closed && !paused && mapVisible && generation == cameraGeneration && preferences.linkFollow.enabled)
            applyFollow(current.value, time)
    }

    private fun scheduleFollow(deadline: Long?) {
        if (wakeAt == deadline) return
        followWake?.cancel()
        wakeAt = deadline
        followWake = if (deadline == null) null else scope.launch {
            delay((deadline - now()).coerceAtLeast(1L))
            wakeAt = null
            val time = now()
            if (!closed && !paused && mapVisible && preferences.linkFollow.enabled && time >= deadline)
                applyFollow(current.value, time)
        }
    }

    // Animation and timer callbacks revalidate the current frame without rebuilding any drawing layers.
    private fun applyFollow(state: MapRuntimeState, time: Long) {
        val bounds = state.targetBounds
        val blocker = when {
            preferences.nickname.isBlank() -> "请先在玩家页填写本人昵称"
            pendingScene || bounds == null || !state.projectionAllowed || state.image == null -> "等待地图坐标"
            !liveStream(time) || game.battleClosed || blockedFrame != null || battleBlockedFrame != null -> "等待数据链"
            else -> null
        }
        val target = if (blocker == null && bounds != null && !targetBlocked())
            link.followTarget(directory, bounds, linkTracks.takeIf { preferences.fullMap }, time) else null
        val view = follow.view(time, state.camera, preferences.linkFollow, target, blocker ?: "等待本人")
        scheduleFollow(if (mapVisible) view.wakeAt else null)
        current.value = state.copy(camera = view.camera, manualCamera = view.manual, followMessage = view.message,
            followSample = view.sample, followUntil = view.animateUntil, cameraGeneration = cameraGeneration)
    }

    /** A different 8111 host invalidates previously learned map geometry. */
    fun resetGameSource() {
        clearBattle()
        known.clear()
        source = null
        game = GameStatus(epoch = game.epoch + 1)
        epoch = game.epoch
        recognized = null
        recognize()
        refresh()
    }

    fun close() {
        closed = true
        cancelExpiry()
        resetFollow()
        cancelRecognition()
        cancelImage()
        choiceToken = null
        choiceJob?.cancel()
        cancelProjection()
        current.value = current.value.copy(markers = emptyList())
        images.clear()
        known.clear()
    }

    private fun installed(scene: String?) = library.catalog.firstOrNull { it.scene == scene && it.directory != null }
    private fun pairOf(map: LibraryMap): LibraryMap? {
        val area = map.area ?: return null
        val other = area.pairedScene ?: return null
        if (candidates[map.scene] != map) return null
        return candidates[other]?.takeIf { it.area?.pairedScene == map.scene && it.area.air != area.air }
    }
    private fun imageKey(map: LibraryMap) = "${map.directory?.absolutePath}/${map.scene}"
    private fun rememberImage(map: LibraryMap, image: Bitmap) {
        // Compose may still draw an earlier snapshot. Only recycle unpublished decodes.
        images[imageKey(map)] = image
        while (images.size > 2) images.remove(images.keys.first())
    }
    private fun setProblem(message: String) { problem = message; refresh() }
    private fun cancelImage() {
        imageToken = null
        imageJob?.cancel()
        loadingImage = null
    }

    private fun cancelRecognition() {
        recognitionToken = null
        recognition?.cancel()
        recognition = null
        recognizedDone = true
    }

    private fun recognize() {
        cancelRecognition()
        val live = source
        val snapshot = library
        if (closed || committing || live == null || !live.geometryTrusted || live.info != game.info ||
            candidates.isEmpty() || !snapshot.isCurrent()) return
        val battle = epoch
        val settled = game.battleClosed
        // Keep the existing strict results-screen behavior, without starting a fallback there.
        val identity = MapIdentity(isCurrent = snapshot.isCurrent)
        val evaluate = match ?: if (settled) identity::matchStrict else identity::match
        recognizedDone = false
        val token = Any()
        recognitionToken = token
        val index = candidates
        val available = index.values.toList()
        recognition = scope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    if (snapshot.isCurrent()) evaluate(live.compressed, available) else null
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (recognitionToken !== token || source !== live || game.map !== live || game.info != live.info ||
                epoch != battle || game.battleClosed != settled || candidates !== index || closed) return@launch
            recognized = result?.takeIf { snapshot.isCurrent() && index[it.scene] == it }
            recognizedDone = true
            recognized?.let { entry ->
                known[entry.scene] = KnownMap(live.info,
                    game.objects?.takeIf { it.info == live.info && now() - it.received in 0..2000 }?.rows)
            }
            refresh()
        }
    }

    private fun requestImage(map: LibraryMap) {
        val key = imageKey(map)
        if (key == loadingImage || key in failedImages || images[key] != null) return
        cancelImage()
        loadingImage = key
        val token = Any()
        imageToken = token
        imageJob = scope.launch {
            var loaded: Bitmap? = null
            var retained = false
            try {
                withContext(Dispatchers.IO) { loaded = readImage(map) }
                ensureActive()
                if (imageToken !== token || closed) return@launch
                rememberImage(map, requireNotNull(loaded))
                retained = true
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (imageToken === token) {
                    failedImages.add(key)
                    if (manual == map.scene) manual = null
                    problem = "目标底图无法加载，已恢复可用地图来源"
                }
            } finally {
                if (!retained) loaded?.recycle()
                if (imageToken === token && !closed) { loadingImage = null; refresh() }
            }
        }
    }

    private fun refresh() {
        if (closed || paused) return
        val live = source?.takeIf { it === game.map && it.info == game.info }
        val sourceEntry = recognized?.takeIf { live?.geometryTrusted == true }
        val manualEntry = installed(manual)
        var target = manualEntry ?: sourceEntry?.let { entry ->
            if (preferences.mapSource == MapSource.AUTO || entry.area == null ||
                entry.area.air == (preferences.mapSource == MapSource.AIR)) entry
            else pairOf(entry) ?: entry
        }
        var local = target != null && (manualEntry != null || target.scene != sourceEntry?.scene)
        if (local && target != null) {
            val key = imageKey(target)
            if (key in failedImages) { target = sourceEntry; local = false }
            else requestImage(target)
        } else cancelImage()
        val image = if (local && target != null) images[imageKey(target)] else live?.image
        val readyTarget = target.takeIf { image != null }
        val gameRelated = live?.geometryTrusted == true && (readyTarget == null && !local ||
            readyTarget != null && sourceEntry != null && (readyTarget.scene == sourceEntry.scene ||
                readyTarget == pairOf(sourceEntry)))
        val ownGeometry = if (gameRelated && readyTarget != null) known[readyTarget.scene]?.geometry else null
        val bounds = if (readyTarget?.area != null) ownGeometry?.bounds() ?: readyTarget.area.bounds() else null
        val sourceBounds = live?.takeIf { it.geometryTrusted }?.info?.bounds()
        val grid = when {
            readyTarget != null -> ownGeometry?.mapGrid(bounds ?: ownGeometry.bounds())
            !local && live?.geometryTrusted == true -> live.info.mapGrid()
            else -> null
        }
        val identity = when {
            live == null -> MapIdentityStatus.WAITING
            !recognizedDone -> MapIdentityStatus.RECOGNIZING
            sourceEntry != null -> MapIdentityStatus.MATCHED
            else -> MapIdentityStatus.UNMATCHED
        }
        val sourceLabel = if (manual != null) "手动指定" else preferences.mapSource.caption
        val message = when {
            local && image == null -> "正在读取目标地图"
            image == null -> "等待 8111 原图"
            readyTarget != null && readyTarget.area == null -> "该地图未配置坐标参数，不叠加数据链"
            manualEntry != null && !gameRelated -> "手动地图使用自身坐标，未叠加当前战场的 8111 对象"
            live != null && !live.geometryTrusted -> "等待游戏重绘底图，暂不使用新几何"
            identity == MapIdentityStatus.RECOGNIZING -> "正在识别本地地图"
            sourceEntry == null && manual == null -> "未匹配本地地图，保留 8111 原图"
            bounds != null -> "已启用目标地图坐标"
            else -> "等待地图坐标"
        }
        // A temporary raw image or an undecoded library replacement is not a confirmed scene.
        val nextScene = Scene(game.epoch, target?.scene, bounds, live?.info.takeIf { target == null })
        val resolving = !recognizedDone || committing || local && image == null
        val wasPending = pendingScene
        pendingScene = resolving && scene != null && (manualEntry == null || manualEntry.scene == scene?.name)
        if (pendingScene && !wasPending) {
            blockedFrame = link.stamp()
            follow.lost()
        }
        val changedMap = !pendingScene && scene != nextScene
        if (changedMap) {
            scene = nextScene
            resetFollow()
            blockedFrame = link.stamp()
            layout = null
            manualCamera = false
            wholeMap = false
            autoView.reset()
        }
        val key = "$nextScene|${target?.directory}|${if (image != null) System.identityHashCode(image) else 0}"
        val reproject = displayKey != key || current.value.targetBounds != bounds ||
            current.value.sourceScene != sourceEntry?.scene
        displayKey = key
        if (reproject) {
            clearProjection()
            gameTracks.clear(game.deaths)
            linkTracks.clearView()
        }
        val time = now()
        val frame = game.objects?.takeIf { !game.battleClosed && gameRelated && it.info == live.info &&
            time - it.received in 0..2000 }
        val layouts = if (preferences.fullMap) readyTarget?.layouts.orEmpty() else emptyList()
        if (layout != null && layout !in layouts) { layout = null; layersDirty = true }
        val crop = !preferences.linkFollow.enabled && preferences.fixedCrop && !preferences.display.follow && !wholeMap && grid != null
        val airMap = target?.let { it.kind == MapKind.AIR } ?: (live?.info?.hud == 0)
        current.value = current.value.copy(identity = identity, sourceScene = sourceEntry?.scene,
            selected = target, image = image, viewKey = key, targetBounds = bounds, grid = grid,
            sceneGeneration = current.value.sceneGeneration + if (changedMap) 1 else 0,
            cameraGeneration = cameraGeneration,
            projectionAllowed = bounds != null && readyTarget != null,
            message = message, sourceLabel = sourceLabel,
            camera = if (changedMap || !pendingScene && crop != current.value.cropActive) Camera() else current.value.camera,
            quickActive = !changedMap && current.value.quickActive,
            circleCenter = if (changedMap) null else current.value.circleCenter,
            manualSelection = manual != null, pairedMapAvailable = target?.let(::pairOf)?.let { imageKey(it) !in failedImages } == true,
            loading = local && image == null || choiceJob?.isActive == true, problem = problem,
            layouts = layouts, layout = layout, manualCamera = manualCamera, cropActive = crop, airMap = airMap,
            eta = if (preferences.display.showEta && frame != null && game.online) game.eta else "",
            markers = if (reproject) emptyList() else current.value.markers)
        assess(time)
        // A map change blocks only projection of the old snapshot, never its player directory.
        val snapshot = link.snapshot
        if (!pendingScene && snapshot != null && liveStream(time) && bounds != null && (blockedFrame == null || link.stamp() != blockedFrame)) {
            blockedFrame = null
            linkTracks.observe(snapshot, link.stream, time, bounds, preferences.fullMap, preferences.effects,
                directory, link.stale, preferences.info, assessment)
            if (targetBlocked()) linkTracks.breakSelfPath()
        } else if (!liveStream(time)) linkTracks.tick(time, true)
        else if (linkTracks.markers.isNotEmpty()) linkTracks.clearView()
        val input = RenderInput(key, sourceEntry?.scene, frame, sourceBounds, bounds ?: sourceBounds,
            readyTarget != null && readyTarget.scene != sourceEntry?.scene, gameRelated,
            if (!game.battleClosed && gameRelated && readyTarget != null && readyTarget.scene != sourceEntry?.scene)
                known[readyTarget.scene]?.segments else null)
        render(input)
        publishMarkers()
    }

    private fun cancelProjection() {
        renderJob?.cancel()
        renderJob = null
        projections.clear()
        renderInput = null
    }

    private fun clearProjection() {
        cancelProjection()
        rawInput = null
        rawMarkers = emptyList()
        layersDirty = true
    }

    // Only immutable 8111 geometry goes to the worker. Never cancel a valid object frame because
    // another link packet arrived: disappearance and HUD evidence depend on ordered transitions.
    private fun render(input: RenderInput) {
        if (input == renderInput) return
        renderInput = input
        if (input.sourceFrame == null) clearProjection().also { renderInput = input }
        if (input == rawInput || input.sourceFrame == null && input.targetSegments == null) return
        projections.addLast(input)
        if (renderJob?.isActive == true) return
        renderJob = scope.launch {
            while (projections.isNotEmpty()) {
                val next = projections.removeFirst()
                val markers = withContext(Dispatchers.Default) {
                    buildList {
                        val bounds = next.targetBounds
                        val from = next.sourceBounds
                        if (next.allowObjects && bounds != null && from != null) {
                            next.sourceFrame?.let { addAll(gameMarkers(it.rows, from, bounds, next.crossMap, false)) }
                            next.targetSegments?.let { addAll(targetSegments(it, bounds, bounds)) }
                        }
                    }
                }
                ensureActive()
                if (current.value.viewKey != next.view || closed || paused) return@launch
                rawInput = next
                rawMarkers = markers
                layersDirty = true
                publishMarkers()
            }
        }
    }

    private fun publishMarkers() {
        if (closed || paused) return
        val state = current.value
        val time = now()
        val display = preferences.display
        val frameAt = rawInput?.sourceFrame?.received?.takeIf { time - it in 0..2000 }
        val original = if (rawInput?.sourceFrame != null && frameAt == null) emptyList() else rawMarkers
        val camera = if (preferences.linkFollow.enabled || pendingScene || state.image == null ||
            state.cropActive || manualCamera || frameAt == null) state.camera else
            autoView.camera(state.camera, original, display, game.airborne, state.airMap, viewportWidth,
                viewportHeight, state.image.width, state.image.height)
        if (layersDirty) {
            gameLayer = if (preferences.fullMap) {
                val fixed = original.filter { when (it.kind) {
                    MarkerKind.SPAWN, MarkerKind.CAPTURE, MarkerKind.BOMBING, MarkerKind.DEFENDING,
                    MarkerKind.PILLBOX, MarkerKind.SEGMENT -> true
                    else -> false
                } }
                layout?.replace(fixed) ?: fixed
            } else {
                val history = gameTracks.update(original, frameAt, game.deaths, display, game.airborne,
                    game.groundBattle, time)
                buildList {
                    addAll(history)
                    for (marker in original) add(when {
                        marker.kind != MarkerKind.UNIT -> marker
                        display.directions && !game.airborne && marker.side == MarkerSide.FRIEND ->
                            gameTracks.withHeading(marker)
                        marker.heading != null -> marker.copy(heading = null)
                        else -> marker
                    })
                }
            }
            // 公开布局可能只替换出生点。保留其余点位，但不把静态预览或离线末帧画成实时争夺。
            if (!game.online || layout != null) gameLayer = gameLayer.withoutZoneSweeps()
        }
        if (!liveStream(time)) linkTracks.tick(time, true)
        val links = linkTracks.markers
        val markers = if (!layersDirty && links === linkLayer) state.markers else when {
            links.isEmpty() -> gameLayer
            gameLayer.isEmpty() -> links
            else -> gameLayer + links
        }
        linkLayer = links
        layersDirty = false
        val alerts = assessment.me?.let { me ->
            val bounds = state.targetBounds ?: return@let null
            val frame = link.snapshot ?: return@let null
            if (links.isEmpty() || pendingScene || blockedFrame != null || targetBlocked() || !liveStream(time) ||
                !state.projectionAllowed || !preferences.info.aimWarning.enabled && !preferences.info.missileWarning.enabled)
                return@let null
            val path = linkTracks.selfPath(frame, link.stream, bounds, me)
            ThreatScene(path, bounds.project(me.position.x.toDouble(), me.position.z.toDouble()),
                preferences.info.aimWarning, preferences.info.missileWarning)
        }
        val rendered = state.copy(markers = markers, layout = layout, camera = camera, threats = alerts,
            linkUntil = if (links.isEmpty()) 0L else directory.receivedAt + STALE_MS)
        if (preferences.linkFollow.enabled) applyFollow(rendered, time)
        else current.value = rendered.copy(followMessage = "", followSample = null, followUntil = 0)
    }
}
