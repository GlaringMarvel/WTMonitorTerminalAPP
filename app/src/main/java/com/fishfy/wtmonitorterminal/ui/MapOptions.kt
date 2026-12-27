package com.fishfy.wtmonitorterminal.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.fishfy.wtmonitorterminal.TerminalModel
import com.fishfy.wtmonitorterminal.data.maps.MapRuntimeState
import com.fishfy.wtmonitorterminal.data.maps.PublicLayout
import com.fishfy.wtmonitorterminal.settings.LinkEffects
import com.fishfy.wtmonitorterminal.settings.VEHICLE_SIZE_RANGE
import com.fishfy.wtmonitorterminal.settings.MapDisplay
import kotlin.math.roundToInt

@Composable
internal fun MapSwitch(label: String, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, enabled, Role.Switch, onValueChange = change)
        .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f).alpha(if (enabled) 1f else .45f), color = colors.onSurface, fontSize = 16.sp)
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
internal fun MapSummary(label: String, value: String, enabled: Boolean = true, open: (() -> Unit)? = null) {
    val action = if (open == null) Modifier else Modifier.clickable(enabled = enabled, onClick = open)
    Row(Modifier.fillMaxWidth().then(action).heightIn(min = 56.dp).alpha(if (enabled) 1f else .45f)
        .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, color = colors.onSurface, fontSize = 16.sp)
            Text(value, color = colors.onSurfaceVariant, fontSize = 14.sp)
        }
        if (open != null) Symbol(Glyph.Right, 16, colors.outline)
    }
}

/** Use a dialog so even a four-digit duration can be entered precisely on a narrow screen. */
@Composable
internal fun MapNumber(label: String, value: Int, range: IntRange, unit: String, enabled: Boolean = true,
                      decimals: Int = 0, change: (Int) -> Unit) {
    val scale = when (decimals) { 2 -> 100; 1 -> 10; else -> 1 }
    fun format(n: Int) = if (scale == 1) n.toString()
        else "${n / scale}.${(n % scale).toString().padStart(decimals, '0')}"
    var input by rememberSaveable { mutableStateOf<String?>(null) }
    MapSummary(label, format(value) + unit, enabled) { input = format(value) }
    if (input != null) {
        val text = input.orEmpty()
        val number = if (scale == 1) text.toIntOrNull() else {
            val decimal = text.replace(',', '.')
            if (decimal.matches(Regex("[0-9]+(\\.[0-9]{1,$decimals})?"))) {
                decimal.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { (it * scale).roundToInt() }
            } else null
        }
        val valid = number != null && number in range
        Dialog(onDismissRequest = { input = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.padding(16.dp).widthIn(max = 400.dp).fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(label, style = MaterialTheme.typography.titleLarge)
                    OutlinedTextField(text, { input = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("${format(range.first)}～${format(range.last)}$unit") },
                        trailingIcon = if (range.first < 0) ({
                            TextButton({ input = if (text.startsWith('-')) text.drop(1) else "-$text" }) { Text("±") }
                        }) else null,
                        keyboardOptions = KeyboardOptions(keyboardType = if (scale > 1) KeyboardType.Decimal else KeyboardType.Number),
                        isError = !valid && text.isNotEmpty())
                    if (!valid) Hint(when (decimals) {
                        2 -> "请输入范围内的数值，最多两位小数。"
                        1 -> "请输入范围内的数值，最多一位小数。"
                        else -> "请输入范围内的整数。"
                    })
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton({ input = null }) { Text("取消") }
                        TextButton(enabled = enabled && valid, onClick = {
                            if (number != null && number in range && number != value) change(number)
                            input = null
                        }) { Text("确定") }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MapDisplayPage(terminal: TerminalModel, back: () -> Unit, openSettings: () -> Unit) {
    val settings = terminal.settings
    val p = settings.value
    val display = p.display
    val map = terminal.mapRuntime
    val state by map.state.collectAsState()
    fun update(change: MapDisplay.() -> MapDisplay) = settings.change { it.copy(display = it.display.change()) }
    val linked = p.linkFollow.enabled
    val auto = !linked && !p.fixedCrop && !display.follow && display.autoZoom
    val original = !p.fullMap
    ScrollPage("地图显示", back) {
        SectionHeader("战局信息")
        Panel {
            MapSummary("战局地图", "${state.selectedTitle} · ${state.sourceLabel}", open = openSettings)
            MapSwitch("显示预计结束时间", display.showEta) { update { copy(showEta = it) } }
        }
        if (display.showEta && state.eta.isNotBlank()) Hint(state.eta)

        SectionHeader("视角")
        Panel {
            MapSwitch("数据链跟随本人", linked) { on ->
                terminal.changeCamera { it.copy(linkFollow = it.linkFollow.copy(enabled = on)) }
            }
            MapSwitch("固定裁切", !linked && p.fixedCrop) { on ->
                terminal.changeCamera { it.copy(fixedCrop = on, linkFollow = it.linkFollow.copy(enabled = false),
                    display = if (on) it.display.copy(follow = false, autoZoom = false) else it.display) }
            }
            MapSwitch("自动放大地图", auto) { on ->
                terminal.changeCamera { it.copy(fixedCrop = false, linkFollow = it.linkFollow.copy(enabled = false),
                    display = it.display.copy(autoZoom = on, follow = false)) }
            }
            MapNumber("自动放大比例", display.fill, 30..100, "%", auto) { update { copy(fill = it) } }
            MapSwitch("靠近边缘时平移", display.edgePan, auto) { update { copy(edgePan = it) } }
            MapSwitch("跟随本人", !linked && display.follow) { on ->
                terminal.changeCamera { it.copy(fixedCrop = false, linkFollow = it.linkFollow.copy(enabled = false),
                    display = it.display.copy(follow = on, autoZoom = false)) }
            }
            MapNumber("跟随倍率", (display.followZoom * 10).roundToInt(), 10..100, "×", !linked && display.follow,
                decimals = 1) { update { copy(followZoom = it / 10.0) } }
        }
        Hint(when {
            linked -> "数据链视角 · ${state.followMessage}。在「玩家信息与探测圈」调整暂停时间和倍率。关闭后恢复原视角。"
            state.manualCamera -> "已手动接管视角。恢复后将重新应用上方设置。"
            p.fixedCrop && !state.cropActive -> "等待目标地图的真实网格，暂时显示整图。"
            p.fixedCrop -> "按目标地图的真实网格裁切，保留边缘的不完整网格。"
            display.follow -> "取得本人位置后跟随，倍率以整图为基准。"
            auto -> "自动放大地面活动区域。飞行时或在空战图上暂停。"
            else -> "拖动或双指缩放地图可手动调整视角。"
        })
        if (state.manualCamera) PrimaryButton("恢复自动视角", map::resumeCamera, Modifier.fillMaxWidth())
        OutlinedButton(onClick = map::showWholeMap, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text("查看整图")
        }

        SectionHeader("8111 警戒圈")
        if (!original) Hint("完全数据链绘制时，8111 的警戒圈、轨迹和标记暂停显示，设置保留。")
        Panel {
            MapSwitch("显示警戒圈", display.warning, original) { update { copy(warning = it) } }
            MapNumber("警戒比例", display.warningPercent, 1..50, "%", original && display.warning) {
                update { copy(warningPercent = it) }
            }
        }
        SectionHeader("轨迹与地图标记")
        Panel {
            MapSwitch("本人轨迹", display.selfTrail, original) { update { copy(selfTrail = it) } }
            MapSwitch("队友轨迹", display.allyTrails, original) { update { copy(allyTrails = it) } }
            MapSwitch("队友死亡标记", display.allyDeaths, original) { update { copy(allyDeaths = it) } }
            MapSwitch("我被击落", display.shotDown, original) { update { copy(shotDown = it) } }
            MapSwitch("队友方向环", display.directions, original) { update { copy(directions = it) } }
        }
        Hint("清除只影响 8111 轨迹和历史标记，不影响玩家准星和组队名单。")
        OutlinedButton(onClick = map::clearTrails, enabled = original,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("清除轨迹与历史标记") }
    }
}

@Composable
internal fun MapEffectsSection(terminal: TerminalModel, state: MapRuntimeState) {
    val settings = terminal.settings
    val p = settings.value
    val effects = p.effects
    fun update(change: LinkEffects.() -> LinkEffects) = settings.change { it.copy(effects = it.effects.change()) }
    SectionHeader("数据链显示")
    Panel {
        MapSwitch("敌军超视野箭头", effects.edgeArrows) { update { copy(edgeArrows = it) } }
        MapSwitch("敌军阵亡标记", effects.enemyCross) { update { copy(enemyCross = it) } }
        MapNumber("敌军标记时长", effects.enemySeconds, 5..1800, " 秒", effects.enemyCross) {
            update { copy(enemySeconds = it) }
        }
        MapSwitch("友军阵亡标记", effects.allyCross, p.fullMap) { update { copy(allyCross = it) } }
        MapNumber("友军标记时长", effects.allySeconds, 5..1800, " 秒", p.fullMap && effects.allyCross) {
            update { copy(allySeconds = it) }
        }
        MapSwitch("敌军残影", effects.ghosts) { update { copy(ghosts = it) } }
        MapSwitch("持续保留残影", effects.persistentGhosts, effects.ghosts) { update { copy(persistentGhosts = it) } }
        MapNumber("残影时长", effects.ghostSeconds, 5..600, " 秒", effects.ghosts && !effects.persistentGhosts) {
            update { copy(ghostSeconds = it) }
        }
    }
    if (!p.fullMap) Hint("友军阵亡标记和公开任务布局仅在完全数据链绘制时可用。")
    SectionHeader("任务布局")
    var picking by rememberSaveable(state.viewKey) { mutableStateOf(false) }
    val canPick = p.fullMap && state.layouts.isNotEmpty()
    Panel {
        MapSummary("公开任务布局", when {
            !p.fullMap -> "使用 8111 静态点"
            state.layouts.isEmpty() -> "当前地图没有可用布局"
            else -> state.layout?.caption() ?: "未选择"
        }, canPick) { picking = true }
    }
    if (canPick) Hint("只替换布局中同类的静态点，不改变裁切或缩放。切图、换局、切换绘制或进入后台后恢复。")
    if (canPick && picking) {
        AlertDialog(onDismissRequest = { picking = false }, title = { Text("选择任务布局") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                for (layout in listOf(null) + state.layouts) {
                    val selected = layout == state.layout
                    Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton) {
                        terminal.mapRuntime.selectLayout(layout)
                        picking = false
                    }.heightIn(min = 48.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(layout?.caption() ?: "恢复 8111 静态点", Modifier.weight(1f))
                        RadioButton(selected, onClick = null)
                    }
                }
            }
        }, confirmButton = { TextButton({ picking = false }) { Text("取消") } })
    }
    SectionHeader("数据链载具图标")
    Panel {
        MapNumber("空战载具尺寸", effects.airSize, VEHICLE_SIZE_RANGE, " dp") { update { copy(airSize = it) } }
        MapNumber("地面载具尺寸", effects.groundSize, VEHICLE_SIZE_RANGE, " dp") { update { copy(groundSize = it) } }
    }
    SectionHeader("出生点不透明度")
    Panel {
        MapNumber("空战图出生点", effects.airOpacity, 0..100, "%") { update { copy(airOpacity = it) } }
        MapNumber("地面图出生点", effects.groundOpacity, 0..100, "%") { update { copy(groundOpacity = it) } }
    }
}

private fun PublicLayout.caption() = if (bounds == null) "$title · 仅点位" else title
