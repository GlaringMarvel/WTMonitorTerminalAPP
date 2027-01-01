package com.fishfy.wtmonitorterminal.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fishfy.wtmonitorterminal.Detail
import com.fishfy.wtmonitorterminal.TerminalModel
import com.fishfy.wtmonitorterminal.data.link.LinkStatus
import com.fishfy.wtmonitorterminal.domain.*
import com.fishfy.wtmonitorterminal.settings.Preferences

@Composable
fun PlayersPage(terminal: TerminalModel, open: (Detail) -> Unit) {
    val status by terminal.link.collectAsState()
    val settings = terminal.settings
    var saveFailed by remember { mutableStateOf(false) }
    fun change(edit: (Preferences) -> Preferences) {
        saveFailed = !settings.change(edit)
        if (!saveFailed) terminal.configure(settings.value)
    }
    if (saveFailed) AlertDialog(onDismissRequest = { saveFailed = false }, text = { Text(CONFIG_SAVE_ERROR) },
        confirmButton = { TextButton({ saveFailed = false }) { Text("关闭") } })
    PlayersContent(terminal.mapRuntime.directory, status, settings.value,
        onNickname = { name -> change { it.copy(nickname = name) } },
        onSquad = { squad -> change { it.copy(squad = squad) } },
        onMarks = { terminal.mapRuntime.refreshDirectory() },
        openLink = { open(Detail.Link) })
}

@Composable
internal fun PlayersContent(
    directory: PlayerDirectory, status: LinkStatus, prefs: Preferences,
    onNickname: (String) -> Unit, onSquad: (Set<String>) -> Unit,
    onMarks: () -> Unit, openLink: () -> Unit
) {
    val version by directory.changes.collectAsState()
    val rows = remember(directory, version) { directory.rows }
    val identity = directory.identity
    val hasFrame = directory.frame != null
    val stale = hasFrame && (directory.stale || status.stale || !status.active)
    val epoch = directory.epoch
    val hasMarks = directory.hasMarks
    var showEnemies by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()
    var query by rememberSaveable { mutableStateOf("") }
    var hideDead by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var managing by rememberSaveable { mutableStateOf(false) }
    var clearing by remember(directory, epoch, stale, hasMarks) { mutableStateOf(false) }
    var menu by remember(directory, epoch, stale) { mutableStateOf<PlayerTarget?>(null) }
    BackHandler(editing) { editing = false }
    val (enemies, allies) = remember(rows, query, hideDead) {
        rows.filterPlayers(query, hideDead).partition { it.enemy }
    }
    val visible = if (showEnemies) enemies else allies
    fun selectSide(enemy: Boolean) {
        if (showEnemies == enemy) return
        menu = null
        showEnemies = enemy
        listState.requestScrollToItem(0)
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader("玩家") { TextButton({ managing = true }) { Text("组队名单") } }
        val contentWidth = Modifier.align(Alignment.CenterHorizontally).widthIn(max = 680.dp).fillMaxWidth()
        Row(contentWidth.padding(horizontal = 16.dp).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            RosterTab("友军 · ${allies.size}", !showEnemies) { selectSide(false) }
            RosterTab("敌军 · ${enemies.size}", showEnemies) { selectSide(true) }
        }
        LazyColumn(contentWidth.testTag("players-list"), state = listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
            item {
                SectionHeader("本机身份")
                if (editing) NicknameEditor(prefs.nickname, { editing = false }) {
                    onNickname(it)
                    editing = false
                } else Panel {
                    Entry(Glyph.User, "本人昵称", prefs.nickname.ifBlank { "未设置" }, { editing = true }) {
                        Symbol(Glyph.Pen, 17, colors.outline)
                    }
                }
                Hint(when {
                    normalizeName(prefs.nickname).isEmpty() -> "未设置本人昵称，请填写游戏昵称。"
                    !hasFrame -> "等待数据链提供玩家列表，尚未识别本人。"
                    stale -> "末帧识别结果 · ${identity.message}"
                    else -> identity.message
                })
                if (!hasFrame) {
                    EmptyPlayers(when {
                        !status.active && !prefs.hasLink -> "尚未配置数据链"
                        !status.active -> "数据链未连接"
                        else -> "等待首帧 · ${status.label}"
                    }, openLink)
                } else {
                    FlowRow(Modifier.fillMaxWidth().clickable(onClick = openLink).heightIn(min = 48.dp)
                        .padding(horizontal = 6.dp), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.Center) {
                        val label = when {
                            !status.active -> "数据链未连接 · 末帧只读"
                            stale -> "数据已过期 · 末帧只读"
                            else -> status.label
                        }
                        Text(label, fontSize = 14.sp,
                            color = if (stale) colors.error else colors.primary)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("已收 ${status.count} 帧", Modifier.weight(1f, fill = false),
                                fontSize = 13.sp, color = colors.onSurfaceVariant)
                            Symbol(Glyph.Right, 16, colors.outline)
                        }
                    }
                    if (rows.isEmpty()) Hint("本帧名单为空") else {
                        if (!editing) OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(),
                            singleLine = true, shape = RoundedCornerShape(16.dp),
                            leadingIcon = { Symbol(Glyph.Search, 20, colors.outline) },
                            placeholder = { Text("搜索昵称或载具型号") },
                            trailingIcon = {
                                if (query.isNotEmpty()) IconButton({ query = "" }) {
                                    Symbol(Glyph.Close, description = "清除搜索")
                                }
                            })
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            FilterChip(hideDead, { hideDead = !hideDead }, label = { Text("隐藏已死亡") },
                                leadingIcon = if (hideDead) ({ Symbol(Glyph.Check, 16) }) else null)
                            TextButton({ clearing = true }, enabled = hasMarks && !stale) { Text("清空所有标记") }
                        }
                        if (visible.isEmpty()) Hint(when {
                            rows.any { it.enemy == showEnemies } -> "没有符合筛选条件的玩家"
                            showEnemies -> "暂无敌军玩家"
                            else -> "暂无友军玩家"
                        })
                    }
                }
            }
            items(visible) { row ->
                key(row.target) { RosterRow(row, stale) { menu = row.target } }
            }
        }
    }

    val selected = menu?.let { target -> rows.firstOrNull { it.target === target } }
    if (selected != null) PlayerMenu(selected, dismiss = { menu = null },
        mark = {
            menu = null
            if (directory.setMark(selected.target, !selected.marked)) onMarks()
        }, squad = {
            menu = null
            directory.squadAfter(selected.target, !selected.squad)?.let(onSquad)
        })
    if (clearing) AlertDialog(onDismissRequest = { clearing = false },
        text = { PlayerDialogBody("清空所有标记？") { Text("仅清除本机本局的玩家准星，组队名单不变。") } },
        confirmButton = { TextButton({
            clearing = false
            if (directory.clearMarks(epoch)) onMarks()
        }) { Text("确认清空", color = colors.error) } },
        dismissButton = { TextButton({ clearing = false }) { Text("取消") } })
    if (managing) SquadDialog(prefs.squad, { managing = false }) {
        onSquad(prefs.squad.withoutSquadName(it))
    }
}

@Composable
private fun RowScope.RosterTab(label: String, selected: Boolean, select: () -> Unit) {
    Box(Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
        .background(if (selected) colors.primaryContainer else colors.surface)
        .selectable(selected, role = Role.Tab, onClick = select)
        .heightIn(min = 48.dp).padding(4.dp), contentAlignment = Alignment.Center) {
        Text(label, color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
            fontSize = 15.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
    }
}

@Composable
private fun NicknameEditor(initial: String, cancel: () -> Unit, save: (String) -> Unit) {
    var nickname by rememberSaveable { mutableStateOf(initial) }
    OutlinedTextField(nickname, { nickname = it }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text("本人昵称") }, shape = RoundedCornerShape(16.dp),
        placeholder = { Text("请输入游戏昵称") },
        trailingIcon = {
            if (nickname.isNotEmpty()) IconButton({ nickname = "" }) {
                Symbol(Glyph.Close, description = "清空")
            }
        })
    FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End)) {
        TextButton(cancel) { Text("取消") }
        if (nickname.trim().toByteArray().size > 64) Text("本人昵称不能超过 64 个 UTF-8 字节", color = colors.error)
        else PrimaryButton("保存", { save(nickname.trim()) })
    }
}

@Composable
private fun EmptyPlayers(message: String, openLink: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(76.dp).background(colors.primaryContainer, CircleShape), Alignment.Center) {
            Symbol(Glyph.People, 38, colors.primary)
        }
        Spacer(Modifier.height(16.dp))
        Text("暂无玩家数据", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = colors.onBackground)
        Hint(message)
        TextButton(openLink) {
            Text("数据链设置", fontSize = 16.sp)
            Symbol(Glyph.Right, 15, colors.primary)
        }
    }
}

@Composable
private fun RosterRow(row: PlayerRow, stale: Boolean, more: () -> Unit) {
    val enabled = !stale && (row.canMark || row.canSquad)
    val tint = when {
        stale || row.dead -> colors.onSurfaceVariant
        row.enemy -> colors.error
        else -> colors.secondary
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp).background(colors.surface, RoundedCornerShape(16.dp))
        .combinedClickable(enabled = enabled, onClick = more, onLongClick = more)
        .padding(start = 12.dp, end = 4.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(20.dp), Alignment.Center) {
            if (row.marked) Crosshair() else Box(Modifier.size(8.dp).background(tint, CircleShape))
        }
        Column(Modifier.weight(1f)) {
            Text(row.name.ifBlank { "昵称待识别" }, fontWeight = FontWeight.SemiBold,
                color = colors.onSurface, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(row.vehicle.ifBlank { "型号未知" }, color = colors.onSurfaceVariant,
                fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (row.squad) Symbol(Glyph.People, 16, if (colors.surface.luminance() > .5f)
                    Color(0xFF258000) else Color(0xFF39D921))
                val role = when {
                    row.self -> "本人"
                    row.locked -> "已锁定"
                    row.squad -> "组队队友"
                    row.enemy -> "敌军"
                    else -> "友军"
                }
                Text(role, color = colors.onSurfaceVariant, fontSize = 13.sp)
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(if (stale) "末帧" else if (row.dead) "阵亡" else "存活", color = tint, fontSize = 14.sp)
            TextButton(more, enabled = enabled) { Text("更多") }
        }
    }
}

@Composable
private fun Crosshair() {
    val gold = if (colors.surface.luminance() > .5f) Color(0xFFA67300) else Color(0xFFFFC333)
    Canvas(Modifier.size(20.dp).semantics { contentDescription = "已标记" }) {
        val width = 1.8.dp.toPx()
        drawCircle(gold, size.minDimension * .34f, style = Stroke(width))
        drawLine(gold, Offset(0f, center.y), Offset(size.width, center.y), width)
        drawLine(gold, Offset(center.x, 0f), Offset(center.x, size.height), width)
    }
}

// A fixed two-line title can consume the entire body of a short landscape dialog at large font sizes.
@Composable
private fun PlayerDialogBody(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Text(title, style = MaterialTheme.typography.headlineSmall, color = colors.onSurface,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(16.dp))
        content()
    }
}

@Composable
private fun PlayerMenu(row: PlayerRow, dismiss: () -> Unit, mark: () -> Unit, squad: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss,
        text = {
            PlayerDialogBody(row.name.ifBlank { "昵称待识别" }) {
                TextButton(mark, Modifier.fillMaxWidth(), enabled = row.canMark) {
                    Text(if (row.marked) "取消标记" else "标记")
                }
                if (!row.enemy) TextButton(squad, Modifier.fillMaxWidth(), enabled = row.canSquad) {
                    Text(if (row.squad) "取消组队队友" else "设为组队队友")
                }
                if (!row.canMark) Hint("编号为 0，不能标记。")
                if (!row.enemy && !row.canSquad) Hint("缺少昵称，不能加入组队名单。")
            }
        }, confirmButton = { TextButton(dismiss) { Text("取消") } })
}

@Composable
private fun SquadDialog(saved: Set<String>, dismiss: () -> Unit, remove: (String) -> Unit) {
    val names = remember(saved) { saved.distinctBy(::normalizeName).sortedBy(::normalizeName) }
    AlertDialog(onDismissRequest = dismiss, text = {
        PlayerDialogBody("组队名单") {
            Hint("从友军的“更多”中添加。名单保存在本机，同名友军一并匹配。")
            if (names.isEmpty()) Hint("暂无组队队友")
            names.forEach { name ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(name, Modifier.weight(1f))
                    TextButton({ remove(name) }) { Text("移除", color = colors.error) }
                }
            }
        }
    }, confirmButton = { TextButton(dismiss) { Text("完成") } })
}
