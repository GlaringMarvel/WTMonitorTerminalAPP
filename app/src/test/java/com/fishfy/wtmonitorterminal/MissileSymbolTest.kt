package com.fishfy.wtmonitorterminal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.graphics.PathParser
import com.fishfy.wtmonitorterminal.domain.*
import com.fishfy.wtmonitorterminal.settings.AmmoOptions
import com.fishfy.wtmonitorterminal.ui.MapSymbols
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.Canvas as ComposeCanvas

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31])
class MissileSymbolTest {
    private val symbols = MapSymbols()
    private val rocket = MapMarker(Uv(.5, .5), MarkerKind.ROCKET, MarkerSide.AMMO, link = true)
    private val bomb = rocket.copy(kind = MarkerKind.BOMB)
    private fun blank() = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)

    private fun render(marker: MapMarker, rocketSize: Int = AmmoOptions.DEFAULT_ICON_SIZE,
                       bombSize: Int = AmmoOptions.DEFAULT_ICON_SIZE, density: Float = 1f,
                       location: Offset = Offset(128f, 128f)): Bitmap {
        val result = blank()
        CanvasDrawScope().draw(Density(density), LayoutDirection.Ltr, ComposeCanvas(result.asImageBitmap()),
            Size(256f, 256f)) {
            symbols.draw(this, listOf(marker), rocketSize = rocketSize, bombSize = bombSize) { location }
        }
        return result
    }

    // 独立读 APK 里的两张 PC 原图，用 Canvas 顺序解释图组与图层变换，不引用生产路径或矩阵。
    private fun reference(file: String, px: Float, angle: Float): Bitmap {
        val svg = RuntimeEnvironment.getApplication().assets.open("datalink/$file").use {
            DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it).documentElement
        }
        val (_, _, w, h) = svg.getAttribute("viewBox").split(' ').map(String::toFloat)
        val image = blank()
        val canvas = Canvas(image)
        canvas.translate(128f, 128f)
        canvas.rotate(angle)
        val scale = px / maxOf(w, h)
        canvas.scale(scale, scale)
        canvas.translate(-w / 2f, -h / 2f)
        val layers = svg.getElementsByTagName("path")
        assertEquals(2, layers.length)
        for (i in 0 until layers.length) {
            val layer = layers.item(i) as Element
            val parent = layer.parentNode as Element
            canvas.save()
            for (element in listOf(parent, layer)) {
                val transform = element.getAttribute("transform")
                if (transform.isEmpty()) continue
                val (x, y, rotation) = Regex("translate\\((\\d+) (\\d+)\\)(?: rotate\\((-?\\d+)\\))?")
                    .matchEntire(transform)!!.destructured
                canvas.translate(x.toFloat(), y.toFloat())
                canvas.rotate(rotation.toFloatOrNull() ?: 0f)
            }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor(layer.getAttribute("fill"))
                alpha = ((layer.getAttribute("fill-opacity").toFloatOrNull() ?: 1f) * 255).roundToInt()
            }
            canvas.drawPath(requireNotNull(PathParser.createPathFromPathData(layer.getAttribute("d"))), paint)
            canvas.restore()
        }
        return image
    }

    private fun Bitmap.pixels() = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }

    @Test fun originalSvgBodyAndTranslucentShadowRotateAroundTheViewBoxCenter() {
        for ((marker, file) in listOf(rocket to "yellow_missile.svg", bomb to "yellow_bomb.svg")) {
            for (angle in listOf(0f, 90f, 213f)) {
                val actual = render(marker.copy(angle = angle), 48, 48, density = 4f).pixels()
                val expected = reference(file, 192f, angle).pixels()
                val label = "$file @ $angle"
                assertTrue(label, actual.any { it == 0xFFFFDC38.toInt() })
                assertTrue(label, actual.any { Color.alpha(it) == 158 && Color.red(it) < 12 })
                // 不同解析器/变换顺序可能导致边缘亚像素舍入；分别比较覆盖率与黄色主体。
                val error = actual.indices.sumOf { i ->
                    abs(Color.alpha(actual[i]) - Color.alpha(expected[i])) +
                        abs(Color.red(actual[i]) * Color.alpha(actual[i]) / 255 -
                            Color.red(expected[i]) * Color.alpha(expected[i]) / 255)
                }
                assertTrue("$label: ${error / 255f} differing pixels", error < 255 * 25)
            }
        }
    }

    @Test fun eachTypeUsesItsOwnDpSizeAndFallsBackToEighteenForInvalidSettings() {
        for (marker in listOf(rocket, bomb)) {
            fun draw(size: Int, other: Int, density: Float = 2f) = if (marker == rocket)
                render(marker, size, other, density) else render(marker, other, size, density)
            val default = render(marker, density = 2f)
            assertTrue(default.sameAs(draw(18, 48)))
            assertTrue(default.sameAs(draw(5, 6)))
            assertTrue(default.sameAs(draw(49, 24)))
            for (size in listOf(6, 18, 24, 48)) {
                val image = draw(size, 6)
                assertTrue(image.sameAs(draw(size, 48)))
                val rows = image.pixels().indicesOfVisibleRows()
                assertEquals("${marker.kind} ${size}dp", size * 2f, (rows.last() - rows.first() + 1).toFloat(), 1f)
            }
            assertTrue(draw(24, 18, 1f).sameAs(draw(12, 18, 2f)))
        }
    }

    private fun IntArray.indicesOfVisibleRows() = (0 until 256).filter { y ->
        (0 until 256).any { x -> Color.alpha(this[y * 256 + x]) > 0 }
    }

    @Test fun bigIconsStayVisibleAcrossTheClipAndLeaveRoomForTheirCaption() {
        for (marker in listOf(rocket, bomb)) {
            val edge = Offset(128f, 276f)
            assertFalse(blank().sameAs(render(marker, 48, 48, location = edge)))
            assertTrue(blank().sameAs(render(marker, 6, 6, location = edge)))
            val info = TargetInfo(1, 1, 1) { InfoBlock(listOf("Ammo")) }
            val icon = render(marker, 48, 48).pixels()
            val labeled = render(marker.copy(info = info), 48, 48).pixels()
            val lastTextRow = icon.indices.last { icon[it] != labeled[it] } / 256
            assertTrue(lastTextRow < icon.indicesOfVisibleRows().first())
        }
    }
}
