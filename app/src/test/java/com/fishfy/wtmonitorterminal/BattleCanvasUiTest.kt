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
import com.fishfy.wtmonitorterminal.domain.MapGrid
import com.fishfy.wtmonitorterminal.domain.MapMarker
import com.fishfy.wtmonitorterminal.domain.MapViewport
import com.fishfy.wtmonitorterminal.domain.MarkerKind
import com.fishfy.wtmonitorterminal.domain.MarkerSide
import com.fishfy.wtmonitorterminal.domain.Uv
import com.fishfy.wtmonitorterminal.domain.VisibleMap
import com.fishfy.wtmonitorterminal.ui.BattleCanvas
import com.fishfy.wtmonitorterminal.ui.BattleCanvasCamera
import com.fishfy.wtmonitorterminal.ui.BattleCanvasCropped
import com.fishfy.wtmonitorterminal.ui.BattleCanvasVisibleMap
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
class BattleCanvasUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private val camera = mutableStateOf(Camera())
    private val cropped = mutableStateOf(false)
    private val dimensions = mutableStateOf(400 to 400)
    private val frame = mutableStateOf(0)
    private val updates = mutableListOf<Camera>()
    private val grid = MapGrid(.625, .125, .875, .625, Uv(.625, .125), Uv(.0625, .125))

    private fun canvas() = ui.onNodeWithTag("battle-canvas")
    private fun effectiveCamera() = canvas().fetchSemanticsNode().config[BattleCanvasCamera]
    private fun visible() = canvas().fetchSemanticsNode().config[BattleCanvasVisibleMap]
    private fun near(expected: Double, actual: Double, delta: Double = 1e-6) =
        assertEquals(expected, actual, delta)

    private fun show(initial: Camera = Camera(), crop: Boolean = false) {
        camera.value = initial
        cropped.value = crop
        val image = Bitmap.createBitmap(800, 400, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.rgb(60, 110, 80))
        }
        // Replacing this activity's content avoids a second test activity or manifest entry.
        ui.runOnIdle {
            ui.activity.setContent {
                val currentFrame = frame.value
                BattleCanvas(image, grid, camera.value, { next ->
                    updates += next
                    camera.value = next
                }, listOf(MapMarker(Uv(.5 + currentFrame * .001, .5), MarkerKind.DOT, MarkerSide.FRIEND)),
                    Modifier.size(dimensions.value.first.dp, dimensions.value.second.dp), crop = cropped.value)
            }
        }
        canvas().assertIsDisplayed().assertContentDescriptionEquals("战场地图")
    }

    private fun viewport(value: Camera = effectiveCamera()): MapViewport {
        val size = canvas().fetchSemanticsNode().size
        return MapViewport(size.width, size.height, 800, 400, value, grid.takeIf { cropped.value })
    }

    @Test fun gridIsAnOverlayUntilCropIsEnabledAndResetFitsItsOffsetCenter() {
        show()
        assertEquals(Camera(), effectiveCamera())
        assertEquals(VisibleMap(0.0, 0.0, 1.0, 1.0), visible())
        canvas().assert(SemanticsMatcher.expectValue(BattleCanvasCropped, false))
        ui.runOnIdle { cropped.value = true }
        assertEquals(Camera(.75, .375), effectiveCamera())
        assertEquals(VisibleMap(.625, .125, .875, .625), visible())
        canvas().assert(SemanticsMatcher.expectValue(BattleCanvasCropped, true))
        near(0.0, viewport().x(grid.left))
        near(400.0, viewport().x(grid.right))
    }

    @Test fun singleFingerDragContinuesAcrossRecompositionsAndStopsAtImageEdges() {
        show(Camera(zoom = 4.0))
        canvas().performTouchInput {
            down(center)
            moveBy(Offset(50f, 0f))
        }
        val first = effectiveCamera()
        assertTrue(first.cu < .5)
        ui.runOnIdle { frame.value++ }
        canvas().performTouchInput {
            moveBy(Offset(40f, 20f))
            up()
        }
        val next = effectiveCamera()
        assertTrue(next.cu < first.cu)
        assertTrue(next.cv < first.cv)
        near(4.0, next.zoom)
        canvas().performTouchInput { swipe(center, Offset(width * .98f, height * .98f)) }
        val view = viewport()
        assertTrue(view.x(0.0) <= 1e-6 && view.x(1.0) >= 400.0 - 1e-6)
        assertTrue(view.y(0.0) <= 1e-6 && view.y(1.0) >= 400.0 - 1e-6)
    }

    @Test fun pinchKeepsThePreviousFocusUnderTheTranslatedCentroid() {
        show(Camera(zoom = 2.0))
        val start = viewport()
        val anchor = start.uv(200.0, 200.0)
        canvas().performTouchInput {
            down(0, Offset(160f, 200f))
            down(1, Offset(240f, 200f))
            updatePointerTo(0, Offset(140f, 210f))
            updatePointerTo(1, Offset(300f, 210f))
            move()
            up(0)
            up(1)
        }
        val next = viewport()
        near(4.0, next.camera.zoom)
        near(220.0, next.x(anchor.u), 1e-4)
        near(210.0, next.y(anchor.v), 1e-4)
    }

    @Test fun addingAndRemovingPointersDoesNotJumpDuringASingleFingerDrag() {
        show(Camera(zoom = 4.0))
        canvas().performTouchInput {
            down(0, Offset(150f, 190f))
            moveBy(0, Offset(50f, 0f))
        }
        val dragged = effectiveCamera()
        val updateCount = updates.size
        canvas().performTouchInput { down(1, Offset(350f, 310f)) }
        assertEquals(dragged, effectiveCamera())
        assertEquals(updateCount, updates.size)
        ui.runOnIdle { frame.value++ }
        canvas().performTouchInput {
            updatePointerBy(0, Offset(20f, -10f))
            updatePointerBy(1, Offset(20f, -10f))
            move()
        }
        val twoPointers = effectiveCamera()
        near(dragged.zoom, twoPointers.zoom)
        assertTrue(twoPointers.cu < dragged.cu)
        canvas().performTouchInput { up(1) }
        assertEquals(twoPointers, effectiveCamera())
        canvas().performTouchInput {
            moveBy(0, Offset(-15f, 15f))
            up(0)
        }
        assertTrue(effectiveCamera().cu > twoPointers.cu)
    }

    @Test fun croppedDragStaysVisibleAndDoubleTapResetsWithoutADetectorConflict() {
        show(Camera(.75, .375, 4.0), crop = true)
        canvas().performTouchInput {
            swipe(Offset(30f, 30f), Offset(370f, 370f))
        }
        assertNotEquals(Camera(.75, .375, 4.0), effectiveCamera())
        val region = visible()
        assertTrue(region.left >= grid.left && region.right <= grid.right)
        assertTrue(region.top >= grid.top && region.bottom <= grid.bottom)
        canvas().performTouchInput { doubleClick(center) }
        assertEquals(Camera(), camera.value)
        assertEquals(Camera(.75, .375), effectiveCamera())
        assertEquals(VisibleMap(.625, .125, .875, .625), visible())
    }

    @Test fun resizingRecomputesTheViewWithoutOverwritingTheSavedFullImageCamera() {
        val saved = Camera(.7, .45, 3.0)
        show(saved, crop = true)
        ui.runOnIdle { dimensions.value = 300 to 500 }
        near(saved.cu, camera.value.cu)
        near(saved.cv, camera.value.cv)
        near(saved.zoom, camera.value.zoom)
        assertTrue(updates.isEmpty())
        ui.runOnIdle { dimensions.value = 500 to 300 }
        assertEquals(saved, camera.value)
        assertTrue(updates.isEmpty())
        val expected = viewport(saved).camera
        assertEquals(expected, effectiveCamera())
    }
}
