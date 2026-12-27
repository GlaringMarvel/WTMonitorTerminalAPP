package com.fishfy.wtmonitorterminal

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import com.fishfy.wtmonitorterminal.data.game.*
import com.fishfy.wtmonitorterminal.domain.Camera
import com.fishfy.wtmonitorterminal.settings.Orientation
import com.fishfy.wtmonitorterminal.settings.QuickPriority
import com.fishfy.wtmonitorterminal.ui.BattleCircleCenter
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], qualifiers = "w420dp-h860dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class P5TouchUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var model: TerminalModel
    private val state get() = model.mapRuntime.state.value
    private fun button() = ui.onNodeWithText("快捷信息")
    private fun map() = ui.onNodeWithTag("battle-canvas")
    private fun bounds() = map().fetchSemanticsNode().boundsInRoot
    private fun press() {
        val key = button().performScrollTo().fetchSemanticsNode().boundsInRoot.center
        ui.onRoot().performTouchInput { down(0, key) }
        button().assertIsSelected()
        assertTrue(state.quickActive)
    }

    private fun show(hold: Boolean) {
        ui.runOnIdle {
            model = ViewModelProvider(ui.activity)[TerminalModel::class.java]
            model.settings.change { it.copy(orientation = Orientation.System,
                info = it.info.copy(hold = hold, circleEnabled = true)) }
            val g = Geometry(1, 1, Point(0.0, 0.0), Point(100.0, 100.0), Point(0.0, 100.0),
                Point(10.0, 10.0), Point(100.0, 100.0))
            val image = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
            model.mapRuntime.updateGame(GameStatus(online = true, info = g, map = LiveMap(g, image, byteArrayOf())))
            model.mapRuntime.setCamera(Camera(zoom = 2.0))
        }
        map().assertIsDisplayed()
        button().assertIsNotSelected().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
    }

    @Test fun heldButtonDoesNotJoinTheOneOrTwoCanvasTouches() {
        show(true)
        val center = bounds().center
        val circle = map().fetchSemanticsNode().config[BattleCircleCenter]
        press()
        ui.onRoot().performTouchInput {
            down(1, center - Offset(100f, 0f))
            moveBy(1, Offset(40f, 0f))
        }
        button().assertIsSelected()
        val pan = state.camera
        assertTrue(pan.cu < .5)
        assertEquals(2.0, pan.zoom, 1e-6)
        ui.onRoot().performTouchInput {
            down(2, center + Offset(60f, 0f))
            updatePointerTo(1, center - Offset(120f, 0f))
            updatePointerTo(2, center + Offset(120f, 0f))
            move()
        }
        button().assertIsSelected()
        assertEquals(4.0, state.camera.zoom, 1e-5)
        assertEquals(pan.cu, state.camera.cu, 1e-5)
        ui.onRoot().performTouchInput { up(0) }
        button().assertIsNotSelected()
        ui.onRoot().performTouchInput { up(2); moveBy(1, Offset(30f, 0f)); up(1) }
        assertEquals(circle, map().fetchSemanticsNode().config[BattleCircleCenter])
        assertTrue(state.camera.cu < pan.cu)
        ui.onNodeWithText("复位").performClick()
        ui.runOnIdle { assertEquals(Camera(), state.camera) }
    }

    @Test fun cancellationDragOutFocusLossAndLeavingThePageAllReleaseTheHold() {
        show(true)
        press()
        ui.onRoot().performTouchInput { cancel() }
        button().assertIsNotSelected()
        press()
        ui.onRoot().performTouchInput { moveBy(0, Offset(0f, -100f)) }
        button().assertIsNotSelected()
        ui.onRoot().performTouchInput { up(0) }
        press()
        ui.runOnIdle { ui.activity.onWindowFocusChanged(false) }
        button().assertIsNotSelected()
        ui.runOnIdle { ui.activity.onWindowFocusChanged(true) }
        ui.onRoot().performTouchInput { up(0) }
        press()
        val players = ui.onNodeWithText("玩家").fetchSemanticsNode().boundsInRoot.center
        ui.onRoot().performTouchInput { down(1, players); up(1) }
        button().assertDoesNotExist()
        assertFalse(state.quickActive)
        ui.onRoot().performTouchInput { cancel() }
        ui.onNodeWithText("地图").performClick()
        button().assertIsNotSelected()
        press()
        ui.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        assertFalse(state.quickActive)
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        ui.onRoot().performTouchInput { cancel() }
        button().assertIsNotSelected()
    }

    @Test fun toggleSurvivesTabsAndRotationButNotBackgroundAndFoldReturnsCanvasSpace() {
        show(false)
        button().performClick().assertIsSelected()
        for (tab in listOf("玩家", "设置")) {
            ui.onNodeWithText(tab).performClick()
            ui.onNodeWithText("地图").performClick()
            button().assertIsSelected()
        }
        val expanded = bounds()
        ui.onNodeWithText("折叠").performScrollTo().performClick()
        button().assertDoesNotExist()
        assertTrue(bounds().height > expanded.height)
        ui.onNodeWithText("展开").performClick()
        button().assertIsSelected()
        ui.runOnIdle { RuntimeEnvironment.setQualifiers("w860dp-h420dp-land-mdpi") }
        ui.activityRule.scenario.recreate()
        button().performScrollTo().assertIsSelected()
        val widths = QuickPriority.entries.map { priority ->
            ui.runOnIdle { model.settings.change { it.copy(info = it.info.copy(priority = priority)) } }
            button().performScrollTo().assertHeightIsAtLeast(48.dp)
            bounds().width
        }
        assertTrue(widths.zipWithNext().all { (left, right) -> left > right })
        ui.onNodeWithText("折叠").performScrollTo().performClick()
        assertTrue(bounds().width > widths.first())
        ui.onNodeWithText("展开").performScrollTo().performClick()
        button().assertIsSelected()
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        assertFalse(state.quickActive)
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        button().performScrollTo().assertIsNotSelected()
    }

    @Test fun hidingAllPanelsReleasesAHoldButPreservesAToggle() {
        show(true)
        press()
        ui.runOnIdle { model.settings.setMapPanelsHidden(true) }
        button().assertDoesNotExist()
        assertFalse(state.quickActive)
        ui.onRoot().performTouchInput { cancel() }
        ui.runOnIdle {
            model.settings.change { it.copy(info = it.info.copy(hold = false)) }
            model.settings.setMapPanelsHidden(false)
        }
        button().performClick().assertIsSelected()
        ui.runOnIdle { model.settings.setMapPanelsHidden(true) }
        button().assertDoesNotExist()
        assertTrue(state.quickActive)
        ui.runOnIdle { model.settings.setMapPanelsHidden(false) }
        button().assertIsSelected()
    }

    @Test fun rotatingDuringAPressNeverRestoresThePressedState() {
        show(true)
        press()
        ui.runOnIdle { RuntimeEnvironment.setQualifiers("w860dp-h420dp-land-mdpi") }
        ui.activityRule.scenario.recreate()
        button().performScrollTo().assertIsNotSelected()
        assertFalse(state.quickActive)
        assertEquals(2.0, state.camera.zoom, 1e-6)
    }
}
