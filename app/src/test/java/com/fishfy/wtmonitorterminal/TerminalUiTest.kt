package com.fishfy.wtmonitorterminal

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.fishfy.wtmonitorterminal.settings.LocalSettings
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31], qualifiers = "w360dp-h740dp-port-xhdpi")
class TerminalUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun click(text: String) = ui.onNodeWithText(text).performClick()
    private fun local() = LocalSettings(ui.activity.applicationContext)
    private fun back() = ui.onNodeWithContentDescription("返回").performClick()

    @Test fun offlineNavigationAndLargeText() {
        ui.onNodeWithText("尚未导入地图包").assertIsDisplayed()
        ui.onAllNodesWithText("未配置").assertCountEquals(2)
        click("打开地图库")
        ui.onNodeWithText("0 张底图").assertIsDisplayed()
        ui.waitUntil(6000) {
            ui.onAllNodesWithText("当前有效坐标索引  ·", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNode(hasSetTextAction()).performTextInput("不存在的测试场景")
        ui.onNodeWithText("没有匹配的地图").assertExists()
        back()
        click("玩家")
        ui.onNodeWithText("暂无玩家数据").assertIsDisplayed()
        ui.runOnIdle { RuntimeEnvironment.setFontScale(1.5f) }
        assertEquals(1.5f, ui.activity.resources.configuration.fontScale, 0.01f)
        click("设置")
        ui.onNodeWithText("屏幕方向").performScrollTo().assertIsDisplayed()
        click("地图")
        ui.onNodeWithText("打开地图库").performScrollTo().assertIsDisplayed()
        click("数据链")
        ui.onNodeWithText("导入安卓连接资料").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("保存").performScrollTo().assertIsDisplayed()
    }

    @Config(sdk = [31, 35], qualifiers = "w393dp-h873dp-port-440dpi")
    @Test fun editingAndRecreationKeepTheInstallation() {
        val cid = local().clientId
        click("玩家")
        click("本人昵称")
        ui.onNode(hasSetTextAction()).performTextInput("测试昵称")
        click("保存")
        click("地图")
        click("8111")
        val field = ui.onNode(hasSetTextAction())
        field.performTextInput("127.0.0.1")
        ui.onNodeWithText("保存").performScrollTo().performClick()
        assertEquals("", local().value.gameHost)
        field.performTextReplacement("192.0.2.9")
        ui.onNodeWithText("保存").performScrollTo().performClick()
        click("玩家")
        ui.waitForIdle()
        ui.activityRule.scenario.recreate()
        ui.onNodeWithText("测试昵称").assertIsDisplayed()
        assertEquals("192.0.2.9", local().value.gameHost)
        assertEquals("测试昵称", local().value.nickname)
        assertEquals(cid, local().clientId)
    }

    @Test fun unavailableGameAddressDoesNotReplaceTheSavedHost() {
        click("8111")
        val field = ui.onNode(hasSetTextAction())
        field.performTextInput("192.0.2.9")
        ui.onNodeWithText("保存").performScrollTo().performClick()
        click("8111")
        field.performTextReplacement("missing-host.invalid")
        ui.onNodeWithText("保存").performScrollTo().performClick()
        ui.waitUntil(10000) {
            ui.onAllNodesWithText("找不到游戏电脑", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals("192.0.2.9", local().value.gameHost)
    }

    @Test fun manualLinkRequiresAllFieldsAndPersistsAfterRecreation() {
        val cid = local().clientId
        click("数据链")
        val fields = ui.onAllNodes(hasSetTextAction())
        fields[0].performTextInput("test.invalid")
        fields[2].performTextInput("short")
        ui.onNodeWithText("保存").performScrollTo().performClick()
        assertNull(local().value.link)
        fields[2].performTextReplacement("F1".repeat(16))
        fields[3].performTextInput("7")
        ui.onNodeWithText("保存").performScrollTo().performClick()
        ui.waitForIdle()
        ui.activityRule.scenario.recreate()
        ui.onNodeWithText("未连接").assertIsDisplayed()
        val settings = local()
        val link = requireNotNull(settings.value.link)
        assertEquals("test.invalid", link.host)
        assertEquals(1000, link.port)
        assertEquals("F1".repeat(16), link.key)
        assertEquals(7, link.preferredServer)
        assertFalse(link.autoConnect)
        assertEquals(cid, settings.clientId)
    }

    private fun pick(json: String) {
        ui.onNodeWithText("导入安卓连接资料").performScrollTo().performClick()
        ui.runOnIdle {
            val activity = ui.activity
            val shadow = shadowOf(activity)
            val picker = shadow.nextStartedActivityForResult
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.intent.action)
            val testUri = Uri.parse("content://profile.test/connection.json")
            shadowOf(activity.contentResolver).registerInputStream(testUri, json.byteInputStream())
            shadow.receiveResult(picker.intent, Activity.RESULT_OK, Intent().setData(testUri))
        }
    }

    @Test fun documentImportOnlyAppliesOnConfirmation() {
        click("8111")
        ui.onNode(hasSetTextAction()).performTextInput("192.0.2.9")
        ui.onNodeWithText("保存").performScrollTo().performClick()
        val start = local()
        val profile = """{"schemaVersion":1,"kind":"connection","heartbeat_host":"test.invalid",
            "heartbeat_port":1000,"client_key":"${"aB".repeat(16)}","auto_connect":true,
            "game_host":"192.0.2.1","nickname":"other","cid":"ignored"}"""
        click("数据链")
        pick(profile)
        ui.waitUntil(5000) { ui.onAllNodesWithText("确认导入").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(start.value, local().value)
        click("取消")
        assertNull(local().value.link)
        pick(profile)
        ui.waitUntil(5000) { ui.onAllNodesWithText("确认导入").fetchSemanticsNodes().isNotEmpty() }
        click("确认导入")
        ui.waitForIdle()
        val saved = local()
        assertEquals("test.invalid", saved.value.link?.host)
        assertEquals("192.0.2.9", saved.value.gameHost)
        assertEquals("", saved.value.nickname)
        assertEquals(start.clientId, saved.clientId)
        click("数据链")
        pick("{")
        ui.waitUntil(5000) { ui.onAllNodesWithText("无法读取 JSON", substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(saved.value, local().value)
    }
}
