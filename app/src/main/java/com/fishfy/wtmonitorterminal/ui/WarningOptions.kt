package com.fishfy.wtmonitorterminal.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.fishfy.wtmonitorterminal.settings.*

private enum class RangeTab(val caption: String) { GROUND("陆战"), AIR("空战") }

@Composable
private fun Action(label: String, click: () -> Unit) {
    OutlinedButton(click, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(label) }
}

@Composable
private fun DecimalField(label: String, unit: String, value: String, edit: (String) -> Unit) {
    OutlinedTextField(value, edit, Modifier.fillMaxWidth().padding(vertical = 4.dp),
        label = { Text(label) }, suffix = { Text(unit) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
}

private fun String.number(label: String) = replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
    ?: throw IllegalArgumentException("请检查$label，应填写有效数字")

private fun String.percent(label: String) = toIntOrNull()
    ?: throw IllegalArgumentException("请检查$label，应填写整数百分比")

private fun List<String>.edited(index: Int, text: String) = ArrayList(this).apply { set(index, text) }

@Composable
internal fun AimWarningSection(settings: LocalSettings) {
    val aim = settings.value.info.aimWarning
    var expand by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    fun save(value: AimWarning) {
        error = if (settings.updateInfo { copy(aimWarning = value) }) null else CONFIG_SAVE_ERROR
    }
    SectionHeader("瞄准告警")
    Panel {
        MapSwitch("启用瞄准告警", aim.enabled) { save(aim.copy(enabled = it)) }
        MapSwitch("闪烁红圈", aim.ring, aim.enabled) { save(aim.copy(ring = it)) }
    }
    Hint("红线表示敌方炮口方向接近本人。用载具位置近似炮口起点，不判断遮挡或命中。")
    Action(if (expand) "收起瞄准参数" else "展开瞄准高级参数") { expand = !expand; error = null }
    if (expand) {
        fun draft(a: AimWarning) = arrayListOf(a.radius.toString(), a.full.toString(), a.vertical.toString(),
            a.minAlpha.toString(), a.maxAlpha.toString(), a.width.toString(), a.frequency.toString())
        var fields by rememberSaveable { mutableStateOf<List<String>>(draft(aim)) }
        val labels = listOf("起始偏离", "满强度偏离", "竖直容差倍率", "最低不透明度", "最高不透明度", "瞄准线宽", "闪烁频率")
        val units = listOf("m", "m", "×", "%", "%", "dp", "Hz")
        for (i in labels.indices) DecimalField(labels[i], units[i], fields[i]) {
            fields = fields.edited(i, it)
            error = null
        }
        PrimaryButton("保存瞄准参数", {
            try {
                save(aim.copy(radius = fields[0].number(labels[0]), full = fields[1].number(labels[1]),
                    vertical = fields[2].number(labels[2]), minAlpha = fields[3].percent(labels[3]),
                    maxAlpha = fields[4].percent(labels[4]), width = fields[5].number(labels[5]),
                    frequency = fields[6].number(labels[6])))
                if (error == null) expand = false
            } catch (e: IllegalArgumentException) { error = e.message }
        }, Modifier.fillMaxWidth())
        Action("恢复瞄准告警默认值") {
            save(AimWarning())
            if (error == null) fields = draft(AimWarning())
        }
    }
    error?.let { Text(it, color = colors.error) }
}

@Composable
internal fun MissileWarningSection(settings: LocalSettings) {
    val m = settings.value.info.missileWarning
    var expand by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    fun save(value: MissileWarning) {
        error = if (settings.updateInfo { copy(missileWarning = value) }) null else CONFIG_SAVE_ERROR
    }
    SectionHeader("导弹告警")
    Panel {
        MapSwitch("启用导弹告警", m.enabled) { save(m.copy(enabled = it)) }
        MapSwitch("威胁连线", m.lines, m.enabled) { save(m.copy(lines = it)) }
        MapSwitch("十字准星", m.reticle, m.enabled) { save(m.copy(reticle = it)) }
        MapSwitch("屏外方向", m.edge, m.enabled) { save(m.copy(edge = it)) }
        MapSwitch("外圈提示", m.outer, m.enabled && m.lines) { save(m.copy(outer = it)) }
    }
    Hint("确认锁定、脱锁和近区提示会显示来弹及已勾选的上标。外圈点线还需通过普通筛选。参考点 Q 只用于距离判断。")
    Action(if (expand) "收起导弹参数" else "展开导弹高级参数") { expand = !expand; error = null }
    if (expand) {
        var tab by rememberSaveable { mutableStateOf(RangeTab.GROUND) }
        var width by rememberSaveable { mutableStateOf(m.width.toString()) }
        fun draft(r: ThreatRanges) = arrayListOf(r.near.toString(), r.cyan.toString(), r.outer.toString(),
            r.redKm.toString(), r.orangeKm.toString(), r.yellowKm.toString())
        var ground by rememberSaveable { mutableStateOf<List<String>>(draft(m.ground)) }
        var air by rememberSaveable { mutableStateOf<List<String>>(draft(m.air)) }
        val land = tab == RangeTab.GROUND
        val fields = if (land) ground else air
        fun change(ranges: ThreatRanges) = if (land) m.copy(ground = ranges) else m.copy(air = ranges)
        DecimalField("导弹线宽（陆空共用）", "dp", width) { width = it; error = null }
        OptionTabs(RangeTab.entries, tab, RangeTab::caption) { tab = it; error = null }
        Hint("战斗时按本人载具自动选择参数。每次保存只应用线宽和当前标签的距离。收起时放弃未保存的输入。")
        val labels = listOf("近区", "青色节点", "外圈", "红距", "橙距", "黄距")
        for (i in labels.indices) {
            if (i == 0) SectionHeader("Q 与本人距离")
            if (i == 3) SectionHeader("弹体与本人距离")
            DecimalField(labels[i], if (i < 3) "m" else "km", fields[i]) {
                if (land) ground = fields.edited(i, it) else air = fields.edited(i, it)
                error = null
            }
        }
        PrimaryButton("保存${tab.caption}参数", {
            try {
                val values = fields.mapIndexed { i, text -> text.number(labels[i]) }
                val ranges = ThreatRanges(values[0], values[1], values[2], values[3], values[4], values[5])
                save(change(ranges).copy(width = width.number("导弹线宽")))
            } catch (e: IllegalArgumentException) { error = e.message }
        }, Modifier.fillMaxWidth())
        Action("恢复${tab.caption}距离默认值") {
            val ranges = if (land) ThreatRanges.GROUND else ThreatRanges.AIR
            save(change(ranges))
            if (error == null) {
                if (land) ground = draft(ranges) else air = draft(ranges)
            }
        }
        Action("恢复导弹告警开关和线宽") {
            val defaults = MissileWarning(ground = m.ground, air = m.air)
            save(defaults)
            if (error == null) width = defaults.width.toString()
        }
    }
    error?.let { Text(it, color = colors.error) }
}
