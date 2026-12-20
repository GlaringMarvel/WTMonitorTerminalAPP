package com.fishfy.wtmonitorterminal

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.fishfy.wtmonitorterminal.data.game.GameStatus
import com.fishfy.wtmonitorterminal.data.link.LinkStatus
import com.fishfy.wtmonitorterminal.data.maps.LibraryMap
import com.fishfy.wtmonitorterminal.data.maps.MapKind
import com.fishfy.wtmonitorterminal.data.maps.MapRuntimeState
import com.fishfy.wtmonitorterminal.domain.MapMarker
import com.fishfy.wtmonitorterminal.domain.MarkerKind
import com.fishfy.wtmonitorterminal.domain.MarkerSide
import com.fishfy.wtmonitorterminal.domain.Uv
import com.fishfy.wtmonitorterminal.settings.LinkConfig
import com.fishfy.wtmonitorterminal.settings.LocalSettings
import com.fishfy.wtmonitorterminal.settings.Preferences
import com.fishfy.wtmonitorterminal.ui.BattleMapLayout
import com.fishfy.wtmonitorterminal.ui.TerminalTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31], qualifiers = "w800dp-h900dp-port-mdpi")
class MapPageLayoutTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private val link = mutableStateOf(LinkStatus(label = "正式流", active = true, heartbeat = true))
    private val runtime = mutableStateOf(MapRuntimeState(sourceScene = "sample_ground",
        selected = LibraryMap("sample_ground", "示例（陆战）", MapKind.GROUND, null, null, emptyList()),
        message = "已启用目标地图坐标", projectionAllowed = true, pairedMapAvailable = true))
    private val actions = mutableListOf<String>()

    private fun show(width: Int, height: Int, fontScale: Float, settings: LocalSettings? = null) {
        // Synthetic connection details are only used by the layout, never saved.
        val prefs = Preferences(gameHost = "game.invalid",
            link = LinkConfig("link.invalid", 1, "0".repeat(32), false, null))
        val image = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        ui.runOnIdle {
            ui.activity.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                    TerminalTheme(false) {
                        Box(Modifier.size(width.dp, height.dp)) {
                            BattleMapLayout(settings?.value ?: prefs, GameStatus(online = true), link.value,
                                runtime.value.copy(image = image), { actions += it.name }, {},
                                { actions += "reset" }, { actions += "swap" })
                        }
                    }
                }
            }
        }
    }

    private fun canvas() = ui.onNodeWithTag("battle-canvas").assertIsDisplayed().fetchSemanticsNode().boundsInRoot

    @Test fun changingEachSavedSizeRedrawsOnlyThatAmmoTypeWithoutANewFrame() {
        val settings = LocalSettings(ui.activity.applicationContext)
        val rocket = MapMarker(Uv(.25, .5), MarkerKind.ROCKET, MarkerSide.AMMO, link = true)
        val bomb = rocket.copy(point = Uv(.75, .5), kind = MarkerKind.BOMB)
        runtime.value = runtime.value.copy(markers = listOf(rocket, bomb))
        show(700, 360, 1f, settings)

        // 1 dp = 1 pixel. Measure each yellow silhouette on its own half of the same map.
        fun heights(): Pair<Int, Int> {
            val pixels = ui.onNodeWithTag("battle-canvas").captureToImage().toPixelMap()
            val middle = pixels.width / 2
            fun height(xs: IntRange) = (pixels.height / 2 - 30..pixels.height / 2 + 30).count { y ->
                xs.any { x -> pixels[x, y].let { it.red - it.blue > .10f } }
            }
            return height(0 until middle) to height(middle until pixels.width)
        }
        val initial = heights()
        assertEquals(18f, initial.first.toFloat(), 2f)
        assertEquals(18f, initial.second.toFloat(), 2f)
        ui.runOnIdle {
            assertTrue(settings.change { it.copy(info = it.info.copy(rockets = it.info.rockets.copy(iconSize = 48))) })
        }
        val enlarged = heights()
        assertEquals(48f, enlarged.first.toFloat(), 2f)
        assertEquals(initial.second, enlarged.second)
        ui.runOnIdle {
            assertTrue(settings.change { it.copy(info = it.info.copy(bombs = it.info.bombs.copy(iconSize = 10))) })
        }
        val reduced = heights()
        assertEquals(enlarged.first, reduced.first)
        assertEquals(10f, reduced.second.toFloat(), 2f)
    }

    private fun checkHeartbeat() {
        val initial = canvas()
        val recovering = "心跳恢复中 · 正式流继续接收"
        ui.runOnIdle { link.value = link.value.copy(label = recovering, heartbeat = false) }
        ui.onNodeWithText(recovering).assertIsDisplayed()
        assertEquals(initial, canvas())
        ui.runOnIdle { link.value = link.value.copy(stale = true) }
        ui.onNodeWithText("数据已过期 · 保留末帧").assertIsDisplayed()
        assertEquals(initial, canvas())
        ui.runOnIdle { link.value = LinkStatus(label = "正式流", active = true, heartbeat = true) }
        assertEquals(initial, canvas())
    }

    private fun checkActions() {
        for (name in listOf("陆空切换", "复位", "地图设置", "地图库")) {
            ui.onNodeWithText(name).performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        }
        ui.onNodeWithText("8111").performClick()
        ui.onNodeWithText("数据链").performClick()
        ui.runOnIdle { assertEquals(listOf("swap", "reset", "MapSettings", "Library", "Game", "Link"), actions) }
    }

    private fun checkLandscape(width: Int, height: Int, scale: Float) {
        show(width, height, scale)
        val rect = canvas()
        assertEquals(height.toFloat(), rect.height, 1f)
        assertTrue(rect.width >= rect.height)
        val normal = ui.onNodeWithText(runtime.value.message).assertIsDisplayed().fetchSemanticsNode()
        assertTrue(normal.boundsInRoot.left >= rect.right)
        checkHeartbeat()
        val warning = "该地图未配置坐标参数，不叠加数据链"
        ui.runOnIdle { runtime.value = runtime.value.copy(message = warning, projectionAllowed = false,
            problem = "目标底图无法加载，已恢复可用地图来源", sourceScene = null) }
        val text = ui.onNodeWithText(warning, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        assertTrue(text.fetchSemanticsNode().boundsInRoot.left >= rect.right)
        ui.onNodeWithText("未匹配", substring = true).assertExists()
        checkActions()
        assertEquals(rect, canvas())
    }

    @Test fun landscapeKeepsTheFullAvailableHeight() = checkLandscape(700, 360, 1f)

    @Test fun largeTextAndScrollableWarningsNeverCoverOrResizeTheMap() = checkLandscape(600, 280, 1.5f)

    @Test fun portraitKeepsTheMapBetweenTheStatusAndActionsDuringRecovery() {
        show(360, 640, 1.5f)
        val rect = canvas()
        assertTrue(rect.height >= rect.width)
        assertTrue(ui.onNodeWithText(runtime.value.message).fetchSemanticsNode().boundsInRoot.bottom <= rect.top)
        assertTrue(ui.onNodeWithText("复位").fetchSemanticsNode().boundsInRoot.top >= rect.bottom)
        checkHeartbeat()
        checkActions()
    }
}
