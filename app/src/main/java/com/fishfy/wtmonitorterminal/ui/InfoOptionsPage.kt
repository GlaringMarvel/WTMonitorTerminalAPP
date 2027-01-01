package com.fishfy.wtmonitorterminal.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fishfy.wtmonitorterminal.TerminalModel
import com.fishfy.wtmonitorterminal.settings.*
import kotlin.math.roundToInt

private val defaults = InfoOptions()
private val distanceTenths = with(AmmoOptions.DISTANCE_KM_RANGE) {
    (start * 10).roundToInt()..(endInclusive * 10).roundToInt()
}
private enum class AmmoType(val caption: String) { ROCKET("火箭弹"), BOMB("炸弹") }
private enum class Group(val caption: String) { NORMAL("默认"), QUICK("快捷"), CIRCLE("圈内") }

internal fun LocalSettings.updateInfo(transform: InfoOptions.() -> InfoOptions) =
    change { it.copy(info = it.info.transform()) }

@Composable
internal fun PlayerInfoPage(terminal: TerminalModel, back: () -> Unit) {
    val settings = terminal.settings
    val info = settings.value.info
    ScrollPage("玩家信息与探测圈", back) {
        LinkFollowSection(terminal)
        SectionHeader("玩家与弹药共用")
        Panel {
            MapSwitch("开启探测圈", info.circleEnabled) { settings.updateInfo { copy(circleEnabled = it) } }
            MapNumber("探测圈半径", info.radiusPercent, InfoOptions.RADIUS_RANGE, "%", info.circleEnabled) {
                settings.updateInfo { copy(radiusPercent = it) }
            }
            MapSwitch("按住显示快捷信息", info.hold) { settings.updateInfo { copy(hold = it) } }
        }
        Hint("半径按地图显示区域的短边计算。关闭按住显示后，点按快捷信息即可切换。")
        SectionHeader("敌方玩家信息")
        FieldEditor(info.players, defaults.players, PlayerField.entries, PlayerField::caption, info.circleEnabled) { edit ->
            settings.updateInfo { copy(players = players.edit()) }
        }
        AimWarningSection(settings)
    }
}

@Composable
private fun LinkFollowSection(terminal: TerminalModel) {
    val settings = terminal.settings
    val options = settings.value.linkFollow
    val runtime = terminal.mapRuntime.state.collectAsState()
    fun update(change: LinkFollowOptions.() -> LinkFollowOptions) =
        terminal.changeCamera { it.copy(linkFollow = it.linkFollow.change()) }
    SectionHeader("数据链本人跟随")
    Panel {
        MapSwitch("数据链跟随本人", options.enabled) { update { copy(enabled = it) } }
        MapNumber("手动查看后暂停", options.pauseSeconds, LinkFollowOptions.PAUSE, " 秒") {
            update { copy(pauseSeconds = it) }
        }
        MapNumber("跟随倍率", (options.zoom * 100).roundToInt(), 25..5000, "×", decimals = 2) {
            update { copy(zoom = it / 100.0) }
        }
    }
    Hint(if (options.enabled) runtime.value.followMessage.ifEmpty { "等待数据链" }
        else "两种绘制方式均可跟随数据链本人。请先在「玩家 → 本机身份」填写本人昵称。")
}

@Composable
internal fun AmmoInfoPage(terminal: TerminalModel, back: () -> Unit) {
    val settings = terminal.settings
    val info = settings.value.info
    var type by rememberSaveable { mutableStateOf(AmmoType.ROCKET) }
    val rocket = type == AmmoType.ROCKET
    val ammo = if (rocket) info.rockets else info.bombs
    val showIcon = ammo.draw || rocket && info.missileWarning.enabled
    fun update(edit: AmmoOptions.() -> AmmoOptions) = settings.updateInfo {
        if (rocket) copy(rockets = rockets.edit()) else copy(bombs = bombs.edit())
    }
    ScrollPage("弹药显示与筛选", back) {
        MissileWarningSection(settings)
        SectionHeader("普通弹药")
        OptionTabs(AmmoType.entries, type, AmmoType::caption) { type = it }
        Panel {
            MapSwitch("绘制${type.caption}", ammo.draw) { update { copy(draw = it) } }
            MapNumber("${type.caption}图标尺寸", ammo.iconSize, AmmoOptions.ICON_SIZE_RANGE, " dp", showIcon) {
                update { copy(iconSize = it) }
            }
        }
        OutlinedButton(onClick = { update { copy(iconSize = AmmoOptions.DEFAULT_ICON_SIZE) } },
            enabled = showIcon && ammo.iconSize != AmmoOptions.DEFAULT_ICON_SIZE,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp)) {
            Text("恢复图标尺寸为 ${AmmoOptions.DEFAULT_ICON_SIZE} dp")
        }
        SectionHeader("隐藏条件")
        Panel {
            MapSwitch("按速度筛选", ammo.speedOn, ammo.draw) { update { copy(speedOn = it) } }
            MapNumber("速度低于", ammo.minSpeed, AmmoOptions.SPEED_RANGE, " m/s", ammo.draw && ammo.speedOn) {
                update { copy(minSpeed = it) }
            }
            DividerLine()
            MapSwitch("按接近率筛选", ammo.closureOn, ammo.draw) { update { copy(closureOn = it) } }
            MapNumber("接近率低于", ammo.minClosure, AmmoOptions.CLOSURE_RANGE, " m/s", ammo.draw && ammo.closureOn) {
                update { copy(minClosure = it) }
            }
            DividerLine()
            MapSwitch("按距离筛选", ammo.distanceOn, ammo.draw) { update { copy(distanceOn = it) } }
            MapNumber("距离大于", (ammo.maxDistanceKm * 10).roundToInt(), distanceTenths, " km",
                ammo.draw && ammo.distanceOn, decimals = 1) { update { copy(maxDistanceKm = it / 10.0) } }
        }
        Hint("满足任一已开启的条件就隐藏。等于阈值或缺少数据时，该条件不生效。")
        SectionHeader("${type.caption}信息")
        val original = if (rocket) defaults.rockets.fields else defaults.bombs.fields
        FieldEditor(ammo.fields, original, AmmoField.entries, AmmoField::caption, info.circleEnabled, showIcon) { edit ->
            update { copy(fields = fields.edit()) }
        }
    }
}

@Composable
internal fun <T> OptionTabs(options: List<T>, selected: T, caption: (T) -> String, select: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().selectableGroup().padding(bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (option in options) {
            val active = selected == option
            Box(Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                .background(if (active) colors.primaryContainer else colors.surface)
                .selectable(active, role = Role.Tab) { select(option) }
                .heightIn(min = 48.dp).padding(6.dp), contentAlignment = Alignment.Center) {
                Text(caption(option), color = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant,
                    fontSize = 15.sp)
            }
        }
    }
}

private fun <T> FieldGroups<T>.selection(group: Group) = when (group) {
    Group.NORMAL -> normal
    Group.QUICK -> quick
    Group.CIRCLE -> circle
}

private fun <T> FieldGroups<T>.replace(group: Group, fields: Set<T>) = when (group) {
    Group.NORMAL -> copy(normal = fields)
    Group.QUICK -> copy(quick = fields)
    Group.CIRCLE -> copy(circle = fields)
}

@Composable
private fun <T> FieldEditor(
    groups: FieldGroups<T>, original: FieldGroups<T>, entries: List<T>, caption: (T) -> String,
    circleEnabled: Boolean, enabled: Boolean = true, update: (FieldGroups<T>.() -> FieldGroups<T>) -> Unit
) {
    var group by rememberSaveable { mutableStateOf(Group.NORMAL) }
    val selected = groups.selection(group)
    val circleOff = group == Group.CIRCLE && !circleEnabled
    val editable = enabled && !circleOff
    OptionTabs(Group.entries, group, Group::caption) { group = it }
    Panel {
        for (field in entries) {
            MapSwitch(caption(field), field in selected, editable) { checked ->
                update {
                    val current = selection(group)
                    replace(group, if (checked) current + field else current - field)
                }
            }
        }
    }
    Hint(when {
        !enabled -> "绘制已关闭，保留当前选择。"
        circleOff -> "请先在“玩家信息与探测圈”中开启探测圈。"
        selected.isEmpty() -> "本组未选任何信息，只显示图标。"
        else -> "优先显示圈内组，其次是快捷组，其余使用默认组。各组不叠加。"
    })
    OutlinedButton(onClick = { update { replace(group, original.selection(group)) } },
        enabled = editable && selected != original.selection(group),
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("恢复显示默认") }
    Hint("只恢复当前${group.caption}组的显示项。")
}
