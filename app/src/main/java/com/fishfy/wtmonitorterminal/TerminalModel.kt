package com.fishfy.wtmonitorterminal

import android.app.Application
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.fishfy.wtmonitorterminal.data.game.*
import com.fishfy.wtmonitorterminal.data.link.*
import com.fishfy.wtmonitorterminal.data.maps.MapLibrary
import com.fishfy.wtmonitorterminal.data.maps.MapRuntime
import com.fishfy.wtmonitorterminal.domain.identify
import com.fishfy.wtmonitorterminal.settings.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.net.InetSocketAddress

internal const val LAN_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

internal data class GameRequest(val host: String, val allowed: Boolean, val revision: Long = 0)
internal data class LinkRequest(val config: LinkConfig?, val enabled: Boolean, val revision: Long = 0,
                                val source: LinkSource = LinkSource.HUB)

/** Main-thread connection intent survives Activity recreation, but never enters portable settings. */
internal class ConnectionRequests(private var network: Network?) {
    val game = MutableStateFlow(GameRequest("", false))
    val link = MutableStateFlow(LinkRequest(null, false))
    private var refused: LinkRequest? = null

    fun configure(prefs: Preferences, allowed: Boolean) {
        val current = game.value
        if (current.host != prefs.gameHost || current.allowed != allowed) {
            game.value = GameRequest(prefs.gameHost, allowed, current.revision + 1)
        }
        val request = link.value
        val next = prefs.connection(request.source)
        if (request.config != next) {
            refused = null
            val enabled = next != null && (request.enabled || request.source == LinkSource.HUB && next.autoConnect)
            link.value = request.copy(config = next, enabled = enabled, revision = request.revision + 1)
        }
    }

    fun switchLink(source: LinkSource, prefs: Preferences, beforePublish: (LinkRequest) -> Unit = {}): Boolean {
        val config = prefs.connection(source) ?: return false
        refused = null
        val next = LinkRequest(config, true, link.value.revision + 1, source)
        beforePublish(next)
        link.value = next
        return true
    }

    fun retryGame() { game.update { it.copy(revision = it.revision + 1) } }
    fun retryLink() {
        refused = null
        link.update { it.copy(enabled = it.config != null, revision = it.revision + 1) }
    }
    fun disconnectLink() { link.update { it.copy(enabled = false, revision = it.revision + 1) } }
    fun permanentRefusal(request: LinkRequest) { if (link.value == request) refused = request }

    // No default network does not necessarily mean no route to a LAN PC.
    fun networkChanged(next: Network?) {
        if (next == network) return
        network = next
        if (game.value.allowed && game.value.host.isNotBlank()) retryGame()
        if (link.value.enabled && link.value != refused) retryLink()
    }

    fun lost(previous: Network) { if (previous == network) networkChanged(null) }
}

class TerminalModel internal constructor(
    app: Application, private val linkEndpoint: (String, Int) -> InetSocketAddress
) : AndroidViewModel(app) {
    constructor(app: Application) : this(app, ::InetSocketAddress)

    val settings = LocalSettings(app)
    val library = MapLibrary(app, viewModelScope)
    internal val cameraSaveFailed = mutableStateOf(false)

    internal fun changeCamera(edit: (Preferences) -> Preferences): Boolean =
        settings.change(edit).also { cameraSaveFailed.value = !it }

    internal val mapRuntime = MapRuntime(viewModelScope, saveZoom = { expected, zoom ->
        settings.value.linkFollow == expected && changeCamera { it.copy(linkFollow = expected.copy(zoom = zoom)) }
    })
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private val requests = ConnectionRequests(connectivity.activeNetwork)
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = requests.networkChanged(network)
        override fun onLost(network: Network) = requests.lost(network)
    }
    private val currentGame = MutableStateFlow(GameStatus())
    private val currentLink = MutableStateFlow(LinkStatus())
    val game = currentGame.asStateFlow()
    val link = currentLink.asStateFlow()
    val allowed = MutableStateFlow(hasPermission())
    private var synchronouslyReset: LinkRequest? = null
    private var lastSettings: Preferences? = null
    @Volatile private var nickname = settings.value.nickname
    private var lastGameLog = 0L
    private var lastLinkLog = 0L

    fun hasPermission() = Build.VERSION.SDK_INT < 37 ||
        getApplication<Application>().checkSelfPermission(LAN_PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun refreshPermission() {
        allowed.value = hasPermission()
        requests.networkChanged(connectivity.activeNetwork)
        configure(settings.value)
    }

    // Rotation keeps this ViewModel and both independent collectors. collectLatest waits for cancellation.
    init {
        connectivity.registerDefaultNetworkCallback(networkCallback, Handler(Looper.getMainLooper()))
        viewModelScope.launch {
            var client: GameClient? = null
            requests.game.collectLatest { r ->
                if (r != requests.game.value) return@collectLatest
                // A manual retry is still the same source; a different PC must start clean.
                val sameSource = client?.host == r.host
                if (!sameSource) client = null
                val initial = when {
                    r.host.isEmpty() -> GameStatus()
                    !r.allowed -> GameStatus(problem = "局域网权限被拒绝", epoch = currentGame.value.epoch)
                    sameSource -> currentGame.value.copy(testing = true)
                    else -> GameStatus(testing = true)
                }
                mapRuntime.updateGame(initial)
                currentGame.value = initial
                currentLink.value = mapRuntime.linkStatus
                if (!r.allowed || r.host.isEmpty()) return@collectLatest
                val source = client ?: GameClient(r.host).also { client = it }
                source.run({ nickname }) { status ->
                    withContext(Dispatchers.Main.immediate) {
                        if (r != requests.game.value) return@withContext
                        mapRuntime.updateGame(status)
                        currentGame.value = status
                        currentLink.value = mapRuntime.linkStatus
                        val now = SystemClock.elapsedRealtime()
                        if (BuildConfig.DEBUG && now - lastGameLog >= 5000) {
                            lastGameLog = now
                            Log.i("TerminalP2", "8111 online=${status.online} active=${status.flying} " +
                                "map=${status.info != null} imageBytes=${status.map?.compressed?.size ?: 0} " +
                                "objects=${status.objects?.rows?.length() ?: 0} frames=${status.frames} epoch=${status.epoch} ${status.problem}")
                        }
                    }
                }
            }
        }
        viewModelScope.launch {
            library.state.collect { mapRuntime.updateLibrary(it) }
        }
        viewModelScope.launch { while (isActive) { delay(200); mapRuntime.tick() } }
        viewModelScope.launch {
            var previous: LinkRequest? = null
            var lastStream = 0L
            requests.link.collectLatest { r ->
                if (r != requests.link.value) return@collectLatest
                val cfg = r.config
                val sameSource = cfg != null && previous?.source == r.source && previous?.config?.let {
                    it.host == cfg.host && it.port == cfg.port && it.key == cfg.key
                } == true
                previous = r
                if (r !== synchronouslyReset)
                    mapRuntime.resetLinkSource(sameSource)
                synchronouslyReset = null
                if (cfg == null || !r.enabled) {
                    currentLink.value = mapRuntime.updateLink(LinkStatus(source = r.source))
                    return@collectLatest
                }
                // Each new Session starts at zero; its first sequence may match the previous one.
                val streamBase = ++lastStream
                currentLink.value = mapRuntime.updateLink(LinkStatus(label = "正在连接", active = true, source = r.source))
                val session = Session(cfg, settings.clientId, nick = { nickname }, endpoint = linkEndpoint)
                session.run { report ->
                    withContext(Dispatchers.Main.immediate) {
                        if (r != requests.link.value) return@withContext
                        if (report.snapshot != null && !session.matchesViewer(nickname)) return@withContext
                        if (!report.active) requests.permanentRefusal(r)
                        // The directory and map consume this exact accepted frame before UI publication.
                        lastStream = maxOf(lastStream, streamBase + report.stream)
                        currentLink.value = mapRuntime.updateLink(report.copy(stream = lastStream, source = r.source))
                        val frame = currentLink.value.snapshot
                        val now = SystemClock.elapsedRealtime()
                        if (BuildConfig.DEBUG && (now - lastLinkLog >= 5000 || !report.active)) {
                            lastLinkLog = now
                            val matched = frame != null && identify(frame.players, nickname).me != null
                            Log.i("TerminalP2", "link hb=${report.heartbeat} full=${report.full} fb=${report.fallback} " +
                                "proto=${report.protocol} lz4=${report.lz4} " +
                                "seq=${frame?.seq} frames=${report.count} rate=${report.rate} " +
                                "players=${frame?.players?.size ?: 0} matched=$matched ${report.label} ${report.problem}")
                        }
                    }
                }
            }
        }
    }

    fun configure(prefs: Preferences) {
        nickname = prefs.nickname
        mapRuntime.updatePreferences(prefs)
        val old = lastSettings
        if (old != null && old.gameHost != prefs.gameHost) mapRuntime.resetGameSource()
        requests.configure(prefs, allowed.value)
        lastSettings = prefs
    }

    fun reconnectGame() = requests.retryGame()
    fun reconnectLink() {
        configure(settings.value)
        requests.retryLink()
    }
    fun switchLink(source: LinkSource) {
        requests.switchLink(source, settings.value) { next ->
            // Invalidate the old display even if cancellation of a socket takes time.
            synchronouslyReset = next
            mapRuntime.resetLinkSource()
            currentLink.value = mapRuntime.updateLink(LinkStatus(label = "正在连接", active = true, source = source))
        }
    }
    fun disconnectLink() = requests.disconnectLink()

    suspend fun checkGame(host: String): String? = withContext(Dispatchers.IO) {
        if (!hasPermission()) return@withContext "请先允许局域网访问"
        try {
            GameClient(host).probe()
            null
        } catch (e: Exception) { gameError(e) }
    }

    override fun onCleared() {
        connectivity.unregisterNetworkCallback(networkCallback)
        mapRuntime.close()
        library.close()
        super.onCleared()
    }
}
