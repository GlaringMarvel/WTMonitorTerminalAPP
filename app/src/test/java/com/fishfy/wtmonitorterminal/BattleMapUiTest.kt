package com.fishfy.wtmonitorterminal

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import com.fishfy.wtmonitorterminal.domain.Camera
import com.fishfy.wtmonitorterminal.settings.LocalSettings
import com.fishfy.wtmonitorterminal.settings.MapSource
import com.fishfy.wtmonitorterminal.settings.Orientation
import com.fishfy.wtmonitorterminal.ui.BattleCanvasCamera
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31], qualifiers = "w360dp-h740dp-port-xhdpi")
class BattleMapUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun model() = ui.runOnIdle { ViewModelProvider(ui.activity)[TerminalModel::class.java] }
    private fun saved() = ui.runOnIdle { LocalSettings(ui.activity.applicationContext).value }
    private fun back() = ui.onNodeWithContentDescription("返回").performClick()
    private fun clickInScroll(text: String) = ui.onNodeWithText(text).performScrollTo().performClick()

    private fun await(matcher: SemanticsMatcher) {
        ui.waitUntil(10_000) { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun mapsZip(): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("dma_map_config.json"))
            zip.write("""{"version":1,"pairs":[],"singles":[
                {"scene":"近郊","x_min":-50,"y_min":-30,"width":100,"height":60}]}""".toByteArray())
            zip.closeEntry()
            for ((scene, color) in listOf("近郊" to Color.GREEN, "群岛" to Color.BLUE)) {
                zip.putNextEntry(ZipEntry("maps/$scene/meta.json"))
                zip.write("{}".toByteArray())
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("maps/$scene/base.png"))
                val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(color)
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip))
                } finally {
                    bitmap.recycle()
                }
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    private fun importMaps() {
        val bytes = mapsZip()
        await(hasText("导入地图 ZIP") and isEnabled())
        clickInScroll("导入地图 ZIP")
        ui.runOnIdle {
            val activity = ui.activity
            val shadow = shadowOf(activity)
            val picker = shadow.nextStartedActivityForResult
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.intent.action)
            val uri = Uri.parse("content://maps.test/battle.zip")
            shadowOf(activity.contentResolver).registerInputStream(uri, bytes.inputStream())
            shadow.receiveResult(picker.intent, Activity.RESULT_OK, Intent().setData(uri))
        }
        await(hasText("确认导入"))
        ui.onNodeWithText("确认导入").performClick()
        await(hasText("地图导入成功", substring = true))
    }

    private fun preview(scene: String) {
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(scene))
        ui.onNodeWithText(scene).performClick()
        await(hasContentDescription("底图预览 · $scene"))
        ui.onNodeWithContentDescription("底图预览 · $scene").assertIsDisplayed()
    }

    private fun assertBattleMap(scene: String, color: Int) {
        // The old image can still be on screen while a replacement is being decoded.
        val runtime = model().mapRuntime
        ui.waitUntil(10_000) {
            ui.onAllNodesWithTag("battle-canvas").fetchSemanticsNodes().isNotEmpty() &&
                runtime.state.value.selected?.scene == scene
        }
        ui.onNodeWithTag("battle-canvas").assertIsDisplayed()
        val state = runtime.state.value
        assertTrue(state.manualSelection)
        assertEquals(scene, state.selected?.scene)
        assertEquals(color, requireNotNull(state.image).getPixel(0, 0))
    }

    @Test fun offlinePreviewKeepsCurrentMapUntilExplicitSelection() {
        ui.onNodeWithText("打开地图库").performClick()
        importMaps()
        val runtime = model().mapRuntime
        preview("近郊")
        assertFalse(runtime.state.value.manualSelection)
        assertNull(runtime.state.value.image)
        ui.onNodeWithText("用作当前地图").performClick()
        assertBattleMap("近郊", Color.GREEN)
        assertTrue(runtime.state.value.projectionAllowed)
        val previous = runtime.state.value

        clickInScroll("地图库")
        preview("群岛")
        assertEquals("近郊", runtime.state.value.selected?.scene)
        assertSame(previous.image, runtime.state.value.image)
        ui.onNodeWithText("关闭").performClick()
        back()
        assertBattleMap("近郊", Color.GREEN)

        clickInScroll("地图库")
        preview("群岛")
        ui.onNodeWithText("用作当前地图").performClick()
        assertBattleMap("群岛", Color.BLUE)
        ui.onNodeWithText("未配置坐标", substring = true).assertIsDisplayed()
        ui.onNodeWithText("陆空切换").assertIsNotEnabled()
        assertFalse(runtime.state.value.projectionAllowed)
        assertNull(runtime.state.value.targetBounds)
        assertTrue(runtime.state.value.markers.isEmpty())

        clickInScroll("地图设置")
        clickInScroll("固定陆战")
        assertEquals(MapSource.GROUND, saved().mapSource)
        assertFalse(runtime.state.value.manualSelection)
        clickInScroll("自动跟随")
        assertEquals(MapSource.AUTO, saved().mapSource)
        back()
        ui.onNodeWithTag("battle-canvas").assertDoesNotExist()
    }

    @Test fun manualMapAndCameraSurviveRotationWithoutReplacingSavedSource() {
        ui.onNodeWithText("设置").performClick()
        clickInScroll("地图设置")
        clickInScroll("固定空战")
        ui.onNode(isToggleable() and isOn()).performScrollTo().performClick()
        assertFalse(saved().fullMap)
        clickInScroll("浏览地图并手动指定")
        importMaps()
        preview("近郊")
        ui.onNodeWithText("用作当前地图").performClick()
        assertBattleMap("近郊", Color.GREEN)
        assertEquals(MapSource.AIR, saved().mapSource)

        val terminal = model()
        val camera = Camera(.35, .6, 3.0)
        ui.runOnIdle {
            terminal.settings.change { it.copy(orientation = Orientation.System) }
            terminal.mapRuntime.setCamera(camera)
        }
        ui.runOnIdle { RuntimeEnvironment.setQualifiers("w740dp-h360dp-land-xhdpi") }
        ui.activityRule.scenario.recreate()
        assertEquals(Configuration.ORIENTATION_LANDSCAPE, ui.activity.resources.configuration.orientation)
        assertBattleMap("近郊", Color.GREEN)
        assertEquals(camera, model().mapRuntime.state.value.camera)
        val shown = ui.onNodeWithTag("battle-canvas").fetchSemanticsNode().config[BattleCanvasCamera]
        assertEquals(camera.zoom, shown.zoom, 0.0)
        ui.onNodeWithText("8111 绘制", substring = true).assertIsDisplayed()
        assertEquals(MapSource.AIR, saved().mapSource)
        assertFalse(saved().fullMap)

        ui.runOnIdle { RuntimeEnvironment.setQualifiers("w360dp-h740dp-port-xhdpi") }
        ui.activityRule.scenario.recreate()
        assertEquals(Configuration.ORIENTATION_PORTRAIT, ui.activity.resources.configuration.orientation)
        assertBattleMap("近郊", Color.GREEN)
        assertEquals(camera, model().mapRuntime.state.value.camera)
        assertEquals(camera.zoom, ui.onNodeWithTag("battle-canvas").fetchSemanticsNode()
            .config[BattleCanvasCamera].zoom, 0.0)

        clickInScroll("地图设置")
        clickInScroll("恢复保存的地图来源")
        val restored = model().mapRuntime.state.value
        assertFalse(restored.manualSelection)
        assertEquals(MapSource.AIR.caption, restored.sourceLabel)
        assertEquals(MapSource.AIR, saved().mapSource)
        back()
        ui.onNodeWithTag("battle-canvas").assertDoesNotExist()
    }
}
