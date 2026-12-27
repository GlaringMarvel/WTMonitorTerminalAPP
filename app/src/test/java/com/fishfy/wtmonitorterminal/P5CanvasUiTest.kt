package com.fishfy.wtmonitorterminal

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.fishfy.wtmonitorterminal.domain.Camera
import com.fishfy.wtmonitorterminal.ui.BattleCanvas
import com.fishfy.wtmonitorterminal.ui.BattleCircleCenter
import com.fishfy.wtmonitorterminal.ui.BattleCanvasCamera
import com.fishfy.wtmonitorterminal.ui.FollowControls
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31], qualifiers = "w600dp-h900dp-port-mdpi")
class P5CanvasUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val camera = mutableStateOf(Camera(zoom = 2.0))
    private val probe = mutableStateOf<Offset?>(null)
    private val enabled = mutableStateOf(true)
    private val quick = mutableStateOf(false)
    private val dimensions = mutableStateOf(400 to 400)

    private fun canvas() = ui.onNodeWithTag("battle-canvas")
    private fun circle() = canvas().fetchSemanticsNode().config[BattleCircleCenter]

    private fun show(percent: Int = 15, follow: FollowControls? = null) {
        val image = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
        ui.runOnIdle {
            ui.activity.setContent {
                BattleCanvas(image, null, camera.value, { camera.value = it }, emptyList(),
                    Modifier.size(dimensions.value.first.dp, dimensions.value.second.dp),
                    quick = quick.value, circleEnabled = enabled.value, radiusPercent = percent,
                    circleCenter = probe.value, onCircle = { probe.value = it }, follow = follow)
            }
        }
        assertEquals(Offset(200f, 200f), circle())
    }

    @Test fun linkPinchUsesTheExtendedZoomLimitsAndEndsOnceAfterTheLastPointer() {
        var releases = 0
        var zoomEdits = 0
        val controls = FollowControls({ value, zoom ->
            camera.value = value
            if (zoom) zoomEdits++
        }, { releases++ }, { camera.value = Camera() }, {})
        show(follow = controls)
        canvas().performTouchInput { down(center); moveBy(Offset(35f, 0f)); up() }
        assertEquals(0, releases)
        camera.value = Camera(zoom = 30.0)
        canvas().performTouchInput {
            down(0, center - Offset(80f, 0f))
            down(1, center + Offset(80f, 0f))
            updatePointerTo(0, center - Offset(160f, 0f))
            updatePointerTo(1, center + Offset(160f, 0f))
            move()
            up(1)
        }
        assertEquals(50.0, canvas().fetchSemanticsNode().config[BattleCanvasCamera].zoom, 0.0)
        assertEquals(0, releases)
        canvas().performTouchInput { up(0) }
        assertEquals(1, releases)
        assertEquals(1, zoomEdits)
        camera.value = Camera(zoom = .25)
        canvas().performTouchInput { down(Offset(50f, 50f)); moveBy(Offset(50f, 50f)); up() }
        assertEquals(.25, canvas().fetchSemanticsNode().config[BattleCanvasCamera].zoom, 0.0)
        assertEquals(1, releases)
        canvas().performTouchInput { doubleClick() }
        assertEquals(Camera(), camera.value)
        assertEquals(1, zoomEdits)
    }

    @Test fun onlyTheInitialGripMovesTheCircleAndQuickChangesDoNotCancelIt() {
        show()
        canvas().performTouchInput {
            down(center + Offset(10f, 0f))
            moveBy(Offset(40f, -20f))
        }
        assertEquals(Offset(240f, 180f), circle())
        ui.runOnIdle { quick.value = true }
        canvas().performTouchInput { moveBy(Offset(20f, 20f)); up() }
        val moved = circle()
        assertEquals(Offset(260f, 200f), moved)
        assertEquals(Camera(zoom = 2.0), camera.value)

        canvas().performTouchInput {
            down(moved + Offset(40f, 0f)) // Inside the circle but outside its handle.
            moveTo(moved)
            moveBy(Offset(-30f, 15f))
            up()
        }
        assertEquals(moved, circle())
        assertTrue(camera.value.cu > .5 && camera.value.cv < .5)
    }

    @Test fun secondPointerTakesOverUntilLiftOrCancelWithoutJumping() {
        show()
        canvas().performTouchInput { down(0, center); moveBy(0, Offset(-40f, 0f)) }
        val moved = circle()
        canvas().performTouchInput { down(1, Offset(240f, 200f)) }
        assertEquals(Camera(zoom = 2.0), camera.value)
        canvas().performTouchInput {
            updatePointerTo(0, Offset(140f, 210f))
            updatePointerTo(1, Offset(300f, 210f))
            move()
        }
        assertEquals(moved, circle())
        val pinch = camera.value
        assertEquals(4.0, pinch.zoom, 1e-6)
        assertEquals(.5 - 20.0 / 1600, pinch.cu, 1e-6)
        assertEquals(.5 - 10.0 / 1600, pinch.cv, 1e-6)
        canvas().performTouchInput { up(1) }
        assertEquals(pinch, camera.value)
        canvas().performTouchInput { moveBy(0, Offset(25f, 0f)); cancel() }
        assertEquals(moved, circle())
        val pan = camera.value
        assertTrue(pan.cu < pinch.cu)
        canvas().performTouchInput { down(moved); moveBy(Offset(40f, 20f)); up() }
        assertEquals(moved + Offset(40f, 20f), circle())
        assertEquals(pan, camera.value)
    }

    @Test fun smallCircleLeavesRoomToPanAndDisabledHandleDoesNotIntercept() {
        show(percent = 5)
        canvas().performTouchInput { down(center + Offset(16f, 0f)); moveBy(Offset(-40f, 0f)); up() }
        assertEquals(Offset(200f, 200f), circle())
        val first = camera.value
        assertTrue(first.cu > .5)
        ui.runOnIdle { enabled.value = false }
        canvas().assert(SemanticsMatcher.keyNotDefined(BattleCircleCenter))
        canvas().performTouchInput { down(center); moveBy(Offset(40f, 0f)); up() }
        assertTrue(camera.value.cu < first.cu)
    }

    @Test fun resizeWritesBackOnlyTheClampedHandleNotTheCamera() {
        show()
        canvas().performTouchInput { down(center); moveTo(Offset(398f, 398f)); up() }
        assertEquals(Offset(376f, 376f), circle())
        ui.runOnIdle { dimensions.value = 320 to 360 }
        assertEquals(Offset(296f, 336f), circle())
        assertEquals(circle(), probe.value)
        ui.runOnIdle { dimensions.value = 400 to 400 }
        assertEquals(Offset(296f, 336f), circle())
        assertEquals(Camera(zoom = 2.0), camera.value)
        ui.runOnIdle { probe.value = null }
        assertEquals(Offset(200f, 200f), circle())
    }
}
