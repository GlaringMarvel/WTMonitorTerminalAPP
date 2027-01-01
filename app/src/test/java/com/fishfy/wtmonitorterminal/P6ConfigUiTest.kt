package com.fishfy.wtmonitorterminal

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import com.fishfy.wtmonitorterminal.settings.*
import com.fishfy.wtmonitorterminal.ui.ConfigPage
import com.fishfy.wtmonitorterminal.ui.ConfigurationMemory
import com.fishfy.wtmonitorterminal.ui.TerminalTheme
import com.fishfy.wtmonitorterminal.ui.configurationDocumentError
import org.json.JSONArray
import org.json.JSONObject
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
import java.io.IOException
import java.io.InputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31], qualifiers = "w320dp-h580dp-port-xhdpi")
class P6ConfigUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private val fixtureKey = "0123456789abcdef0123456789abcdef"
    private fun model() = ui.runOnIdle { ViewModelProvider(ui.activity)[TerminalModel::class.java] }
    private fun memory() = ui.runOnIdle { ViewModelProvider(ui.activity)[ConfigurationMemory::class.java] }
    private fun saved() = ui.runOnIdle { LocalSettings(ui.activity).value }
    private fun click(text: String) = ui.onNodeWithText(text).performScrollTo().performClick()
    private fun openConfig() {
        ui.onNodeWithText("设置").performClick()
        click("配置管理")
        ui.onNodeWithText("配置管理").assertIsDisplayed()
    }
    private fun edit(text: String) {
        click("输入配置文本")
        ui.onNodeWithTag("configuration-text").performScrollTo().performTextReplacement(text)
    }
    private fun preview() = click("校验并查看摘要")
    private fun assertPreview() {
        ui.waitUntil(10_000) { ui.onAllNodesWithText("核对配置变更").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("核对配置变更").assertIsDisplayed()
    }
    private fun returnImport(input: InputStream, label: String = "导入配置文件") {
        click(label)
        ui.runOnIdle {
            val activity = ui.activity
            val shadow = shadowOf(activity)
            val picker = shadow.nextStartedActivityForResult
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.intent.action)
            val uri = Uri.parse("content://config.test/import.json")
            shadowOf(activity.contentResolver).registerInputStream(uri, input)
            shadow.receiveResult(picker.intent, Activity.RESULT_OK, Intent().setData(uri))
        }
    }
    private fun chooseImport(text: String, label: String = "导入配置文件") {
        returnImport(text.byteInputStream(), label)
        assertPreview()
    }
    private fun portableConnection() = exportConfig(Preferences(gameHost = "game.example",
        link = LinkConfig("relay.example", 1000, fixtureKey, false, null)), ConfigKind.CONNECTION, includeGameHost = true)

    @Test fun legacyReloadOnlyGroupStaysIconOnlyAfterImportAndLocalSave() {
        openConfig()
        val before = saved()
        val root = JSONObject(exportConfig(before, ConfigKind.FULL))
        val players = root.getJSONObject("info").getJSONObject("players")
        players.put("quick", JSONArray(listOf("RELOAD", "UNKNOWN")))
        edit(root.toString())
        preview()
        ui.onNodeWithText("显示字段包含不支持的枚举值", substring = true).performScrollTo().assertIsDisplayed()
        assertEquals(before, saved())
        players.put("quick", JSONArray(listOf("RELOAD")))
        ui.onNodeWithTag("configuration-text").performScrollTo().performTextReplacement(root.toString())
        preview()
        assertPreview()
        assertEquals(before, saved())
        click("应用配置")
        val expected = before.copy(info = before.info.copy(players = before.info.players.copy(quick = emptySet())))
        assertEquals(expected, saved())
        assertFalse(exportConfig(saved(), ConfigKind.FULL).contains("RELOAD"))
    }

    @Test fun malformedEditorDoesNotSaveAndSummaryOnlyAppliesAfterConfirmation() {
        openConfig()
        val before = saved()
        edit("{\"schemaVersion\":99,\"kind\":\"full\"}")
        preview()
        assertEquals(before, saved())
        ui.onNodeWithText("不支持的配置版本", substring = true).performScrollTo().assertIsDisplayed()
        val next = before.copy(nickname = "Local fixture", keepAwake = true)
        ui.onNodeWithTag("configuration-text").performScrollTo()
            .performTextReplacement(exportConfig(next, ConfigKind.FULL))
        preview()
        assertPreview()
        assertEquals(before, saved())
        click("取消")
        assertEquals(before, saved())
        preview()
        click("应用配置")
        assertEquals(next, saved())
        ui.onNodeWithTag("configuration-text").assertDoesNotExist()
        assertEquals("", memory().config.text)
    }

    @Test fun identityResetAndFullImportCanClearTheNicknameWithoutChangingTheLink() {
        val terminal = model()
        val before = Preferences(nickname = "Pilot", squad = setOf("Wing"),
            link = LinkConfig("relay.example", 1000, fixtureKey, false, null))
        ui.runOnIdle {
            assertTrue(terminal.settings.change { before })
            assertFalse(terminal.settings.change { it.copy(nickname = "", gameHost = "invalid host") })
        }
        assertEquals(before, saved())
        openConfig()
        click("重置本人身份与队友名单")
        click("确认重置")
        assertEquals(before.copy(nickname = "", squad = emptySet()), saved())
        ui.runOnIdle { assertTrue(terminal.settings.change { before }) }
        val cleared = before.copy(nickname = "")
        chooseImport(exportConfig(cleared, ConfigKind.FULL))
        assertEquals(before, saved())
        click("应用配置")
        assertEquals(cleared, saved())
    }

    @Test fun versionTwoConnectionImportPreservesIdentityAndLetsUserKeepOrReplace8111() {
        val terminal = model()
        // Exercise the actual page without MainActivity's automatic connection effect.
        ui.runOnIdle { ui.activity.setContent { TerminalTheme(false) { ConfigPage(terminal) {} } } }
        ui.runOnIdle {
            terminal.allowed.value = false
            terminal.settings.setMapFullscreen(true)
            terminal.settings.setMapPanelsHidden(true)
            terminal.settings.change { it.copy(gameHost = "local.example", nickname = "Local name", squad = setOf("Local wing")) }
        }
        val before = saved()
        chooseImport(portableConnection())
        ui.onNodeWithText("使用资料中的 8111 地址（如有）").assertIsOff()
        ui.onAllNodesWithText(fixtureKey, substring = true).assertCountEquals(0)
        click("应用配置")
        assertEquals("local.example", saved().gameHost)
        assertEquals(before.nickname, saved().nickname)
        assertEquals(before.squad, saved().squad)
        assertEquals("relay.example", saved().link?.host)
        chooseImport(portableConnection())
        click("使用资料中的 8111 地址（如有）")
        click("应用配置")
        assertEquals("game.example", saved().gameHost)
        assertEquals(before.nickname, saved().nickname)
        assertEquals(before.squad, saved().squad)
        assertEquals(MapWindowOptions(true, true), LocalSettings(ui.activity).mapWindow)
    }

    @Test fun dataLinkEntryAcceptsNewlyExportedConnectionAndRejectsFullWithoutSaving() {
        ui.onNodeWithText("设置").performClick()
        click("连接与网络状态")
        val before = saved()
        // The older entry now shares the strict v2 preview used by the configuration page.
        chooseImport(portableConnection(), "导入安卓连接资料")
        click("确认导入")
        assertEquals("relay.example", saved().link?.host)
        assertEquals(before.gameHost, saved().gameHost)
        click("连接与网络状态")
        click("导入安卓连接资料")
        ui.runOnIdle {
            val shadow = shadowOf(ui.activity)
            val picker = shadow.nextStartedActivityForResult
            val uri = Uri.parse("content://config.test/full.json")
            shadowOf(ui.activity.contentResolver).registerInputStream(uri,
                exportConfig(Preferences(nickname = "Should stay private"), ConfigKind.FULL).byteInputStream())
            shadow.receiveResult(picker.intent, Activity.RESULT_OK, Intent().setData(uri))
        }
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText("这里仅接受连接资料", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals("relay.example", saved().link?.host)
        assertEquals(before.nickname, saved().nickname)
        ui.onAllNodesWithText("核对配置变更").assertCountEquals(0)
    }

    @Test fun sensitiveDraftSurvivesRotationButIsClearedWhenLeavingPage() {
        openConfig()
        val text = portableConnection()
        edit(text)
        ui.activityRule.scenario.recreate()
        ui.onNodeWithTag("configuration-text").performScrollTo().assertTextContains(text)
        assertEquals(text, memory().config.text)
        preview()
        ui.onAllNodesWithText(fixtureKey, substring = true).assertCountEquals(0)
        ui.activityRule.scenario.recreate()
        assertPreview()
        click("取消")
        ui.onNodeWithContentDescription("返回").performClick()
        assertEquals("", memory().config.text)
        assertNull(memory().config.preview)
        assertNull(memory().config.pendingText)
        click("配置管理")
        ui.onNodeWithTag("configuration-text").assertDoesNotExist()
    }

    @Test fun exportRequiresRiskConfirmationAndCreatesPortableJson() {
        val terminal = model()
        ui.runOnIdle { terminal.settings.change { it.copy(link = LinkConfig("relay.example", 1000, fixtureKey, false, null)) } }
        openConfig()
        click("导出仅连接资料")
        ui.onNodeWithText("确认导出风险").assertIsDisplayed()
        ui.onNodeWithText("同时导出游戏电脑 8111 地址").assertIsOff()
        click("取消")
        assertNull(memory().config.pendingExport)
        click("导出仅连接资料")
        click("了解风险并选择保存位置")
        val bytes = ByteArrayOutputStream()
        ui.runOnIdle {
            val shadow = shadowOf(ui.activity)
            val picker = shadow.nextStartedActivityForResult
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker.intent.action)
            assertEquals("application/json", picker.intent.type)
            val uri = Uri.parse("content://config.test/export.json")
            shadowOf(ui.activity.contentResolver).registerOutputStream(uri, bytes)
            shadow.receiveResult(picker.intent, Activity.RESULT_OK, Intent().setData(uri))
        }
        ui.waitUntil(10_000) { memory().config.pendingExport == null }
        val text = bytes.toString(Charsets.UTF_8.name())
        val exported = prepareConfig(text, Preferences())
        assertEquals(ConfigKind.CONNECTION, exported.kind)
        assertEquals(fixtureKey, exported.next.link?.key)
        assertFalse(text.contains("cid"))
        assertFalse(text.contains("nickname"))
        assertNull(memory().config.pendingExport)
    }

    @Test fun mapResetRequiresConfirmationAndPreservesTheQuickFold() {
        val settings = model().settings
        ui.runOnIdle {
            settings.setMapFullscreen(true)
            settings.setMapPanelsHidden(true)
            settings.change { it.copy(fullMap = false, info = it.info.copy(collapsed = true)) }
        }
        openConfig()
        click("重置地图绘制与视角")
        ui.onNodeWithText("退出全屏并展开功能栏", substring = true).assertExists()
        click("取消")
        assertEquals(MapWindowOptions(true, true), settings.mapWindow)
        assertFalse(saved().fullMap)
        click("重置地图绘制与视角")
        click("确认重置")
        assertEquals(MapWindowOptions(), settings.mapWindow)
        assertEquals(MapWindowOptions(), LocalSettings(ui.activity).mapWindow)
        assertTrue(saved().fullMap && saved().info.collapsed)
    }

    @Test fun resetFieldsKeepsOtherSectionsAndAllResetRequiresConfirmationAtLargeFont() {
        val terminal = model()
        ui.runOnIdle {
            RuntimeEnvironment.setFontScale(1.6f)
            terminal.settings.setMapFullscreen(true)
            terminal.settings.setMapPanelsHidden(true)
            terminal.settings.change {
                it.copy(nickname = "Keep name", squad = setOf("Keep wing"),
                    info = it.info.copy(players = it.info.players.copy(normal = emptySet()), hold = true,
                        circleEnabled = true, radiusPercent = 45))
            }
        }
        openConfig()
        val before = saved()
        click("重置玩家显示字段")
        click("确认重置")
        assertEquals(before.reset(SettingsSection.PLAYER_FIELDS), saved())
        val cid = terminal.settings.clientId
        click("重置全部配置")
        click("取消")
        assertEquals(MapWindowOptions(true, true), terminal.settings.mapWindow)
        assertEquals(before.reset(SettingsSection.PLAYER_FIELDS), saved())
        click("重置全部配置")
        ui.onNodeWithText("确认重置").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(Preferences(), saved())
        assertEquals(MapWindowOptions(), LocalSettings(ui.activity).mapWindow)
        assertEquals(cid, terminal.settings.clientId)
    }

    @Test fun providerPermissionAndIoErrorsDoNotExposeDocumentDetails() {
        val denied = configurationDocumentError(SecurityException("content://private/secret-$fixtureKey"), false)
        assertTrue(denied.contains("权限"))
        val io = configurationDocumentError(IOException("provider leaked $fixtureKey"), true)
        assertTrue(io.contains("可能不完整"))
        assertFalse(denied.contains(fixtureKey))
        assertFalse(io.contains(fixtureKey))
        openConfig()
        val before = saved()
        returnImport(object : InputStream() {
            override fun read(): Int = throw SecurityException("content://private/$fixtureKey")
        })
        ui.waitUntil(10_000) { ui.onAllNodesWithText(denied).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(denied).performScrollTo().assertIsDisplayed()
        assertEquals(before, saved())
        ui.onAllNodesWithText(fixtureKey, substring = true).assertCountEquals(0)
    }

    @Test fun oversizedAndInvalidUtf8DocumentNeverReachConfirmation() {
        openConfig()
        val before = saved()
        returnImport(ByteArray(MAX_CONFIG_BYTES + 1) { ' '.code.toByte() }.inputStream())
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText("配置文件必须是有效 UTF-8 文本，且不能超过 64 KB").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(before, saved())
        ui.onAllNodesWithText("核对配置变更").assertCountEquals(0)
        returnImport(byteArrayOf(0xc3.toByte(), 0x28).inputStream())
        ui.waitUntil(10_000) { !memory().config.busy }
        assertEquals(before, saved())
        ui.onAllNodesWithText("核对配置变更").assertCountEquals(0)
    }

    @Test fun changedSettingsRequireASecondReviewBeforeApplyingConnectionMerge() {
        val terminal = model()
        openConfig()
        chooseImport(portableConnection())
        ui.runOnIdle { assertTrue(terminal.settings.change { it.copy(nickname = "Changed during review") }) }
        click("应用配置")
        ui.onNodeWithText("当前设置已变化", substring = true).performScrollTo().assertIsDisplayed()
        assertNull(saved().link)
        click("应用配置")
        assertEquals("Changed during review", saved().nickname)
        assertEquals("relay.example", saved().link?.host)
    }

    @Test fun oversizedPasteCannotSaveAnEarlierValidAddressOrEditorDraft() {
        val before = saved()
        ui.onNodeWithText("8111").performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("game.example")
        ui.onNode(hasSetTextAction()).performTextReplacement("x".repeat(4096))
        click("保存")
        ui.onNodeWithText("电脑地址不能超过", substring = true).performScrollTo().assertIsDisplayed()
        assertEquals(before, saved())
        ui.onNodeWithContentDescription("返回").performClick()
        openConfig()
        val source = portableConnection()
        edit(source)
        ui.onNodeWithTag("configuration-text").performTextReplacement("字".repeat(MAX_CONFIG_BYTES / 3 + 1))
        ui.onNodeWithText("配置文本不能超过", substring = true).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("校验并查看摘要").assertIsNotEnabled()
        assertEquals(source, memory().config.text)
        assertEquals(before, saved())
    }

    @Test fun manualLinkDraftSurvivesRotationButCannotSaveAfterAnOversizedSecretPaste() {
        ui.onNodeWithText("数据链").performClick()
        val fields = ui.onAllNodes(hasSetTextAction())
        fields[0].performTextReplacement("relay.example")
        fields[2].performTextReplacement(fixtureKey)
        ui.activityRule.scenario.recreate()
        assertEquals(fixtureKey, memory().connection.key)
        fields[2].performTextReplacement("x".repeat(4096))
        click("保存")
        ui.onNodeWithText("连接密钥不能超过", substring = true).performScrollTo().assertIsDisplayed()
        assertNull(saved().link)
        ui.onNodeWithContentDescription("返回").performClick()
        assertEquals("", memory().connection.key)
    }

    @Test fun independentDraftsSaveAndExportJustTheSelectedProfile() {
        val terminal = model()
        val original = LinkConfig("hub.invalid", 1000, fixtureKey, false, null)
        val directKey = "bc".repeat(16)
        ui.runOnIdle { assertTrue(terminal.settings.change { it.copy(link = original) }) }
        ui.onNodeWithText("数据链").performClick()
        click("FRP 直连")
        val fields = ui.onAllNodes(hasSetTextAction())
        assertEquals("", memory().frp.key)
        fields[0].performTextReplacement("direct.invalid")
        fields[2].performTextReplacement(directKey)
        click("Hub")
        assertEquals(fixtureKey, memory().connection.key)
        click("FRP 直连")
        ui.activityRule.scenario.recreate()
        assertEquals(directKey, memory().frp.key)
        click("保存")
        assertEquals(original, saved().link)
        assertEquals(directKey, saved().frpLink?.key)
        assertEquals(LinkSource.HUB, terminal.link.value.source)
        assertEquals("", memory().frp.key)
        openConfig()
        click("导出仅连接资料")
        ui.onNodeWithText("了解风险并选择保存位置").assertDoesNotExist()
        click("FRP 直连")
        click("了解风险并选择保存位置")
        val text = requireNotNull(memory().config.pendingExport)
        assertTrue(directKey in text)
        assertFalse(fixtureKey in text)
        assertEquals(saved().frpLink, prepareConfig(text, Preferences()).next.frpLink)
    }

    @Test fun invalidSwitchDoesNotChangeSavedHubOrCreateAConnection() {
        val terminal = model()
        ui.onNodeWithText("数据链").performClick()
        click("FRP 直连")
        click("切换并连接")
        ui.onNodeWithText("请填写心跳主机名或 IPv4 地址").performScrollTo().assertIsDisplayed()
        assertEquals(LinkSource.HUB, terminal.link.value.source)
        assertFalse(terminal.link.value.active)
        assertFalse(saved().hasLink)
    }
}
