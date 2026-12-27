package com.fishfy.wtmonitorterminal

import android.graphics.Bitmap
import android.view.WindowManager
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import com.fishfy.wtmonitorterminal.data.game.GameStatus
import com.fishfy.wtmonitorterminal.data.game.Geometry
import com.fishfy.wtmonitorterminal.data.game.LiveMap
import com.fishfy.wtmonitorterminal.data.game.Point
import com.fishfy.wtmonitorterminal.domain.Camera
import com.fishfy.wtmonitorterminal.settings.LocalSettings
import com.fishfy.wtmonitorterminal.settings.MapWindowOptions
import com.fishfy.wtmonitorterminal.settings.Orientation
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31], qualifiers = "w420dp-h860dp-port-mdpi")
class MapWindowUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val model get() = ViewModelProvider(ui.activity)[TerminalModel::class.java]
    private fun canvas() = ui.onNodeWithTag("battle-canvas")
    private fun navigation() = ui.onNode(hasText("玩家") and hasClickAction())
    private fun back() = ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
    private fun saved() = LocalSettings(ui.activity).mapWindow
    private fun bars() = ui.activity.window.run { WindowCompat.getInsetsController(this, decorView) }

    // An offline, unrecognized image is enough. No connection, geometry or player is required.
    private fun showImage() = ui.runOnIdle {
        val g = Geometry(1, 1, Point(0.0, 0.0), Point(100.0, 100.0), Point(0.0, 100.0),
            Point(10.0, 10.0), Point(100.0, 100.0))
        val image = Bitmap.createBitmap(240, 120, Bitmap.Config.ARGB_8888)
        model.mapRuntime.updateGame(GameStatus(info = g, map = LiveMap(g, image, byteArrayOf(), false)))
    }

    private fun checkLayouts(wide: Boolean) {
        val original = ui.runOnIdle { model }
        val settings = original.settings
        val camera = Camera(zoom = 2.0)
        ui.runOnIdle { settings.change { it.copy(orientation = Orientation.System) } }
        showImage()
        ui.runOnIdle { original.mapRuntime.setCamera(camera) }
        navigation().assertIsDisplayed()
        val normal = canvas().fetchSemanticsNode().boundsInRoot
        ui.runOnIdle { settings.setMapFullscreen(true) }
        navigation().assertDoesNotExist()
        ui.onNodeWithText("快捷信息").assertExists()
        val full = canvas().fetchSemanticsNode().boundsInRoot
        assertTrue(if (wide) full.width > normal.width else full.height > normal.height)
        ui.runOnIdle { settings.setMapPanelsHidden(true) }
        ui.onNodeWithText("快捷信息").assertDoesNotExist()
        ui.onNodeWithText("8111").assertDoesNotExist()
        val pure = canvas().fetchSemanticsNode().boundsInRoot
        assertTrue(if (wide) pure.width > full.width else pure.height > full.height)
        assertEquals(ui.onRoot().fetchSemanticsNode().boundsInRoot, pure)
        assertEquals(MapWindowOptions(true, true), saved())
        back()
        navigation().assertIsDisplayed()
        ui.onNodeWithText("快捷信息").assertDoesNotExist()
        assertEquals(MapWindowOptions(false, true), saved())
        back()
        assertEquals(normal, canvas().fetchSemanticsNode().boundsInRoot)
        assertEquals(MapWindowOptions(), saved())
        // Reverse the order and leave fullscreen on while restoring only the panels.
        ui.runOnIdle { settings.setMapPanelsHidden(true) }
        navigation().assertIsDisplayed()
        ui.onNodeWithText("快捷信息").assertDoesNotExist()
        ui.runOnIdle { settings.setMapFullscreen(true) }
        assertEquals(pure, canvas().fetchSemanticsNode().boundsInRoot)
        ui.runOnIdle { settings.setMapPanelsHidden(false) }
        assertEquals(full, canvas().fetchSemanticsNode().boundsInRoot)
        navigation().assertDoesNotExist()
        back()
        assertEquals(normal, canvas().fetchSemanticsNode().boundsInRoot)
        ui.runOnIdle {
            assertSame(original, model)
            assertEquals(camera, model.mapRuntime.state.value.camera)
            assertTrue(settings.value.fullMap)
            assertFalse(settings.value.info.collapsed)
        }
    }

    @Test fun portraitBackRestoresBottomNavigationBeforePanels() = checkLayouts(wide = false)

    @Test fun everyWindowCombinationSurvivesRecreationAndAnImageGap() {
        for (full in listOf(false, true)) for (hidden in listOf(false, true)) {
            val expected = MapWindowOptions(full, hidden)
            ui.runOnIdle {
                model.mapRuntime.updateGame(GameStatus())
                model.settings.setMapFullscreen(full)
                model.settings.setMapPanelsHidden(hidden)
            }
            ui.activityRule.scenario.recreate()
            ui.onNodeWithText("打开地图库").assertIsDisplayed()
            navigation().assertIsDisplayed()
            assertEquals(expected, saved())
            showImage()
            if (full) navigation().assertDoesNotExist() else navigation().assertIsDisplayed()
            if (hidden) ui.onNodeWithText("8111").assertDoesNotExist()
            else action(if (full) "退出全屏" else "全屏").performScrollTo().assertIsDisplayed()
            assertEquals(expected, saved())
        }
    }

    @Test fun anIdleTimeoutCannotDropAHeldButtonOrResurrectAPreviousMapTap() {
        showImage()
        ui.runOnIdle { model.settings.setMapPanelsHidden(true) }
        canvas().performSemanticsAction(SemanticsActions.OnClick)
        ui.mainClock.advanceTimeBy(3800)
        action("全屏").performTouchInput { down(center) }
        ui.mainClock.advanceTimeBy(600)
        action("全屏").assertIsDisplayed().performTouchInput { up() }
        assertEquals(MapWindowOptions(true, true), saved())
        action("退出全屏").assertDoesNotExist()
        canvas().performTouchInput { click() }
        back()
        ui.mainClock.advanceTimeBy(500)
        action("全屏").assertDoesNotExist()
        canvas().performTouchInput { click() }
        navigation().performClick()
        ui.mainClock.advanceTimeBy(500)
        back()
        action("全屏").assertDoesNotExist()
        canvas().performTouchInput { click() }
        ui.runOnIdle { model.mapRuntime.updateGame(GameStatus()) }
        showImage()
        ui.mainClock.advanceTimeBy(500)
        action("全屏").assertDoesNotExist()
    }

    private fun action(label: String) = ui.onNodeWithContentDescription(label)

    @Test fun collapsedMapsHaveExactlyTwoTemporaryActionsAndDoNotStealDoubleTaps() {
        showImage()
        action("收起功能栏").performScrollTo().performClick()
        val before = canvas().fetchSemanticsNode().boundsInRoot
        action("全屏").assertDoesNotExist()
        canvas().performTouchInput { click() }
        ui.mainClock.advanceTimeBy(400)
        action("全屏").assertIsDisplayed()
        action("展开功能栏").assertIsDisplayed()
        assertEquals(before, canvas().fetchSemanticsNode().boundsInRoot)
        action("全屏").performTouchInput { click() }
        action("退出全屏").assertDoesNotExist()
        navigation().assertDoesNotExist()
        ui.runOnIdle { model.mapRuntime.setCamera(Camera(zoom = 3.0)) }
        canvas().performTouchInput { doubleClick() }
        ui.mainClock.advanceTimeBy(500)
        action("退出全屏").assertDoesNotExist()
        ui.runOnIdle { assertEquals(Camera(), model.mapRuntime.state.value.camera) }
        canvas().performSemanticsAction(SemanticsActions.OnClick)
        action("退出全屏").assertIsDisplayed()
        canvas().performTouchInput { click() }
        ui.mainClock.advanceTimeBy(500)
        action("退出全屏").assertDoesNotExist()
        canvas().performSemanticsAction(SemanticsActions.OnClick)
        ui.mainClock.advanceTimeBy(4100)
        action("展开功能栏").assertDoesNotExist()
        canvas().performSemanticsAction(SemanticsActions.OnClick)
        action("展开功能栏").performClick()
        action("退出全屏").performScrollTo().performClick()
        assertEquals(MapWindowOptions(), saved())
    }

    @Test fun interruptedTapsDragsAndLostFocusNeverOpenTheOverlay() {
        showImage()
        ui.runOnIdle { model.settings.setMapPanelsHidden(true) }
        canvas().performTouchInput {
            click()
            advanceEventTime(90)
            down(center)
            moveBy(androidx.compose.ui.geometry.Offset(50f, 0f))
            up()
        }
        ui.mainClock.advanceTimeBy(500)
        action("全屏").assertDoesNotExist()
        canvas().performTouchInput { longClick() }
        ui.mainClock.advanceTimeBy(500)
        action("全屏").assertDoesNotExist()
        canvas().performTouchInput { click() }
        ui.runOnIdle { ui.activity.onWindowFocusChanged(false) }
        ui.mainClock.advanceTimeBy(500)
        action("全屏").assertDoesNotExist()
        canvas().performSemanticsAction(SemanticsActions.OnClick)
        action("全屏").assertIsDisplayed()
        ui.runOnIdle { ui.activity.onWindowFocusChanged(false) }
        action("全屏").assertDoesNotExist()
    }

    @Test @Config(sdk = [35], qualifiers = "w860dp-h420dp-land-mdpi")
    fun landscapeBackRestoresSideNavigationBeforePanels() = checkLayouts(wide = true)

    @Test fun aMissingImageAndDetailsSuspendBothChoicesWithoutForgettingThem() {
        val original = ui.runOnIdle { model }
        val initialBars = bars().systemBarsBehavior
        ui.runOnIdle {
            original.settings.setMapPanelsHidden(true)
            original.settings.setMapFullscreen(true)
        }
        navigation().assertIsDisplayed()
        ui.onNodeWithText("打开地图库").performClick()
        ui.onNodeWithText("在线更新").performClick()
        showImage()
        ui.onNodeWithText("检查更新").assertExists()
        assertEquals(initialBars, bars().systemBarsBehavior)
        back()
        ui.onNodeWithText("地图库").assertIsDisplayed()
        back()
        canvas().assertIsDisplayed()
        navigation().assertDoesNotExist()
        ui.activityRule.scenario.recreate()
        canvas().assertIsDisplayed()
        navigation().assertDoesNotExist()
        ui.onNodeWithText("快捷信息").assertDoesNotExist()
        ui.runOnIdle {
            assertSame(original, model)
            model.mapRuntime.updateGame(GameStatus())
        }
        navigation().assertIsDisplayed()
        ui.onNodeWithText("打开地图库").assertIsDisplayed()
        assertEquals(initialBars, bars().systemBarsBehavior)
        assertEquals(MapWindowOptions(true, true), saved())
        showImage()
        navigation().assertDoesNotExist()
        ui.onNodeWithText("快捷信息").assertDoesNotExist()
        canvas().assertIsDisplayed()
    }

    @Test fun editorAndTabHandleBackBeforeTheMapAndTheOldQuickFoldIsIndependent() {
        ui.runOnIdle {
            model.settings.change { it.copy(info = it.info.copy(collapsed = true)) }
            model.settings.setMapPanelsHidden(true)
        }
        showImage()
        navigation().performClick()
        ui.onNodeWithText("本人昵称").performClick()
        ui.onNodeWithText("取消").assertIsDisplayed()
        back()
        ui.onNodeWithText("取消").assertDoesNotExist()
        navigation().assertIsSelected()
        back()
        canvas().assertIsDisplayed()
        ui.onNodeWithText("展开").assertDoesNotExist()
        assertEquals(MapWindowOptions(false, true), saved())
        back()
        ui.onNodeWithText("展开").assertIsDisplayed()
        ui.onNodeWithText("快捷信息").assertDoesNotExist()
        assertTrue(LocalSettings(ui.activity).value.info.collapsed)
    }

    @Test fun immersiveBehaviorIsLimitedToTheResumedMapAndRestoredAfterDetails() {
        val normal = bars().systemBarsBehavior
        val transient = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        val awake = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        showImage()
        ui.runOnIdle {
            model.settings.change { it.copy(keepAwake = true) }
            model.settings.setMapFullscreen(true)
        }
        navigation().assertDoesNotExist()
        assertEquals(transient, bars().systemBarsBehavior)
        ui.runOnIdle {
            ui.activity.onWindowFocusChanged(false)
            ui.activity.onWindowFocusChanged(true)
            model.settings.change { it.copy(light = true) }
        }
        ui.waitForIdle()
        assertTrue(bars().isAppearanceLightStatusBars && bars().isAppearanceLightNavigationBars)
        assertEquals(MapWindowOptions(true, false), saved())
        ui.onNodeWithText("地图库").performScrollTo().performClick()
        ui.onNodeWithText("在线更新").assertExists()
        assertEquals(normal, bars().systemBarsBehavior)
        assertEquals(0, ui.activity.window.attributes.flags and awake)
        back()
        canvas().assertIsDisplayed()
        assertEquals(transient, bars().systemBarsBehavior)
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        assertEquals(normal, bars().systemBarsBehavior)
        assertEquals(0, ui.activity.window.attributes.flags and awake)
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        navigation().assertDoesNotExist()
        assertEquals(transient, bars().systemBarsBehavior)
        assertEquals(awake, ui.activity.window.attributes.flags and awake)
        back()
        navigation().assertIsDisplayed()
        assertEquals(normal, bars().systemBarsBehavior)
        assertTrue(bars().isAppearanceLightStatusBars && bars().isAppearanceLightNavigationBars)
        assertEquals(MapWindowOptions(), saved())
    }
}
