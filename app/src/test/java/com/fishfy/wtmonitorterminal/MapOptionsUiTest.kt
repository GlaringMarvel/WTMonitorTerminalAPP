package com.fishfy.wtmonitorterminal

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import com.fishfy.wtmonitorterminal.data.maps.LibraryMap
import com.fishfy.wtmonitorterminal.data.maps.MapKind
import com.fishfy.wtmonitorterminal.data.maps.MapLibraryState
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
class MapOptionsUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun click(text: String) = ui.onNodeWithText(text).performClick()
    private fun clickInScroll(text: String) = ui.onNodeWithText(text).performScrollTo().performClick()
    private fun back() = ui.onNodeWithContentDescription("返回").performClick()
    private fun model() = ui.runOnIdle { ViewModelProvider(ui.activity)[TerminalModel::class.java] }
    private fun saved() = ui.runOnIdle { LocalSettings(ui.activity.applicationContext).value }

    private fun openMapSourceActions(manual: Boolean, fontScale: Float = 1f): TerminalModel {
        val settings = model().settings
        ui.runOnIdle {
            assertTrue(settings.change { it.copy(orientation = Orientation.System) })
            RuntimeEnvironment.setFontScale(fontScale)
        }
        ui.activityRule.scenario.recreate()
        assertEquals(fontScale, ui.activity.resources.configuration.fontScale, .01f)
        val terminal = model()
        ui.waitUntil(10_000) { ui.runOnIdle { !terminal.library.state.value.loading } }
        if (manual) {
            val directory = ui.activity.cacheDir.resolve("source-actions-map").apply { mkdirs() }
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            try {
                directory.resolve("base.png").outputStream().use {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally {
                bitmap.recycle()
            }
            val map = LibraryMap("source-actions", "布局测试地图", MapKind.GROUND, null, directory, emptyList())
            ui.runOnIdle {
                terminal.mapRuntime.updateLibrary(MapLibraryState(loading = false, catalog = listOf(map)))
                terminal.mapRuntime.selectManual(map.scene)
            }
            // Let the main dispatcher publish the result of the asynchronous bitmap decode.
            ui.waitUntil(10_000) { ui.runOnIdle { !terminal.mapRuntime.state.value.loading } }
            val selected = terminal.mapRuntime.state.value
            assertTrue("Manual selection failed: ${selected.problem} ${selected.message}", selected.manualSelection)
            assertEquals(map.scene, selected.selected?.scene)
        }
        click("设置")
        clickInScroll("地图设置")
        return terminal
    }

    private fun assertBrowseOpensLibrary() {
        ui.onNodeWithText("浏览地图并手动指定").performScrollTo().assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp).performTouchInput { click() }
        ui.onNodeWithText("地图库").assertIsDisplayed()
    }

    private fun assertManualSourceActions(terminal: TerminalModel) {
        val savedSource = saved().mapSource
        val browse = ui.onNodeWithText("浏览地图并手动指定").performScrollTo().assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val restore = ui.onNodeWithText("恢复保存的地图来源").assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val browseBounds = browse.fetchSemanticsNode().boundsInRoot
        val restoreBounds = restore.fetchSemanticsNode().boundsInRoot
        val gap = 12f * ui.activity.resources.displayMetrics.density
        assertEquals(gap, browseBounds.top - restoreBounds.bottom, 1f)
        assertEquals(restoreBounds.left, browseBounds.left, 1f)
        assertEquals(restoreBounds.right, browseBounds.right, 1f)
        assertBrowseOpensLibrary()
        back()
        ui.runOnIdle { assertTrue(terminal.mapRuntime.state.value.manualSelection) }
        restore.performScrollTo().assertIsDisplayed().performTouchInput { click() }
        ui.runOnIdle { assertFalse(terminal.mapRuntime.state.value.manualSelection) }
        assertEquals(savedSource, saved().mapSource)
        ui.onNodeWithText("恢复保存的地图来源").assertDoesNotExist()
        assertBrowseOpensLibrary()
    }

    @Test fun manualMapSourceButtonsHaveTwelveDpGapAndIndependentTouchTargets() {
        assertManualSourceActions(openMapSourceActions(manual = true))
    }

    @Test fun savedMapSourceShowsOnlyTheReachableBrowseButton() {
        val terminal = openMapSourceActions(manual = false)
        ui.runOnIdle { assertFalse(terminal.mapRuntime.state.value.manualSelection) }
        ui.onNodeWithText("恢复保存的地图来源").assertDoesNotExist()
        assertBrowseOpensLibrary()
    }

    @Config(sdk = [31], qualifiers = "w740dp-h360dp-land-xhdpi")
    @Test fun largeTextShortLandscapeKeepsManualMapSourceButtonsSeparateAndReachable() {
        val terminal = openMapSourceActions(manual = true, fontScale = 1.5f)
        assertEquals(Configuration.ORIENTATION_LANDSCAPE, ui.activity.resources.configuration.orientation)
        assertManualSourceActions(terminal)
    }

    @Config(sdk = [31], qualifiers = "w740dp-h360dp-land-xhdpi")
    @Test fun largeTextShortLandscapeKeepsSavedMapSourceBrowseReachable() {
        val terminal = openMapSourceActions(manual = false, fontScale = 1.5f)
        assertEquals(Configuration.ORIENTATION_LANDSCAPE, ui.activity.resources.configuration.orientation)
        ui.runOnIdle { assertFalse(terminal.mapRuntime.state.value.manualSelection) }
        ui.onNodeWithText("恢复保存的地图来源").assertDoesNotExist()
        assertBrowseOpensLibrary()
    }

    @Test fun linkFollowSuspendsButPreservesTheSelected8111ModeAndPrecision() {
        val settings = model().settings
        ui.runOnIdle { settings.change { it.copy(linkFollow = it.linkFollow.copy(zoom = 3.218374)) } }
        click("设置")
        clickInScroll("玩家信息与探测圈")
        clickInScroll("数据链跟随本人")
        clickInScroll("跟随倍率")
        click("确定")
        assertEquals(3.218374, saved().linkFollow.zoom, 0.0)
        clickInScroll("跟随倍率")
        for (bad in listOf("", "0.24", "0.251", "50.01", "NaN")) {
            ui.onNode(hasSetTextAction()).performTextReplacement(bad)
            ui.onNodeWithText("确定").assertIsNotEnabled()
        }
        ui.onNode(hasSetTextAction()).performTextReplacement("0.25")
        click("确定")
        assertEquals(.25, saved().linkFollow.zoom, 0.0)
        clickInScroll("手动查看后暂停")
        ui.onNode(hasSetTextAction()).performTextReplacement("30")
        click("确定")
        assertEquals(30, saved().linkFollow.pauseSeconds)
        assertTrue(saved().display.autoZoom)
        back()
        clickInScroll("地图显示")
        ui.onNodeWithText("自动放大地图").performScrollTo().assertIsOff()
        clickInScroll("数据链跟随本人")
        ui.onNodeWithText("自动放大地图").performScrollTo().assertIsOn()
        for (label in listOf("跟随本人", "固定裁切", "自动放大地图")) {
            clickInScroll("数据链跟随本人")
            ui.onNodeWithText(label).performScrollTo().assertIsOff().performClick()
            assertFalse(saved().linkFollow.enabled)
            ui.onNodeWithText(label).performScrollTo().assertIsOn()
        }
    }

    @Test fun mapDisplayPagePersistsAndNavigatesToMapSettings() {
        click("设置")
        clickInScroll("地图显示")
        ui.onNodeWithText("自动放大地图").performScrollTo().assertIsOn()
        clickInScroll("跟随本人")
        clickInScroll("显示预计结束时间")
        assertTrue(saved().display.follow)
        assertFalse(saved().display.showEta)
        assertFalse(saved().display.autoZoom)
        clickInScroll("战局地图")
        ui.onNodeWithText("地图设置").assertIsDisplayed()
        clickInScroll("完全数据链绘制")
        assertFalse(saved().fullMap)
        assertTrue(saved().display.follow)
        assertFalse(saved().display.showEta)
        back()
        ui.onNodeWithText("地图显示").assertIsDisplayed()
        ui.onNodeWithText("跟随本人").performScrollTo().assertIsOn()
    }

    @Test fun mapEffectsRetainPreferencesWhileDisabledByDrawingMode() {
        click("设置")
        clickInScroll("地图设置")
        ui.onNodeWithText("敌军超视野箭头").performScrollTo().assertIsDisplayed()
        clickInScroll("友军阵亡标记")
        assertTrue(saved().effects.allyCross)
        ui.onNodeWithText("出生点不透明度").performScrollTo().assertIsDisplayed()
        clickInScroll("完全数据链绘制")
        ui.onNodeWithText("友军阵亡标记和公开任务布局仅在完全数据链绘制时可用。")
            .performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("友军阵亡标记").performScrollTo().assertIsNotEnabled().assertIsOn()
        assertTrue(saved().effects.allyCross)
        clickInScroll("完全数据链绘制")
        ui.onNodeWithText("友军阵亡标记").performScrollTo().assertIsEnabled().assertIsOn()
    }

    @Test fun cameraOptionsAreMutuallyExclusive() {
        click("设置")
        clickInScroll("地图显示")
        clickInScroll("固定裁切")
        assertTrue(saved().fixedCrop)
        assertFalse(saved().display.autoZoom)
        assertFalse(saved().display.follow)
        clickInScroll("跟随本人")
        assertTrue(saved().display.follow)
        assertFalse(saved().fixedCrop)
        assertFalse(saved().display.autoZoom)
        clickInScroll("自动放大地图")
        assertTrue(saved().display.autoZoom)
        assertFalse(saved().fixedCrop)
        assertFalse(saved().display.follow)
    }

    @Test fun numericDialogsRejectInvalidDurationsAndKeepValues() {
        click("设置")
        clickInScroll("地图设置")
        clickInScroll("敌军阵亡标记")
        clickInScroll("敌军标记时长")
        ui.onNode(hasSetTextAction()).performTextReplacement("4")
        ui.onNodeWithText("确定").assertIsNotEnabled()
        assertEquals(120, saved().effects.enemySeconds)
        ui.onNode(hasSetTextAction()).performTextReplacement("1800")
        ui.onNodeWithText("确定").assertIsEnabled().performClick()
        assertEquals(1800, saved().effects.enemySeconds)
        clickInScroll("敌军标记时长")
        ui.onNode(hasSetTextAction()).performTextReplacement("120.5")
        ui.onNodeWithText("确定").assertIsNotEnabled()
        click("取消")
        assertEquals(1800, saved().effects.enemySeconds)
    }

    @Test fun vehicleEditorsAcceptSixAndRejectFiveWithSeparateDefaults() {
        click("设置")
        clickInScroll("地图设置")
        assertEquals(18, saved().effects.airSize)
        assertEquals(24, saved().effects.groundSize)
        for (label in listOf("空战载具尺寸", "地面载具尺寸")) {
            clickInScroll(label)
            val input = ui.onNode(hasSetTextAction())
            input.performTextReplacement("5")
            ui.onNodeWithText("确定").assertIsNotEnabled()
            input.performTextReplacement("48")
            ui.onNodeWithText("确定").assertIsEnabled()
            input.performTextReplacement("6")
            ui.onNodeWithText("确定").assertIsEnabled().performClick()
            assertEquals(6, saved().effects.airSize)
        }
        assertEquals(6, saved().effects.groundSize)
        ui.activityRule.scenario.recreate()
        assertEquals(6, model().settings.value.effects.groundSize)
    }

    @Test fun nestedSettingsBackStackSurvivesRecreation() {
        click("设置")
        clickInScroll("地图显示")
        clickInScroll("战局地图")
        clickInScroll("浏览地图并手动指定")
        ui.onNodeWithText("地图库").assertIsDisplayed()
        ui.activityRule.scenario.recreate()
        ui.onNodeWithText("地图库").assertIsDisplayed()
        back()
        ui.onNodeWithText("地图设置").assertIsDisplayed()
        back()
        ui.onNodeWithText("地图显示").assertIsDisplayed()
        back()
        ui.onNodeWithText("屏幕方向").performScrollTo().assertIsDisplayed()
    }

    @Test fun largeTextKeepsLowerOptionsReachable() {
        ui.runOnIdle { RuntimeEnvironment.setFontScale(1.5f) }
        click("设置")
        clickInScroll("地图显示")
        ui.onNodeWithText("清除轨迹与历史标记").performScrollTo().assertIsDisplayed()
        clickInScroll("战局地图")
        ui.onNodeWithText("地面图出生点").performScrollTo().assertIsDisplayed()
    }

    @Test fun inMemoryChangesNormalizeBeforeSaving() {
        val terminal = model()
        ui.runOnIdle {
            terminal.settings.change { it.copy(display = it.display.copy(followZoom = Double.NaN)) }
        }
        assertEquals(1.0, saved().display.followZoom, 0.0)
        ui.runOnIdle { assertEquals(1.0, terminal.settings.value.display.followZoom, 0.0) }
    }
}
