package com.fishfy.wtmonitorterminal

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.fishfy.wtmonitorterminal.settings.*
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
@Config(sdk = [31], qualifiers = "w320dp-h580dp-port-xhdpi")
class P5OptionsUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun row(label: String) = ui.onNodeWithText(label).performScrollTo()
    private fun click(label: String) = row(label).performClick()
    private fun open(title: String) {
        ui.onNodeWithText("设置").performClick()
        click(title)
        ui.onNodeWithText(title).assertIsDisplayed()
    }
    private fun saved() = ui.runOnIdle { LocalSettings(ui.activity.applicationContext).value.info }

    private fun editNumber(label: String, invalid: String, valid: String, negate: Boolean = false) {
        click(label)
        ui.onNode(hasSetTextAction()).performTextReplacement(invalid)
        ui.onNodeWithText("确定").assertIsNotEnabled()
        ui.onNode(hasSetTextAction()).performTextReplacement(valid)
        if (negate) ui.onNodeWithText("±").performClick()
        ui.onNodeWithText("确定").assertIsEnabled().performClick()
    }

    @Test fun playerGroupsCanBeEmptyAndResetWithoutChangingOtherOptions() {
        open("玩家信息与探测圈")
        fun checkActiveFields() {
            ui.onNodeWithText("装填时间").assertDoesNotExist()
            for (field in PlayerField.entries) ui.onNodeWithText(field.caption).assertExists()
        }
        checkActiveFields()
        row("探测圈半径").assertIsNotEnabled()
        click("开启探测圈")
        editNumber("探测圈半径", "4", "50")
        click("按住显示快捷信息")
        click("玩家 ID")
        click("与本人距离")
        assertTrue(saved().players.normal.isEmpty())
        row("本组未选任何信息，只显示图标。").assertIsDisplayed()
        click("快捷")
        checkActiveFields()
        click("无敌保护")
        click("圈内")
        checkActiveFields()
        click("速度")
        val before = saved()
        assertFalse(PlayerField.SPEED in before.players.circle)
        assertFalse(PlayerField.PROTECTION in before.players.quick)
        click("恢复显示默认")
        checkActiveFields()
        val after = saved()
        assertEquals(before.copy(players = before.players.copy(circle = PlayerField.entries.toSet())), after)
        assertEquals(50, after.radiusPercent)
        assertTrue(after.hold && after.circleEnabled)
        assertTrue(after.players.normal.isEmpty())
        click("开启探测圈")
        row("速度").assertIsNotEnabled().assertIsOn()
        assertEquals(after.copy(circleEnabled = false), saved())
    }

    @Test fun ammoDrawingFiltersAndFieldResetsAreIndependent() {
        open("弹药显示与筛选")
        click("按速度筛选")
        row("速度低于").assertIsNotEnabled()
        click("快捷")
        click("马赫速度")
        click("绘制火箭弹")
        row("按距离筛选").assertIsNotEnabled().assertIsOn()
        row("马赫速度").assertIsNotEnabled().assertIsOff()
        val rockets = saved().rockets
        assertFalse(rockets.draw || rockets.speedOn || AmmoField.MACH in rockets.fields.quick)
        click("炸弹")
        row("按速度筛选").assertIsOff()
        click("按速度筛选")
        editNumber("速度低于", "5001", "0")
        click("默认")
        click("型号")
        click("距离")
        assertTrue(saved().bombs.fields.normal.isEmpty())
        click("恢复显示默认")
        assertEquals(InfoOptions().bombs.copy(speedOn = true, minSpeed = 0), saved().bombs)
        assertEquals(rockets, saved().rockets)
        click("火箭弹")
        click("绘制火箭弹")
        click("快捷")
        row("马赫速度").assertIsEnabled().assertIsOff()
        assertEquals(rockets.copy(draw = true), saved().rockets)
    }

    @Test fun ammoIconSizesPersistIndependentlyAcrossDrawingTogglesRecreationAndResets() {
        open("弹药显示与筛选")
        val reset = "恢复图标尺寸为 18 dp"
        row("18 dp").assertIsDisplayed()
        row(reset).assertIsNotEnabled()
        editNumber("火箭弹图标尺寸", "5", "6")
        click("绘制火箭弹")
        row("火箭弹图标尺寸").assertIsNotEnabled()
        row(reset).assertIsNotEnabled()
        val rockets = InfoOptions().rockets.copy(draw = false, iconSize = 6)
        assertEquals(rockets, saved().rockets)

        click("炸弹")
        row("18 dp").assertIsDisplayed()
        editNumber("炸弹图标尺寸", "49", "48")
        ui.activityRule.scenario.recreate()
        row("炸弹").assertIsSelected()
        row("48 dp").assertIsDisplayed()
        assertEquals(InfoOptions().copy(rockets = rockets, bombs = InfoOptions().bombs.copy(iconSize = 48)), saved())
        click(reset)
        assertEquals(InfoOptions(rockets = rockets), saved())

        click("火箭弹")
        click("绘制火箭弹")
        row("6 dp").assertIsDisplayed().assertIsEnabled()
        click(reset)
        assertEquals(InfoOptions(), saved())
    }

    @Test fun signedClosureAndFractionalDistanceRequireValidThresholds() {
        open("弹药显示与筛选")
        editNumber("接近率低于", "5001", "5000", negate = true)
        editNumber("距离大于", "0.09", "0,1")
        click("按接近率筛选")
        row("接近率低于").assertIsNotEnabled()
        val info = saved()
        assertEquals(-5000, info.rockets.minClosure)
        assertEquals(0.1, info.rockets.maxDistanceKm, 0.0)
        assertFalse(info.rockets.closureOn)
        assertEquals(InfoOptions().bombs, info.bombs)
    }

    @Test fun largeFontAndRecreationPreserveSelectedAmmoAndGroup() {
        ui.runOnIdle { RuntimeEnvironment.setFontScale(1.5f) }
        open("弹药显示与筛选")
        click("炸弹")
        click("快捷")
        click("接近率")
        ui.activityRule.scenario.recreate()
        row("炸弹").assertIsSelected()
        row("快捷").assertIsSelected()
        row("接近率").assertIsDisplayed().assertIsOff()
        row("恢复显示默认").assertIsDisplayed().assertIsEnabled()
        assertFalse(AmmoField.CLOSURE in saved().bombs.fields.quick)
    }

    @Test fun warningDraftsValidateAsGroupsAndKeepTheOtherVehicleType() {
        open("弹药显示与筛选")
        click("启用导弹告警")
        click("绘制火箭弹")
        row("火箭弹图标尺寸").assertIsEnabled()
        row("按速度筛选").assertIsNotEnabled()
        click("展开导弹高级参数")
        val numbers = ui.onAllNodes(hasSetTextAction())
        numbers[1].performScrollTo().performTextReplacement("160")
        click("保存陆战参数")
        assertEquals(ThreatRanges.GROUND, saved().missileWarning.ground)
        row("Q 距离须为正数，近区 < 青色节点 < 外圈，最大 500000 m").assertIsDisplayed()
        numbers[2].performScrollTo().performTextReplacement("180")
        click("空战")
        numbers[4].performScrollTo().performTextReplacement("6.5")
        click("保存空战参数")
        click("陆战")
        click("保存陆战参数")
        val result = saved().missileWarning
        assertEquals(ThreatRanges.AIR.copy(redKm = 6.5), result.air)
        assertEquals(ThreatRanges.GROUND.copy(near = 160.0, cyan = 180.0), result.ground)
        click("恢复陆战距离默认值")
        assertEquals(result.copy(ground = ThreatRanges.GROUND), saved().missileWarning)
    }

    @Test fun aimAndGunDirectionCanBeChangedIndependently() {
        open("玩家信息与探测圈")
        click("炮口朝向")
        click("启用瞄准告警")
        click("闪烁红圈")
        click("展开瞄准高级参数")
        val numbers = ui.onAllNodes(hasSetTextAction())
        numbers[1].performScrollTo().performTextReplacement("30")
        click("保存瞄准参数")
        assertEquals(AimWarning(enabled = true, ring = false), saved().aimWarning)
        numbers[0].performScrollTo().performTextReplacement("35.5")
        click("保存瞄准参数")
        assertEquals(AimWarning(enabled = true, ring = false, radius = 35.5, full = 30.0), saved().aimWarning)
        assertTrue(PlayerField.GUN_HEADING in saved().players.normal)
        assertFalse(PlayerField.HEADING in saved().players.normal)
    }
}
