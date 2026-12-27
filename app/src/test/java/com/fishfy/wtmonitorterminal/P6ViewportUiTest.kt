package com.fishfy.wtmonitorterminal

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.fishfy.wtmonitorterminal.data.game.GameStatus
import com.fishfy.wtmonitorterminal.data.link.LinkStatus
import com.fishfy.wtmonitorterminal.data.maps.MapLibraryState
import com.fishfy.wtmonitorterminal.data.maps.MapRuntimeState
import com.fishfy.wtmonitorterminal.domain.PlayerDirectory
import com.fishfy.wtmonitorterminal.settings.LinkConfig
import com.fishfy.wtmonitorterminal.settings.Preferences
import com.fishfy.wtmonitorterminal.ui.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31], qualifiers = "w1200dp-h1300dp-port-mdpi")
class P6ViewportUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val size = mutableStateOf(IntSize(300, 376))
    private val scale = mutableStateOf(2f)
    private val prefs = Preferences(link = LinkConfig("link.invalid", 1, "0".repeat(32), false, null))
    private val link = LinkStatus(active = true, stale = true)
    private val error = "无法加载所选地图，已恢复原图，请检查已安装的地图资源。"
    private var viewport = IntSize.Zero
    private var opened: Detail? = null

    // The size is the space left after navigation and insets. No test settings are saved or applied.
    private fun show(width: Int, height: Int, content: @Composable () -> Unit) {
        ui.runOnIdle {
            size.value = IntSize(width, height)
            ui.activity.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale.value)) {
                    TerminalTheme(false) {
                        Box(Modifier.size(size.value.width.dp, size.value.height.dp)) { content() }
                    }
                }
            }
        }
    }

    private fun battle(width: Int, height: Int) {
        val image = Bitmap.createBitmap(240, 120, Bitmap.Config.ARGB_8888)
        val runtime = mutableStateOf(MapRuntimeState(image = image, pairedMapAvailable = true,
            message = "该地图未配置坐标参数，不叠加数据链", problem = error, eta = "预计结束 12:34"))
        val folded = mutableStateOf(false)
        show(width, height) {
            BattleMapLayout(prefs.copy(info = prefs.info.copy(collapsed = folded.value)), GameStatus(),
                link, runtime.value, { opened = it }, {}, {}, {},
                viewport = { w, h -> viewport = IntSize(w, h) },
                quick = { runtime.value = runtime.value.copy(quickActive = it) },
                collapse = { folded.value = it })
        }
    }

    private fun canvas() = ui.onNodeWithTag("battle-canvas").assertIsDisplayed().fetchSemanticsNode().let {
        assertEquals(viewport.width.toFloat(), it.boundsInRoot.width, 1f)
        assertEquals(viewport.height.toFloat(), it.boundsInRoot.height, 1f)
        val region = it.config[BattleCanvasVisibleMap]
        assertEquals(0.0, region.left, 1e-6)
        assertEquals(0.0, region.top, 1e-6)
        assertEquals(1.0, region.right, 1e-6)
        assertEquals(1.0, region.bottom, 1e-6)
        it.boundsInRoot
    }

    private fun reach(label: String) = ui.onNodeWithText(label).performScrollTo().assertIsDisplayed()

    @Test fun windowActionsStayReachableAtAllPlannedSizesAndFontScales() {
        battle(300, 376)
        for (window in listOf(IntSize(300, 376), IntSize(360, 184), IntSize(700, 360), IntSize(1120, 760))) {
            for (font in listOf(1f, 1.5f, 2f)) {
                ui.runOnIdle { size.value = window; scale.value = font }
                val before = canvas()
                if (window.width > window.height) assertTrue(before.width >= window.width / 2f)
                else assertTrue(before.height >= 140f)
                for (label in listOf("全屏", "收起功能栏")) {
                    ui.onNodeWithContentDescription(label).performScrollTo().assertIsDisplayed()
                        .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
                }
                reach(error)
                assertEquals(before, canvas())
            }
        }
    }

    @Test fun narrowPortraitKeepsAnIndependentCanvasBetweenWarningsAndShortcuts() {
        battle(300, 376)
        val expanded = canvas()
        assertTrue(expanded.height >= 140f)
        assertTrue(reach(error).fetchSemanticsNode().boundsInRoot.bottom <= expanded.top)
        reach("预计结束 12:34")
        reach("数据链").performClick()
        assertEquals(Detail.Link, opened)
        reach("快捷信息").assertHeightIsAtLeast(48.dp).performClick().assertIsSelected()
        reach("地图显示").performClick()
        assertEquals(Detail.MapDisplay, opened)
        assertEquals(expanded, canvas())
        reach("折叠").performClick()
        assertTrue(canvas().height > expanded.height)
        reach("展开").performClick()
        reach("快捷信息").assertIsSelected()
    }

    @Test fun shortLandscapeAndTabletResizeKeepActionsToTheRightAndReturnSpaceWhenFolded() {
        battle(360, 184)
        for (window in listOf(IntSize(360, 184), IntSize(1120, 760))) {
            ui.runOnIdle { size.value = window }
            val expanded = canvas()
            assertEquals(window.height.toFloat(), expanded.height, 1f)
            assertTrue(expanded.width >= window.width / 2f)
            reach("数据已过期 · 保留末帧")
            val button = reach("快捷信息").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
            assertTrue(button.fetchSemanticsNode().boundsInRoot.left >= expanded.right)
            reach("地图库").performClick()
            assertEquals(Detail.Library, opened)
            assertEquals(expanded, canvas())
            reach("折叠").performClick()
            assertTrue(canvas().width > expanded.width)
            reach("展开").performClick()
            assertEquals(expanded, canvas())
        }
    }

    @Test fun multilineErrorsCannotHideTheLibraryOnAShortWaitingScreen() {
        show(440, 208) {
            WaitingMapLayout(prefs, GameStatus(), link, error, MapLibraryState(loading = false)) { opened = it }
        }
        reach(error)
        reach("打开地图库").performClick()
        assertEquals(Detail.Library, opened)
    }

    @Test fun narrowRosterLeavesRoomForThePlayerAndStillOpensTheMarkMenu() {
        val directory = PlayerDirectory().apply {
            accept(rosterFrame(1, testWing), 1, 100, "", emptySet())
        }
        show(280, 440) {
            PlayersContent(directory, LinkStatus(active = true, label = "正式流", count = 12345678),
                Preferences(), {}, {}, {}, {})
        }
        ui.onNodeWithTag("players-list").performScrollToNode(hasText("更多"))
        ui.onNodeWithText("Wing Man", useUnmergedTree = true).assertWidthIsAtLeast(100.dp)
        reach("更多").performClick()
        reach("标记").performClick()
        ui.runOnIdle { assertTrue(directory.hasMarks) }
    }
}
