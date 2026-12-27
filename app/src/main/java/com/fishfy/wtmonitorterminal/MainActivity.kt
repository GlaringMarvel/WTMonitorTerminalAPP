package com.fishfy.wtmonitorterminal

import android.content.pm.ActivityInfo
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.fishfy.wtmonitorterminal.settings.MapWindowOptions
import com.fishfy.wtmonitorterminal.settings.Orientation
import com.fishfy.wtmonitorterminal.ui.*

private enum class Tab(val label: String, val icon: Glyph) {
    Map("地图", Glyph.Map), Players("玩家", Glyph.People), Settings("设置", Glyph.Settings)
}

enum class Detail { Game, Link, Library, MapSettings, MapDisplay, PlayerInfo, AmmoInfo, Config, MapUpdate }

class MainActivity : ComponentActivity() {
    private var foreground by mutableStateOf(false)
    private var inputSession by mutableIntStateOf(0)
    private var immersiveBars: WindowInsetsControllerCompat? = null
    private val terminal by viewModels<TerminalModel> {
        viewModelFactory { initializer { TerminalModel(application) } }
    }
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        terminal.refreshPermission()
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        terminal.refreshPermission()
        terminal.mapRuntime.resume()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) immersiveBars?.hide(WindowInsetsCompat.Type.systemBars())
        else {
            inputSession++
            terminal.mapRuntime.cancelHold()
        }
    }

    override fun onPause() {
        foreground = false
        inputSession++
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        terminal.mapRuntime.cancelHold()
        super.onPause()
    }

    override fun onStop() {
        if (!isChangingConfigurations) {
            terminal.mapRuntime.pause()
            terminal.library.cancelNetworkTransfer()
        }
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = terminal.settings
        enableEdgeToEdge()
        setContent {
            val prefs = settings.value
            var asked by rememberSaveable { mutableStateOf(false) }
            val requestLan = { permission.launch(LAN_PERMISSION) }
            LaunchedEffect(prefs) {
                terminal.configure(prefs)
                if (!asked && !terminal.hasPermission() && (prefs.gameHost.isNotEmpty() || prefs.link != null)) {
                    asked = true
                    requestLan()
                }
            }
            var tab by rememberSaveable { mutableStateOf(Tab.Map) }
            // 切回地图时玩家页会离开组合，保留阵营、搜索和筛选，不保存实时名单。
            val playerPageState = rememberSaveableStateHolder()
            // The map summary can open settings, then the library. Back unwinds one page at a time.
            var path by rememberSaveable { mutableStateOf(emptyList<Detail>()) }
            val detail = path.lastOrNull()
            val mapHome = tab == Tab.Map && detail == null
            SideEffect { terminal.mapRuntime.mapVisible(mapHome && foreground) }
            // Only image availability affects the shell. The map reads the full state itself.
            val runtime = terminal.mapRuntime.state.collectAsState()
            val hasImage by remember(runtime) { derivedStateOf { runtime.value.image != null } }
            val mapWindow = if (mapHome && hasImage) settings.mapWindow else MapWindowOptions()
            val navigate: (Detail) -> Unit = { path = path + it }
            val back = {
                if (detail == Detail.MapUpdate) terminal.library.cancelUpdate()
                path = path.dropLast(1)
            }
            BackHandler(!mapHome || mapWindow.fullscreen || mapWindow.panelsHidden) {
                when {
                    detail != null -> back()
                    tab != Tab.Map -> tab = Tab.Map
                    mapWindow.fullscreen -> settings.setMapFullscreen(false)
                    mapWindow.panelsHidden -> settings.setMapPanelsHidden(false)
                }
            }
            LaunchedEffect(prefs.orientation) {
                requestedOrientation = when (prefs.orientation) {
                    Orientation.Portrait -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    Orientation.Landscape -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    Orientation.System -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
            }
            val light = if (prefs.followSystemTheme) !isSystemInDarkTheme() else prefs.light
            val bars = remember { WindowCompat.getInsetsController(window, window.decorView) }
            LaunchedEffect(light) {
                bars.isAppearanceLightStatusBars = light
                bars.isAppearanceLightNavigationBars = light
            }
            if (mapWindow.fullscreen) {
                LifecycleResumeEffect(bars) {
                    val previous = bars.systemBarsBehavior
                    immersiveBars = bars
                    bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    bars.hide(WindowInsetsCompat.Type.systemBars())
                    onPauseOrDispose {
                        immersiveBars = null
                        bars.systemBarsBehavior = previous
                        bars.show(WindowInsetsCompat.Type.systemBars())
                    }
                }
            }
            val awake = foreground && prefs.keepAwake && mapHome
            SideEffect {
                val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                if (awake != (window.attributes.flags and flag != 0)) {
                    if (awake) window.addFlags(flag) else window.clearFlags(flag)
                }
            }
            TerminalTheme(light) {
                if (terminal.cameraSaveFailed.value) {
                    val dismiss = { terminal.cameraSaveFailed.value = false }
                    AlertDialog(onDismissRequest = dismiss, text = { Text(CONFIG_SAVE_ERROR) },
                        confirmButton = { TextButton(dismiss) { Text("关闭") } })
                }
                // Transient bars overlay the map without resizing it. Physical obstructions still apply.
                val frame = Modifier.fillMaxSize().background(colors.background)
                val safeFrame = if (mapWindow.fullscreen) frame.windowInsetsPadding(
                    WindowInsets.displayCutout.union(WindowInsets.waterfall).union(WindowInsets.captionBar)
                ) else frame.safeDrawingPadding()
                BoxWithConstraints(safeFrame) {
                    val wide = maxWidth > maxHeight && maxWidth >= 560.dp
                    val select: (Tab) -> Unit = { tab = it }
                    when (detail) {
                        Detail.Game -> GamePage(terminal, back, requestLan)
                        Detail.Link -> LinkPage(terminal, back, requestLan)
                        Detail.Library -> LibraryPage(terminal, back, { navigate(Detail.MapUpdate) }) { scene ->
                            terminal.mapRuntime.selectManual(scene)
                            tab = Tab.Map
                            path = emptyList()
                        }
                        Detail.MapSettings -> MapSettingsPage(terminal, back) { navigate(Detail.Library) }
                        Detail.MapDisplay -> MapDisplayPage(terminal, back) { navigate(Detail.MapSettings) }
                        Detail.PlayerInfo -> PlayerInfoPage(terminal, back)
                        Detail.AmmoInfo -> AmmoInfoPage(terminal, back)
                        Detail.Config -> ConfigPage(terminal, back)
                        Detail.MapUpdate -> MapUpdatePage(terminal, back, requestLan)
                        null -> Row(Modifier.fillMaxSize()) {
                            if (wide && !mapWindow.fullscreen) Column(Modifier.width(84.dp).fillMaxHeight().verticalScroll(rememberScrollState()).selectableGroup(),
                                verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                                Tab.entries.forEach { NavItem(it, tab, select) }
                            }
                            Column(Modifier.weight(1f)) {
                                val edges = if (mapHome && !mapWindow.fullscreen) Modifier.windowInsetsPadding(
                                    WindowInsets.safeGestures.only(WindowInsetsSides.Horizontal)) else Modifier
                                Box(Modifier.weight(1f).then(edges)) {
                                    when (tab) {
                                        Tab.Map -> MapPage(terminal, runtime, mapWindow.panelsHidden, inputSession, navigate)
                                        Tab.Players -> playerPageState.SaveableStateProvider(Tab.Players.name) {
                                            PlayersPage(terminal, navigate)
                                        }
                                        Tab.Settings -> SettingsPage(terminal, navigate)
                                    }
                                }
                                if (!wide && !mapWindow.fullscreen) Row(Modifier.fillMaxWidth().selectableGroup().padding(vertical = 5.dp),
                                    horizontalArrangement = Arrangement.SpaceEvenly) {
                                    Tab.entries.forEach { NavItem(it, tab, select, Modifier.weight(1f)) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NavItem(tab: Tab, current: Tab, select: (Tab) -> Unit, modifier: Modifier = Modifier) {
    val active = tab == current
    val tint = if (active) colors.primary else colors.onSurfaceVariant
    Column(modifier.clip(RoundedCornerShape(18.dp))
        .selectable(active, role = Role.Tab) { select(tab) }
        .padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(62.dp, 33.dp).then(if (active)
            Modifier.background(colors.primaryContainer, RoundedCornerShape(17.dp)) else Modifier),
            Alignment.Center) {
            Symbol(tab.icon, 23, tint)
        }
        Text(tab.label, Modifier.padding(top = 3.dp), color = tint, fontSize = 13.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
    }
}
