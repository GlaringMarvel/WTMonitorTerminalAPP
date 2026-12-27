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

internal const val LAN_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

internal data class GameRequest(val host: String, val allowed: Boolean, val revision: Long = 0)
internal data class LinkRequest(val config: LinkConfig?, val enabled: Boolean, val revision: Long = 0)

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
        if (link.value.config != prefs.link) {
            refused = null
            link.value = LinkRequest(prefs.link, prefs.link?.autoConnect == true, link.value.revision + 1)
        }
    }

    fun retryGame() { game.update { it.copy(revision = it.revision + 1) } }
    fun retryLink() {
        refused = null
        link.update { it.copy(enabled = it.config != null, revision = it.revision + 1) }
    }
    fun disconnectLink() { link.update { it.copy(enabled = false) } }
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

class TerminalModel(app: Application) : AndroidViewModel(app) {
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
            var previous: LinkConfig? = null
            requests.link.collectLatest { r ->
                if (r != requests.link.value) return@collectLatest
                val cfg = r.config
                val sameSource = cfg != null && previous?.let {
                    it.host == cfg.host && it.port == cfg.port && it.key == cfg.key
                } == true
                previous = cfg
                mapRuntime.resetLinkSource(sameSource)
                if (cfg == null || !r.enabled) {
                    currentLink.value = mapRuntime.updateLink(LinkStatus())
                    return@collectLatest
                }
                // Each new Session starts at zero; its first sequence may match the previous one.
                val streamBase = mapRuntime.directory.stream + 1L
                currentLink.value = mapRuntime.updateLink(LinkStatus(label = "正在连接", active = true))
                Session(cfg, settings.clientId, nick = { nickname }).run { report ->
                    withContext(Dispatchers.Main.immediate) {
                        if (r != requests.link.value) return@withContext
                        if (!report.active) requests.permanentRefusal(r)
                        // The directory and map consume this exact accepted frame before UI publication.
                        currentLink.value = mapRuntime.updateLink(report.copy(stream = streamBase + report.stream))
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
