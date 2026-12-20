package com.fishfy.wtmonitorterminal

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.fishfy.wtmonitorterminal.domain.*
import com.fishfy.wtmonitorterminal.settings.LinkEffects
import com.fishfy.wtmonitorterminal.ui.MapSymbols
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Exercise the production native symbol renderer, not just the projected marker list. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31])
class P4IntegrationTest {
    private val symbols = MapSymbols()
    private val center = Uv(.5, .5)
    private val enemy = MapMarker(center, MarkerKind.PLAYER, MarkerSide.ENEMY, link = true)

    private fun draw(marker: MapMarker, time: Long = 0L, air: Boolean = false,
                     effects: LinkEffects = LinkEffects(), camera: Camera = Camera()): Bitmap {
        val image = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val view = MapViewport(256, 256, 256, 256, camera)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(image.asImageBitmap()), Size(256f, 256f)) {
            symbols.draw(this, listOf(marker), time, effects, air, view) {
                Offset(view.x(it.u).toFloat(), view.y(it.v).toFloat())
            }
        }
        return image
    }

    @Test fun outsideArrowUsesVisibleEdgeWithoutLabelAndDisappearsWhenDisabled() {
        val target = enemy.copy(point = Uv(1.4, .5), edge = true, label = "Enemy", marked = true)
        val right = draw(target)
        assertTrue(Color.red(right.getPixel(244, 128)) > 200)
        assertTrue(right.sameAs(draw(target.copy(label = "", marked = false))))
        assertTrue(draw(target.copy(edge = false)).sameAs(Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)))
        val top = draw(target.copy(point = Uv(.5, .2)), camera = Camera(zoom = 2.0))
        assertTrue(Color.red(top.getPixel(128, 12)) > 200)
        assertEquals(0, top.getPixel(244, 128))
    }

    @Test fun interpolationStopsAtDestinationAndGhostDoesNotLeakOpacityOrText() {
        val moving = enemy.copy(point = Uv(.75, .5), from = Uv(.25, .5), started = 1000)
        assertEquals(draw(enemy).getPixel(128, 128), draw(moving, 1000).getPixel(64, 128))
        assertTrue(draw(enemy).sameAs(draw(moving, 1050)))
        assertTrue(draw(moving, 1100).sameAs(draw(moving, 5000)))
        assertTrue(Color.red(draw(moving, 1100).getPixel(192, 128)) > 200)
        val ghost = enemy.copy(ghost = true, ghostOpacity = .25f)
        val faded = draw(ghost)
        assertTrue(faded.sameAs(draw(ghost.copy(label = "Do not draw"))))
        assertTrue(Color.alpha(faded.getPixel(128, 128)) in 62..64)
        assertEquals(255, Color.alpha(draw(enemy).getPixel(128, 128)))
    }

    @Test fun headingAndCrosshairAreSeparateFromIconAndSquadOnlyTintsTheIcon() {
        val friend = MapMarker(center, MarkerKind.UNIT, MarkerSide.FRIEND)
        val north = draw(friend.copy(heading = 0f))
        val east = draw(friend.copy(heading = 90f))
        assertTrue(Color.blue(north.getPixel(128, 116)) > 180)
        assertEquals(0, east.getPixel(128, 116))
        assertTrue(Color.blue(east.getPixel(140, 128)) > 180)
        assertEquals(north.getPixel(128, 128), east.getPixel(128, 128))
        val marked = draw(friend.copy(link = true, squad = true, marked = true))
        assertEquals(Color.rgb(57, 217, 33), marked.getPixel(128, 128))
        val sight = marked.getPixel(128, 117)
        assertTrue(Color.red(sight) > 230 && Color.green(sight) > 155 && Color.blue(sight) < 100)
    }

    @Test fun spawnAlphaFollowsTheDisplayedMapNotThePreviousDraw() {
        val spawn = MapMarker(center, MarkerKind.SPAWN, MarkerSide.FRIEND)
        val effects = LinkEffects(groundOpacity = 20, airOpacity = 80)
        val ground = draw(spawn, effects = effects)
        val air = draw(spawn, effects = effects, air = true)
        assertTrue(Color.alpha(ground.getPixel(128, 128)) in 48..55)
        assertTrue(Color.alpha(air.getPixel(128, 128)) in 200..208)
        assertTrue(ground.sameAs(draw(spawn, effects = effects)))
    }
}
