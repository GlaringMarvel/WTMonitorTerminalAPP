package com.fishfy.wtmonitorterminal

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.fishfy.wtmonitorterminal.data.maps.MapStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31], qualifiers = "w360dp-h740dp-port-xhdpi")
class MapImportUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private var pickerNumber = 0

    private fun openLibrary() {
        ui.onNodeWithText("打开地图库").performClick()
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText("尚未导入地图包").fetchSemanticsNodes().isNotEmpty() ||
                ui.onAllNodesWithText("地图包已导入").fetchSemanticsNodes().isNotEmpty() ||
                ui.onAllNodesWithText("地图库状态异常").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun importButton() {
        val replacement = ui.onAllNodesWithText("重新导入地图 ZIP").fetchSemanticsNodes().isNotEmpty()
        ui.onNodeWithText(if (replacement) "重新导入地图 ZIP" else "导入地图 ZIP")
            .performScrollTo().performClick()
    }

    private fun chooseDocument(bytes: ByteArray) {
        importButton()
        ui.runOnIdle {
            val activity = ui.activity
            val shadow = shadowOf(activity)
            val picker = shadow.nextStartedActivityForResult
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.intent.action)
            assertEquals("*/*", picker.intent.type)
            val uri = Uri.parse("content://maps.test/pack-${pickerNumber++}.zip")
            shadowOf(activity.contentResolver).registerInputStream(uri, bytes.inputStream())
            shadow.receiveResult(picker.intent, Activity.RESULT_OK, Intent().setData(uri))
        }
    }

    private fun cancelPicker() {
        importButton()
        ui.runOnIdle {
            val shadow = shadowOf(ui.activity)
            val picker = shadow.nextStartedActivityForResult
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.intent.action)
            assertEquals("*/*", picker.intent.type)
            shadow.receiveResult(picker.intent, Activity.RESULT_CANCELED, Intent())
        }
        ui.waitForIdle()
    }

    private fun waitForDialog() {
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText("地图包导入确认").fetchSemanticsNodes().isNotEmpty()
        }
        awaitTemporaryCleanup()
        ui.onNodeWithText("地图包导入确认").assertIsDisplayed()
    }

    private fun waitForFailure() {
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText("地图导入失败", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        awaitTemporaryCleanup()
        ui.onNodeWithText("地图导入失败", substring = true).assertIsDisplayed()
    }

    private fun waitForSuccess() {
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText("地图导入成功", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("地图导入成功", substring = true).assertIsDisplayed()
    }

    private fun assertSummary(label: String, value: String) {
        val nodes = ui.onAllNodesWithText(label, substring = true).fetchSemanticsNodes()
        assertTrue("导入摘要缺少“$label”", nodes.isNotEmpty())
        assertTrue("“$label”未显示值“$value”", nodes.any { node ->
            node.config[SemanticsProperties.Text].joinToString("") { it.text }.contains(value)
        })
    }

    private fun store() = MapStore(ui.activity.applicationContext)

    private fun assertScenes(vararg expected: String) {
        val maps = requireNotNull(store().maps())
        val scenes = maps.listFiles().orEmpty().filter { it.isDirectory }.map { it.name }.toSet()
        assertEquals(expected.toSet(), scenes)
    }

    private fun libraryVersionDirectories(): List<File> = ui.activity.noBackupFilesDir
        .resolve("map-library").listFiles().orEmpty().filter { it.isDirectory }

    private fun hasNoImportTemporaryFiles(): Boolean {
        val temp = ui.activity.cacheDir.resolve("map-import")
        return !temp.exists() || temp.walkTopDown().none { it.isFile }
    }

    private fun awaitTemporaryCleanup() {
        ui.waitUntil(10_000) { hasNoImportTemporaryFiles() }
    }

    private fun assertNoImportTemporaryFiles() {
        assertTrue("ZIP 临时文件未清理", hasNoImportTemporaryFiles())
    }

    private fun indexFor(scene: String) = """{"version":1,"pairs":[],"singles":[
        {"scene":"$scene","x_min":0,"y_min":0,"width":1,"height":1}]}"""

    private fun pack(
        vararg scenes: String,
        includeIndex: Boolean = false,
        badImageFor: String? = null,
        metadata: (String) -> String = { "{}" }
    ): ByteArray {
        val output = ByteArrayOutputStream()
        val image = ByteArrayOutputStream().also { bytes ->
            val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            try {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, bytes))
            } finally {
                bitmap.recycle()
            }
        }.toByteArray()
        ZipOutputStream(output).use { zip ->
            if (includeIndex) {
                zip.putNextEntry(ZipEntry("dma_map_config.json"))
                zip.write(indexFor(scenes.first()).toByteArray())
                zip.closeEntry()
            }
            for (scene in scenes) {
                zip.putNextEntry(ZipEntry("maps/$scene/meta.json"))
                zip.write(metadata(scene).toByteArray())
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("maps/$scene/base.png"))
                zip.write(if (scene == badImageFor) "not an image".toByteArray() else image)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    @Test fun previewUnindexedMapByAliasAfterFilteringAndRecreate() {
        openLibrary()
        chooseDocument(pack("本地", "海岛", includeIndex = true, metadata = { scene ->
            if (scene == "海岛") """{"kinds":["naval"],"aliases":["Island"]}""" else "{}"
        }))
        waitForDialog()
        ui.onNodeWithText("确认导入").performClick()
        waitForSuccess()
        ui.onNode(hasSetTextAction()).performScrollTo().performTextInput("isLand")
        ui.onNodeWithText("全部").performClick()
        ui.onNodeWithText("海岛").performScrollTo().performClick()
        fun checkPreview() {
            ui.waitUntil(8_000) {
                ui.onAllNodesWithContentDescription("底图预览 · 海岛").fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithContentDescription("底图预览 · 海岛").assertIsDisplayed()
            ui.onNodeWithText("海战 · 无坐标，可设为底图，不叠加数据链").assertIsDisplayed()
        }
        checkPreview()
        ui.activityRule.scenario.recreate()
        checkPreview()
        ui.onNodeWithText("关闭").performClick()
        ui.onNodeWithText("地面").performScrollTo().performClick()
        ui.onNodeWithText("没有匹配的地图").assertExists()
        ui.onNodeWithText("海战").performScrollTo().performClick()
        ui.onNodeWithText("海岛").performScrollTo().assertIsDisplayed()
        ui.onNodeWithContentDescription("返回").performClick()
        ui.onNodeWithText("地图库已就绪").assertIsDisplayed()
        assertScenes("本地", "海岛")
    }

    @Test fun pickerCancellationAndInvalidZipKeepExistingLibrary() {
        openLibrary()
        cancelPicker()
        ui.onNodeWithText("尚未导入地图包").assertIsDisplayed()
        ui.onAllNodesWithText("地图导入失败", substring = true).assertCountEquals(0)

        chooseDocument(pack("旧地图", includeIndex = true, metadata = { """{"source":"saved"}""" }))
        waitForDialog()
        ui.onNodeWithText("确认导入").performClick()
        waitForSuccess()
        assertScenes("旧地图")
        val oldMetadata = requireNotNull(store().maps()).resolve("旧地图/meta.json").readText()
        assertEquals("""{"source":"saved"}""", oldMetadata)

        chooseDocument(pack("旧地图", badImageFor = "旧地图"))
        waitForFailure()
        assertScenes("旧地图")
        assertEquals(oldMetadata, requireNotNull(store().maps()).resolve("旧地图/meta.json").readText())
        assertEquals(listOf("旧地图"), store().index().map { it.scene })
        assertEquals(1, libraryVersionDirectories().size)
        assertNoImportTemporaryFiles()

        chooseDocument("not a ZIP archive".toByteArray())
        waitForFailure()
        assertScenes("旧地图")
        assertEquals(oldMetadata, requireNotNull(store().maps()).resolve("旧地图/meta.json").readText())
        assertEquals(listOf("旧地图"), store().index().map { it.scene })
        assertEquals(1, libraryVersionDirectories().size)
        assertNoImportTemporaryFiles()
    }

    @Test fun previewCanBeCancelledOrConfirmedAfterActivityRecreation() {
        openLibrary()
        chooseDocument(pack("旧库", includeIndex = true, metadata = { """{"version":"old"}""" }))
        waitForDialog()
        ui.onNodeWithText("确认导入").performClick()
        waitForSuccess()
        assertScenes("旧库")
        val oldMetadata = requireNotNull(store().maps()).resolve("旧库/meta.json").readText()

        val firstPack = pack("甲", "乙", includeIndex = true)
        chooseDocument(firstPack)
        waitForDialog()
        assertSummary("地图数量", "2")
        assertSummary("新增地图", "2")
        assertSummary("覆盖地图", "0")
        assertSummary("坐标索引", "1")
        assertSummary("索引来源", "地图包")
        assertScenes("旧库")
        assertEquals(oldMetadata, requireNotNull(store().maps()).resolve("旧库/meta.json").readText())
        assertEquals("旧库", store().index().single().scene)
        assertEquals(2, libraryVersionDirectories().size)

        ui.onNodeWithText("取消").performClick()
        ui.waitUntil(10_000) {
            libraryVersionDirectories().size == 1 &&
                ui.onAllNodesWithText("地图包已导入").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("地图包已导入").assertIsDisplayed()
        assertScenes("旧库")
        assertEquals(oldMetadata, requireNotNull(store().maps()).resolve("旧库/meta.json").readText())
        assertEquals("旧库", store().index().single().scene)
        assertEquals(1, libraryVersionDirectories().size)
        assertNoImportTemporaryFiles()

        chooseDocument(firstPack)
        waitForDialog()
        ui.activityRule.scenario.recreate()
        ui.waitForIdle()
        ui.onNodeWithText("地图包导入确认").assertIsDisplayed()
        assertEquals(2, libraryVersionDirectories().size)

        ui.onNodeWithText("确认导入").performClick()
        waitForSuccess()
        assertScenes("旧库", "甲", "乙")
        assertEquals("甲", store().index().single().scene)
        ui.onNodeWithText("3 张底图").assertIsDisplayed()
        ui.onNodeWithText("当前有效坐标索引", substring = true).assertIsDisplayed()
        ui.onNodeWithText("1 条", substring = true).assertIsDisplayed()
        assertEquals(1, libraryVersionDirectories().size)

        ui.activityRule.scenario.recreate()
        ui.waitForIdle()
        ui.onNodeWithText("地图包已导入").assertIsDisplayed()
        ui.onNodeWithText("3 张底图").assertIsDisplayed()
        ui.onNodeWithText("当前有效坐标索引", substring = true).assertIsDisplayed()
        ui.onNodeWithText("甲").assertIsDisplayed()

        ui.onNodeWithContentDescription("返回").performClick()
        ui.onNodeWithText("地图库已就绪").assertIsDisplayed()
        ui.onNodeWithText("打开地图库").performClick()
        ui.onNodeWithText("地图包已导入").assertIsDisplayed()
        ui.onNodeWithText("甲").assertIsDisplayed()
        ui.onNodeWithContentDescription("返回").performClick()
        ui.onNodeWithText("设置").performClick()
        ui.onNodeWithText("地图库").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("3 张底图").assertIsDisplayed()
    }

    @Test fun reimportPreviewCountsReplacementAndPreservesOmittedMapsAndIndex() {
        openLibrary()
        val bundledIndex = store().index()
        chooseDocument(pack("甲", "乙", metadata = { """{"version":"old"}""" }))
        waitForDialog()
        assertSummary("地图数量", "2")
        assertSummary("新增地图", "2")
        assertSummary("覆盖地图", "0")
        assertSummary("坐标索引", bundledIndex.size.toString())
        assertSummary("索引来源", "APK 内置索引")
        ui.onNodeWithText("确认导入").performClick()
        waitForSuccess()
        assertScenes("甲", "乙")
        assertEquals(bundledIndex, store().index())

        chooseDocument(pack("乙", "丙", includeIndex = true, metadata = { """{"version":"new"}""" }))
        waitForDialog()
        assertSummary("地图数量", "2")
        assertSummary("新增地图", "1")
        assertSummary("覆盖地图", "1")
        assertSummary("坐标索引", "1")
        assertSummary("索引来源", "地图包")
        assertEquals(setOf("甲", "乙"), requireNotNull(store().maps()).listFiles()
            .orEmpty().filter { it.isDirectory }.map { it.name }.toSet())
        assertEquals(bundledIndex, store().index())
        assertEquals(2, libraryVersionDirectories().size)

        ui.onNodeWithText("确认导入").performClick()
        waitForSuccess()
        assertScenes("甲", "乙", "丙")
        assertEquals("乙", store().index().single().scene)
        assertEquals("""{"version":"old"}""", requireNotNull(store().maps()).resolve("甲/meta.json").readText())
        assertEquals("""{"version":"new"}""", requireNotNull(store().maps()).resolve("乙/meta.json").readText())
        assertEquals(1, libraryVersionDirectories().size)

        chooseDocument(pack("丙", metadata = { """{"version":"latest"}""" }))
        waitForDialog()
        assertSummary("地图数量", "1")
        assertSummary("新增地图", "0")
        assertSummary("覆盖地图", "1")
        assertSummary("坐标索引", "1")
        assertSummary("索引来源", "当前已启用索引")
        assertEquals("乙", store().index().single().scene)
        assertEquals(setOf("甲", "乙", "丙"), requireNotNull(store().maps()).listFiles()
            .orEmpty().filter { it.isDirectory }.map { it.name }.toSet())

        ui.onNodeWithText("确认导入").performClick()
        waitForSuccess()
        assertScenes("甲", "乙", "丙")
        assertEquals("乙", store().index().single().scene)
        assertEquals("""{"version":"old"}""", requireNotNull(store().maps()).resolve("甲/meta.json").readText())
        assertEquals("""{"version":"new"}""", requireNotNull(store().maps()).resolve("乙/meta.json").readText())
        assertEquals("""{"version":"latest"}""", requireNotNull(store().maps()).resolve("丙/meta.json").readText())
        assertEquals(1, libraryVersionDirectories().size)
    }
}
