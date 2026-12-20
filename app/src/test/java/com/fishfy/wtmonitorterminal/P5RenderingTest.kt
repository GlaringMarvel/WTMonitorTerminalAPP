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
import com.fishfy.wtmonitorterminal.data.link.*
import com.fishfy.wtmonitorterminal.domain.*
import com.fishfy.wtmonitorterminal.settings.*
import com.fishfy.wtmonitorterminal.ui.MapSymbols
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31])
class P5RenderingTest {
    private val symbols = MapSymbols()
    private val center = Uv(.5, .5)
    private val target = MapMarker(center, MarkerKind.PLAYER, MarkerSide.ENEMY, link = true,
        vehicle = VehicleGlyph.FIGHTER)
    private val row = Entity(1, 1, 1, true, 0, 0, Vec3(500f, 150f, 500f), 0, Vec3(-500f, 0f, 0f),
        8, 1, 2f, "Pilot", "Vehicle-123", "exp_fighter")
    private val ammo = Munition(1, 1, 1, row.position, row.velocity!!, "Munition")

    private fun render(markers: List<MapMarker>, density: Float = 1f, effects: LinkEffects = LinkEffects(),
                       air: Boolean = false, quick: Boolean = false, circle: Offset? = null,
                       radius: Float = 30f, now: Long = 0L, camera: Camera = Camera(), size: Int = 256): Bitmap {
        val image = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val view = MapViewport(size, size, size, size, camera)
        CanvasDrawScope().draw(Density(density), LayoutDirection.Ltr, Canvas(image.asImageBitmap()),
            Size(size.toFloat(), size.toFloat())) {
            symbols.draw(this, markers, now, effects, air, view, quick, circle, radius) {
                Offset(view.x(it.u).toFloat(), view.y(it.v).toFloat())
            }
        }
        return image
    }

    @Test fun vehicleFillUsesSixToFortyEightDpAfterPersistenceRegardlessOfMapAndZoom() {
        for (density in listOf(1f, 2f)) for (flying in listOf(true, false)) {
            val glyph = if (flying) VehicleGlyph.FIGHTER else VehicleGlyph.TANK
            val marker = listOf(target.copy(vehicle = glyph))
            fun options(dp: Int) = if (flying) LinkEffects(airSize = dp) else LinkEffects(groundSize = dp)
            fun draw(dp: Int) = render(marker, density, options(dp))
            val normal = if (flying) 18 else 24
            assertTrue(draw(normal).sameAs(render(marker, density)))
            assertTrue(draw(5).sameAs(draw(6)))
            assertTrue(draw(49).sameAs(draw(48)))
            assertFalse(draw(6).sameAs(draw(12)))
            for (dp in listOf(6, 12, normal, 48)) {
                val saved = readLocalJson(Preferences(effects = options(dp)).toLocalJson()).effects
                val image = render(marker, density, saved, air = true, camera = Camera(zoom = 3.0))
                assertTrue(image.sameAs(draw(dp)))
                // Count red fill including partially covered tips, not the dark exterior outline.
                val red = (0 until image.width).filter { Color.red(image.getPixel(it, 127)) > 60 }
                val width = red.last() - red.first() + 1
                println("$glyph ${dp}dp density=$density fill=${width}px")
                assertEquals("$glyph @ $density", (dp * density).toInt(), width)
            }
        }
    }

    @Test fun circleUsesInterpolatedScreenPositionAndEmptyGroupSuppressesLegacyLabel() {
        val fields = FieldGroups(setOf(PlayerField.PLAYER), setOf(PlayerField.VEHICLE), emptySet())
        val marker = target.copy(label = "old label", info = playerInfo(row, null, true, fields, null, 0))
        val normal = render(listOf(marker))
        val quick = render(listOf(marker), quick = true)
        val plain = render(listOf(target))
        assertFalse(normal.sameAs(plain))
        assertFalse(quick.sameAs(plain))
        assertFalse(normal.sameAs(quick))
        val moving = marker.copy(from = Uv(.25, .5), point = Uv(.75, .5), started = 0L)
        fun movingAt(x: Float, radius: Float = 30f) = render(listOf(moving), quick = true,
            circle = Offset(x, 128f), radius = radius, now = 50L)
        assertTrue(plain.sameAs(movingAt(98f)))
        assertTrue(quick.sameAs(movingAt(97.9f)))
        assertTrue(quick.sameAs(movingAt(128f, 0f)))
        assertTrue(plain.sameAs(render(listOf(marker.copy(point = Uv(.375, .5))),
            circle = Offset(128f, 128f), camera = Camera(.375, .5, 2.0))))
    }

    @Test fun rocketAndBombRotateAndUseTheSameScreenCircleAsPlayers() {
        val fields = FieldGroups(setOf(AmmoField.MODEL), setOf(AmmoField.ALTITUDE), emptySet())
        val details = ammoInfo(ammo, null, true, AmmoOptions(fields = fields))
        for (kind in listOf(MarkerKind.ROCKET, MarkerKind.BOMB)) {
            val marker = MapMarker(center, kind, MarkerSide.AMMO, link = true, angle = 90f)
            val plain = render(listOf(marker))
            assertFalse(plain.sameAs(render(listOf(marker.copy(angle = 0f)))))
            val annotated = listOf(marker.copy(info = details))
            val quick = render(annotated, quick = true)
            assertFalse(quick.sameAs(plain))
            assertFalse(quick.sameAs(render(annotated)))
            assertTrue(plain.sameAs(render(annotated, quick = true, circle = Offset(128f, 128f))))
        }
    }

    @Test fun shieldTimeHeadingAndInterpolatedBarReachTheBitmapOnlyInTheirGroup() {
        val quick = setOf(PlayerField.HEADING, PlayerField.PROTECTION, PlayerField.RELOAD)
        val groups = FieldGroups(emptySet(), quick, emptySet())
        val old = playerInfo(row.copy(reload = 8), null, true, groups, null, 0)
        val info = playerInfo(row.copy(reload = 32), null, true, groups, old, 100)
        val marker = listOf(target.copy(info = info))
        assertTrue(render(listOf(target)).sameAs(render(marker)))
        val noTime = playerInfo(row.copy(reload = 32, superTime = null), null, true, groups, old, 100)
        val withoutTime = render(listOf(target.copy(info = noTime)), quick = true, now = 100)
        fun hasInk(image: Bitmap, xs: IntRange, ys: IntRange, color: Int) =
            ys.any { y -> xs.any { x -> image.getPixel(x, y) == color } }
        fun hasGoldText(image: Bitmap) = (118..138).any { y -> (152..197).any { x ->
            val c = image.getPixel(x, y)
            Color.red(c) > 140 && Color.green(c) > 100 && Color.blue(c) < 110
        } }
        val gold = 0xFFFFD45C.toInt()
        // Shield and remaining protection time share a colour; check them independently.
        assertTrue(hasInk(withoutTime, 113..142, 112..145, gold))
        assertFalse(hasGoldText(withoutTime))
        for ((time, width) in listOf(100L to 12, 175L to 24, 250L to 36, 1000L to 36)) {
            val image = render(marker, quick = true, now = time)
            assertEquals(width, (0..255).count { image.getPixel(it, 149) == 0xFF4ADE80.toInt() })
            assertTrue(hasInk(image, 113..142, 112..145, gold))
            assertTrue(hasInk(image, 142..145, 126..129, 0xFFF2FBFF.toInt()))
            assertTrue(hasGoldText(image))
        }
    }

    @Test fun maximumFrameShowsAllFieldsAndRedrawsAtDifferentPanAndZoom() {
        val tracks = LinkTracks()
        val directory = PlayerDirectory()
        fun position(i: Int) = Vec3(40f + 17f * (i % 54), 150f, 40f + 17f * (i / 54))
        val players = List(64) { row.copy(id = it + 1L, slot = it, position = position(it)) }.toMutableList()
        players[0] = players[0].copy(enemy = false, name = "Self", velocity = Vec3(0f, 0f, 0f))
        val units = List(768) { row.copy(id = it + 1L, slot = it, position = position(it + 64)) }
        fun ammoRows(start: Int) = List(1024) { ammo.copy(id = it + 1L, slot = it, position = position(it + start)) }
        val frame = Snapshot(1, 1u, 1, 1u, true, false, true, players, units, ammoRows(832), ammoRows(1856))
        val accepted = requireNotNull(directory.accept(frame, 1, 0, "Self", emptySet()))
        val options = InfoOptions(rockets = AmmoOptions(speedOn = false, closureOn = false, distanceOn = false))
        val markers = tracks.observe(accepted, 1, 0, WorldBounds(0.0, 0.0, 1000.0, 1000.0),
            true, LinkEffects(), directory, options = options)
        assertEquals(2880, markers.size)
        assertEquals(2879, markers.count { it.info != null })
        val initial = render(markers, quick = true, size = 960)
        val blocks = markers.mapNotNull { it.info?.select(true, false) }
        assertTrue(blocks.all { it.lines.size == 5 && it.lines.last().startsWith("C:") && it.lines.last().endsWith("Km/h") })
        assertEquals(831, blocks.count { it.heading == 90f && it.shield && it.protectionTime == "2.0s" &&
            it.reloadAt(0) == .5f && it.lines[3] == "H:150m · V:1800Km/h" })
        assertEquals(2048, blocks.count { it.lines[0] == "Munition" && it.lines[2] == "H:150m" && it.lines[3] == "1.5M" })
        val moved = render(markers, quick = true, size = 960, camera = Camera(.65, .35, 3.0))
        assertFalse(initial.sameAs(moved))
        assertTrue(initial.sameAs(render(markers, quick = true, size = 960)))
        assertFalse(initial.sameAs(render(tracks.tick(3100), quick = true, size = 960)))
    }
}
