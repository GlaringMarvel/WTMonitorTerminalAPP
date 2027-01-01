package com.fishfy.wtmonitorterminal

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import com.fishfy.wtmonitorterminal.data.link.LinkStatus
import com.fishfy.wtmonitorterminal.data.link.Snapshot
import com.fishfy.wtmonitorterminal.domain.PlayerDirectory
import com.fishfy.wtmonitorterminal.settings.Preferences
import com.fishfy.wtmonitorterminal.ui.PlayersContent
import com.fishfy.wtmonitorterminal.ui.TerminalTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31], qualifiers = "w393dp-h873dp-port-xhdpi")
class P5PlayersUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val directory = PlayerDirectory()
    private val status = mutableStateOf(LinkStatus(active = true, heartbeat = true, server = 1, label = "正式流"))
    private val prefs = mutableStateOf(Preferences(fullMap = false))
    private var markRefreshes = 0

    private fun accept(frame: Snapshot?) {
        directory.accept(frame, 1, 100, prefs.value.nickname, prefs.value.squad)
    }

    private fun show(frame: Snapshot? = null) {
        ui.runOnIdle {
            accept(frame)
            ui.activity.setContent {
                TerminalTheme(false) {
                    PlayersContent(directory, status.value, prefs.value,
                        onNickname = { prefs.value = prefs.value.copy(nickname = it); accept(null) },
                        onSquad = { prefs.value = prefs.value.copy(squad = it); accept(null) },
                        onMarks = { markRefreshes++ }, openLink = {})
                }
            }
        }
    }

    private fun click(label: String) = ui.onNodeWithText(label).performClick()

    @Test fun clearingNicknameOnlyDropsTheLocalIdentityAfterSaving() {
        val terminal = ui.runOnIdle { ViewModelProvider(ui.activity)[TerminalModel::class.java] }
        val runtime = terminal.mapRuntime
        val frame = rosterFrame(1, testWing)
        ui.runOnIdle {
            assertTrue(terminal.settings.change { it.copy(nickname = "Wing Man", squad = setOf("Fox")) })
            terminal.configure(terminal.settings.value)
            runtime.updateLink(status.value.copy(snapshot = frame))
        }
        click("玩家")
        fun clearDraft() {
            click("本人昵称")
            ui.onNodeWithContentDescription("清空").performClick()
            ui.runOnIdle { assertSame(testWing, runtime.directory.identity.me) }
        }
        clearDraft()
        click("取消")
        ui.runOnIdle { assertEquals("Wing Man", terminal.settings.value.nickname) }
        clearDraft()
        click("保存")
        ui.onNodeWithText("未设置本人昵称，请填写游戏昵称。").assertIsDisplayed()
        ui.runOnIdle {
            assertEquals("", terminal.settings.value.nickname)
            assertNull(runtime.directory.identity.me)
            assertSame(frame, runtime.directory.frame)
            assertTrue(runtime.directory.stale)
            assertEquals(setOf("Fox"), terminal.settings.value.squad)
        }
    }

    @Test fun returningFromMapAndRecreatingTheActivityKeepSideSearchAndDeathFilter() {
        ui.runOnIdle {
            val runtime = ViewModelProvider(ui.activity)[TerminalModel::class.java].mapRuntime
            val rival = testWing.copy(id = 8, enemy = true, name = "Falcon")
            runtime.updateLink(status.value.copy(snapshot = rosterFrame(1, testWing, rival)))
        }
        click("玩家")
        ui.onNodeWithText("友军 · 1").assertIsSelected()
        click("敌军 · 1")
        ui.onNode(hasSetTextAction()).performTextReplacement("Falcon")
        click("隐藏已死亡")
        fun checkSelection() {
            ui.onNodeWithText("敌军 · 1").assertIsSelected()
            ui.onNodeWithText("友军 · 0").assertIsNotSelected()
            ui.onNode(hasSetTextAction()).assertTextContains("Falcon")
            ui.onNodeWithText("隐藏已死亡").assertIsSelected()
        }
        click("地图")
        click("玩家")
        checkSelection()
        ui.activityRule.scenario.recreate()
        checkSelection()
    }

    @Test fun sidesShareSearchAndDeathFilterAndShowOnlyTheirOwnRowsAndCounts() {
        val rival = testWing.copy(id = 8, enemy = true, name = "Falcon", state = 1)
        show(rosterFrame(1, testWing, rival, testWing.copy(id = 9, name = "Fox", vehicle = "F-5")))
        ui.onNodeWithText("友军 · 2").assertIsSelected()
        ui.onNodeWithText("敌军 · 1").assertIsNotSelected()
        ui.onNodeWithText("Wing Man").assertIsDisplayed()
        ui.onNodeWithText("Falcon").assertDoesNotExist()
        ui.onNode(hasSetTextAction()).performTextReplacement("f-16")
        ui.onNodeWithText("友军 · 1").assertIsSelected()
        ui.onNodeWithText("Fox").assertDoesNotExist()
        click("敌军 · 1")
        ui.onNodeWithText("敌军 · 1").assertIsSelected()
        ui.onNodeWithText("Falcon").assertIsDisplayed()
        ui.onNodeWithText("Wing Man").assertDoesNotExist()
        click("隐藏已死亡")
        ui.onNodeWithText("敌军 · 0").assertIsSelected()
        ui.onNodeWithText("没有符合筛选条件的玩家").assertIsDisplayed()
        click("友军 · 1")
        ui.onNodeWithText("隐藏已死亡").assertIsSelected()
        ui.onNodeWithText("Wing Man").assertIsDisplayed()
        ui.onNodeWithText("Fox").assertDoesNotExist()
        ui.onNodeWithContentDescription("清除搜索").performClick()
        ui.onNodeWithText("友军 · 2").assertIsSelected()
        click("敌军 · 0")
        click("隐藏已死亡")
        ui.onNodeWithText("Falcon").assertIsDisplayed()
        ui.runOnIdle { accept(rosterFrame(2, testWing)) }
        ui.onNodeWithText("敌军 · 0").assertIsSelected()
        ui.onNodeWithText("暂无敌军玩家").assertIsDisplayed()
        ui.onNodeWithText("Wing Man").assertDoesNotExist()
    }

    @Test fun sideTabsRemainFixedAtTheBottomOfLongListsAndBothSwitchesStartAtTheTop() {
        val players = List(40) { i ->
            testWing.copy(slot = i, id = i + 1L, enemy = i >= 20, name = "Pilot $i")
        }
        show(rosterFrame(1, *players.toTypedArray()))
        val list = ui.onNodeWithTag("players-list")
        val allies = ui.onNodeWithText("友军 · 20")
        val enemies = ui.onNodeWithText("敌军 · 20")
        val enemyBounds = enemies.fetchSemanticsNode().boundsInRoot
        list.performScrollToNode(hasText("Pilot 19"))
        ui.onNodeWithText("Pilot 19").assertIsDisplayed()
        assertEquals(enemyBounds, enemies.fetchSemanticsNode().boundsInRoot)
        enemies.assertIsDisplayed().performClick()
        ui.onNodeWithText("Pilot 20").assertIsDisplayed()
        list.performScrollToNode(hasText("Pilot 39"))
        ui.onNodeWithText("Pilot 39").assertIsDisplayed()
        allies.assertIsDisplayed().performClick()
        ui.onNodeWithText("Pilot 0").assertIsDisplayed()
    }

    @Test fun reorderingAfterDeathKeepsOpenMenuBoundToTheOriginalPlayer() {
        val next = testWing.copy(id = 8, slot = 1, name = "Kite")
        show(rosterFrame(1, testWing, next))
        val wing = ui.onNodeWithText("Wing Man")
        val kite = ui.onNodeWithText("Kite")
        assertTrue(wing.fetchSemanticsNode().boundsInRoot.top < kite.fetchSemanticsNode().boundsInRoot.top)
        wing.performClick()
        ui.onNodeWithText("标记").assertIsDisplayed()
        ui.runOnIdle { accept(rosterFrame(2, testWing.copy(state = 1), next)) }
        click("标记")
        assertTrue(kite.fetchSemanticsNode().boundsInRoot.top < wing.fetchSemanticsNode().boundsInRoot.top)
        ui.runOnIdle {
            assertEquals(testWing.id, directory.rows.single { it.marked }.id)
            accept(rosterFrame(3, testWing, next))
        }
        assertTrue(wing.fetchSemanticsNode().boundsInRoot.top < kite.fetchSemanticsNode().boundsInRoot.top)
    }

    @Test fun emptySideAndStaleDataStillAllowSwitchingButNotEditingPlayers() {
        val rival = testWing.copy(enemy = true, id = 8, name = "Falcon")
        show(rosterFrame(1, rival))
        ui.onNodeWithText("暂无友军玩家").assertIsDisplayed()
        click("敌军 · 1")
        ui.onNodeWithText("更多").assertIsEnabled()
        ui.runOnIdle { accept(rosterFrame(2, testWing, rival)); directory.tick(3100) }
        ui.onNodeWithText("敌军 · 1").assertIsSelected()
        ui.onNodeWithText("Falcon").assertIsDisplayed()
        ui.onNodeWithText("更多").assertIsNotEnabled()
        click("友军 · 1")
        ui.onNodeWithText("Wing Man").assertIsDisplayed()
        ui.onNodeWithText("更多").assertIsNotEnabled()
    }

    @Test fun selectedSideSurvivesActivityRecreationEvenBeforeTheFirstFrame() {
        click("玩家")
        ui.onNodeWithText("友军 · 0").assertIsSelected()
        click("敌军 · 0")
        ui.activityRule.scenario.recreate()
        ui.onNodeWithText("敌军 · 0").assertIsSelected()
        ui.onNodeWithText("友军 · 0").assertIsNotSelected()
    }

    @Test fun noFrameEmptyFilteredAndStaleAreDifferentAndLiveDataRecovers() {
        show()
        ui.onNodeWithText("等待首帧", substring = true).assertIsDisplayed()
        ui.runOnIdle { accept(rosterFrame(1)) }
        ui.onNodeWithText("本帧名单为空").assertIsDisplayed()
        ui.runOnIdle { accept(rosterFrame(2, testWing.copy(state = 1))) }
        ui.onNode(hasSetTextAction()).performTextReplacement("missing")
        ui.onNodeWithText("没有符合筛选条件的玩家").assertIsDisplayed()
        ui.onNode(hasSetTextAction()).performTextReplacement("f-16")
        ui.onNodeWithText("Wing Man").assertIsDisplayed()
        click("隐藏已死亡")
        ui.onNodeWithText("Wing Man").assertDoesNotExist()
        click("隐藏已死亡")
        ui.runOnIdle { directory.tick(3100) }
        ui.onNodeWithText("数据已过期 · 末帧只读").assertIsDisplayed()
        ui.onNodeWithText("更多").assertIsNotEnabled()
        ui.runOnIdle { accept(rosterFrame(3, testWing)) }
        ui.onNodeWithText("更多").assertIsEnabled()
        ui.runOnIdle { status.value = LinkStatus() }
        ui.onNodeWithText("数据链未连接 · 末帧只读").assertIsDisplayed()
        ui.onNodeWithText("更多").assertIsNotEnabled()
    }

    @Test fun rowMenuLongPressConfirmationAndOfflineSquadManagement() {
        show(rosterFrame(1, testWing))
        click("更多")
        click("设为组队队友")
        ui.onNodeWithText("组队队友").assertIsDisplayed()
        ui.onNodeWithText("Wing Man").performTouchInput { longClick() }
        click("标记")
        ui.onNodeWithContentDescription("已标记").assertExists()
        click("清空所有标记")
        click("取消")
        ui.runOnIdle { assertTrue(directory.hasMarks) }
        click("清空所有标记")
        click("确认清空")
        ui.runOnIdle {
            assertEquals(2, markRefreshes)
            assertFalse(directory.hasMarks)
            assertEquals(setOf("Wing Man"), prefs.value.squad)
            directory.boundary()
            status.value = LinkStatus()
        }
        click("组队名单")
        click("移除")
        ui.onNodeWithText("暂无组队队友").assertIsDisplayed()
        click("完成")
        ui.runOnIdle { assertTrue(prefs.value.squad.isEmpty()) }
    }

    @Test fun zeroIdCannotMarkAndDeadSelfHasNoEnabledMenuAfterNicknameChange() {
        show(rosterFrame(1, testWing.copy(id = 0, state = 1)))
        click("更多")
        ui.onNodeWithText("标记").assertIsNotEnabled()
        click("设为组队队友")
        click("本人昵称")
        ui.onNode(hasSetTextAction()).performTextReplacement("wing man")
        click("保存")
        ui.onNodeWithText("本人已阵亡").assertIsDisplayed()
        ui.onNodeWithText("本人").assertIsDisplayed()
        ui.onNodeWithText("更多").assertIsNotEnabled()
        ui.onNodeWithText("组队队友").assertDoesNotExist()
    }

    @Test fun skippingTheEmptyFrameInCompositionCannotRetargetAnOpenMenu() {
        show(rosterFrame(10, testWing))
        click("更多")
        ui.onNodeWithText("标记").assertIsDisplayed()
        ui.runOnIdle {
            accept(rosterFrame(11))
            accept(rosterFrame(12, testWing))
        }
        ui.onNodeWithText("标记").assertDoesNotExist()
        click("更多")
        ui.runOnIdle {
            directory.boundary()
            accept(rosterFrame(1, testWing))
        }
        ui.onNodeWithText("设为组队队友").assertDoesNotExist()
        click("更多")
        click("标记")
        click("清空所有标记")
        ui.runOnIdle {
            directory.boundary()
            accept(rosterFrame(1, testWing))
            assertTrue(directory.setMark(testWing.id, true))
        }
        ui.onNodeWithText("确认清空").assertDoesNotExist()
        ui.onNodeWithContentDescription("已标记").assertExists()
    }
}
