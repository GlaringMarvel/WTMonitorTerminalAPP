package com.fishfy.wtmonitorterminal

import android.content.pm.ActivityInfo
import android.graphics.Color
import android.view.WindowManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import com.fishfy.wtmonitorterminal.settings.LocalSettings
import com.fishfy.wtmonitorterminal.settings.Orientation
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31], qualifiers = "w360dp-h740dp-port-xhdpi")
class P6NavigationUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private fun model() = ViewModelProvider(ui.activity)[TerminalModel::class.java]
    private fun open(text: String) = ui.onNodeWithText(text).performScrollTo().performClick()
    private fun back() = ui.onNodeWithContentDescription("返回").performClick()
    private fun awake(expected: Boolean) {
        ui.waitForIdle()
        assertEquals(expected, ui.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
    }

    @Test fun foregroundMapOnlyAndThemeWithoutReplacingModel() {
        val original = ui.runOnIdle { model() }
        val cid = original.settings.clientId
        awake(false)
        ui.onNodeWithText("设置").performClick()
        open("主题")
        ui.onNodeWithText("浅色").performClick()
        ui.runOnIdle { assertTrue(original.settings.value.light) }
        open("主题")
        ui.onNodeWithText("跟随系统").performClick()
        open("屏幕方向")
        ui.onAllNodesWithText("跟随系统").filter(hasAnyAncestor(isDialog())).onFirst().performClick()
        ui.runOnIdle {
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, ui.activity.requestedOrientation)
            assertEquals(Orientation.System, original.settings.value.orientation)
            assertTrue(original.settings.value.followSystemTheme)
            assertFalse(original.settings.value.light)
        }
        open("关于")
        ui.onNodeWithText("版本 ${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）", substring = true).assertExists()
        ui.onNodeWithText("关闭").performClick()
        ui.onNodeWithText("地图页保持常亮").performScrollTo()
        ui.onNode(isToggleable()).performClick()
        awake(false)
        ui.onNodeWithText("地图").performClick()
        awake(true)
        ui.onNodeWithText("打开地图库").performClick()
        awake(false)
        back()
        awake(true)
        ui.activityRule.scenario.recreate()
        awake(true)
        ui.runOnIdle { assertSame(original, model()) }
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        assertEquals(0, ui.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        awake(true)
        ui.onNodeWithText("玩家").performClick()
        awake(false)
        val reopened = LocalSettings(ui.activity.applicationContext)
        assertEquals(cid, reopened.clientId)
        assertEquals(original.settings.value, reopened.value)
    }

    @Test fun onlineIsOptInAndConfirmationSurvivesRecreationWithoutFetchingPayload() {
        TestMapOrigin().use { origin ->
            origin.publish(7, 11, Color.GREEN)
            ui.onNodeWithText("打开地图库").performClick()
            ui.onNodeWithText("在线更新").performClick()
            ui.onNodeWithText("检查更新").assertIsNotEnabled()
            ui.waitUntil(10000) { !model().library.state.value.loading }
            val field = ui.onNode(hasSetTextAction())
            field.performTextReplacement("file:///example")
            ui.onNodeWithText("保存地址").assertIsNotEnabled()
            field.performTextReplacement(origin.url)
            ui.onNodeWithText("HTTP 无法验证", substring = true).assertExists()
            open("保存地址")
            ui.waitForIdle()
            assertTrue(origin.visits.isEmpty())
            open("检查更新")
            ui.waitUntil(10000) { ui.onAllNodesWithText("确认地图更新").fetchSemanticsNodes().isNotEmpty() }
            ui.activityRule.scenario.recreate()
            ui.onNodeWithText("发布版本  7").assertExists()
            ui.onNodeWithText("变化文件  3 个").assertExists()
            ui.onNodeWithText("预计下载", substring = true).assertExists()
            ui.onNodeWithText("取消").performClick()
            ui.onNodeWithText("确认地图更新").assertDoesNotExist()
            assertEquals(listOf("manifest.json"), origin.visits.toList())
            ui.onNodeWithContentDescription("清空地址").performClick()
            open("清除已保存的地址")
            ui.onNodeWithText("检查更新").assertIsNotEnabled()
            assertEquals("", LocalSettings(ui.activity.applicationContext).value.mapUpdateUrl)
            back()
            ui.onNodeWithText("地图库").assertIsDisplayed()
            back()
            ui.onNodeWithText("尚未导入地图包").assertExists()
        }
    }

    @Test @Config(sdk = [35], qualifiers = "w800dp-h360dp-land-xhdpi")
    fun largeFontShortWindowRetainsAccessToLibraryPreviewActions() {
        TestMapOrigin().use { origin ->
            origin.publish(9, 4, Color.YELLOW)
            val terminal = ui.runOnIdle { model() }
            ui.waitUntil(10000) { !terminal.library.state.value.loading }
            ui.runOnIdle { check(terminal.settings.change { it.copy(mapUpdateUrl = origin.url) }) }
            ui.onNodeWithText("打开地图库").performClick()
            ui.onNodeWithText("在线更新").performClick()
            open("检查更新")
            ui.waitUntil(10000) { ui.onAllNodesWithText("确认地图更新").fetchSemanticsNodes().isNotEmpty() ||
                terminal.library.state.value.error != null }
            assertNull(terminal.library.state.value.error)
            ui.onNodeWithText("确认更新").performClick()
            ui.waitUntil(10000) { ui.onAllNodesWithText("地图更新成功", substring = true).fetchSemanticsNodes().isNotEmpty() ||
                terminal.library.state.value.error != null }
            assertNull(terminal.library.state.value.error)
            back()
            back()
            ui.runOnIdle { RuntimeEnvironment.setFontScale(1.6f) }
            ui.onNodeWithText("设置").performClick()
            open("地图库")
            ui.onNodeWithText("在线更新").assertIsDisplayed()
            ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("sample"))
            ui.onNodeWithText("sample").performClick()
            ui.waitUntil(10000) {
                ui.onAllNodesWithContentDescription("底图预览 · sample").fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithText("用作当前地图").performScrollTo().assertIsDisplayed().performClick()
            ui.waitUntil(10000) {
                ui.onAllNodesWithText("手动指定 · sample", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            ui.runOnIdle {
                assertTrue(model().mapRuntime.state.value.manualSelection)
                assertEquals("sample", model().mapRuntime.state.value.selected?.scene)
            }
        }
    }
}
