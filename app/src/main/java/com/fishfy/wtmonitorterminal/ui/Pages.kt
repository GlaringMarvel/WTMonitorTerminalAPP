package com.fishfy.wtmonitorterminal.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fishfy.wtmonitorterminal.BuildConfig
import com.fishfy.wtmonitorterminal.Detail
import com.fishfy.wtmonitorterminal.data.maps.MapKind
import com.fishfy.wtmonitorterminal.data.maps.MapImportPhase
import com.fishfy.wtmonitorterminal.data.maps.MapIndexSource
import com.fishfy.wtmonitorterminal.TerminalModel
import com.fishfy.wtmonitorterminal.settings.Orientation
import com.fishfy.wtmonitorterminal.settings.MapSource
import com.fishfy.wtmonitorterminal.settings.QuickPriority

@Composable
fun ScrollPage(title: String, back: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize()) {
        PageHeader(title, back)
        Column(Modifier.weight(1f).widthIn(max = 680.dp).fillMaxWidth().align(Alignment.CenterHorizontally)
            .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 28.dp),
            content = content)
    }
}

@Composable
fun SettingsPage(terminal: TerminalModel, open: (Detail) -> Unit) {
    val settings = terminal.settings
    val game by terminal.game.collectAsState()
    val link by terminal.link.collectAsState()
    val library by terminal.library.state.collectAsState()
    val p = settings.value
    var picker by rememberSaveable { mutableStateOf<String?>(null) }
    val theme = when {
        p.followSystemTheme -> "跟随系统"
        p.light -> "浅色"
        else -> "深色"
    }
    ScrollPage("设置") {
        SectionHeader("8111")
        Panel {
            Entry(Glyph.Desktop, "游戏电脑 · 8111", if (p.gameHost.isBlank()) "未配置" else game.short,
                { open(Detail.Game) })
            DividerLine()
            Entry(Glyph.Eye, "地图显示", "视角与轨迹", { open(Detail.MapDisplay) })
        }
        SectionHeader("数据链")
        Panel {
            Entry(Glyph.Radio, "连接与网络状态", if (!p.hasLink) "未配置" else "${link.source.caption} · ${link.short}", { open(Detail.Link) })
            DividerLine()
            Entry(Glyph.Map, "地图设置", if (p.fullMap) "完全数据链" else "8111 绘制", { open(Detail.MapSettings) })
            DividerLine()
            Entry(Glyph.People, "玩家信息与探测圈", if (p.info.circleEnabled) "探测圈已开" else "探测圈已关",
                { open(Detail.PlayerInfo) })
            DividerLine()
            Entry(Glyph.Eye, "弹药显示与筛选", "火箭弹与炸弹", { open(Detail.AmmoInfo) })
        }
        SectionHeader("资源")
        Panel {
            Entry(Glyph.Layers, "地图库", when {
                library.loading -> "正在读取地图库"
                library.error != null -> "请查看错误提示"
                library.mapCount > 0 -> "${library.mapCount} 张底图"
                else -> "尚未导入"
            }, { open(Detail.Library) })
        }
        SectionHeader("应用")
        Panel {
            Entry(if (p.light) Glyph.Sun else Glyph.Moon, "主题", theme, { picker = "主题" })
            DividerLine()
            Entry(Glyph.Phone, "屏幕方向", p.orientation.caption, { picker = "屏幕方向" })
            DividerLine()
            Entry(Glyph.Map, "快捷区优先级", p.info.priority.caption, { picker = "快捷区优先级" })
            DividerLine()
            Entry(Glyph.Sun, "地图页保持常亮") {
                Switch(p.keepAwake, { on -> settings.change { it.copy(keepAwake = on) } })
            }
            DividerLine()
            Entry(Glyph.Settings, "配置管理", "编辑、导入导出与恢复默认", { open(Detail.Config) })
            DividerLine()
            Entry(Glyph.Phone, "关于", "战雷战术终端  ·  ${BuildConfig.VERSION_NAME}", { picker = "关于" })
        }
    }
    val close = { picker = null }
    when (val title = picker) {
        "主题" -> SettingChoices(title, listOf("深色", "浅色", "跟随系统"), theme, close) { selected ->
            settings.change { it.copy(light = selected == "浅色", followSystemTheme = selected == "跟随系统") }
        }
        "屏幕方向" -> SettingChoices(title, Orientation.entries.map { it.caption }, p.orientation.caption, close) { selected ->
            settings.change { it.copy(orientation = Orientation.entries.first { item -> item.caption == selected }) }
        }
        "快捷区优先级" -> SettingChoices(title, QuickPriority.entries.map { it.caption }, p.info.priority.caption, close) { selected ->
            val priority = QuickPriority.entries.first { it.caption == selected }
            settings.change { it.copy(info = it.info.copy(priority = priority)) }
        }
        "关于" -> AlertDialog(onDismissRequest = close, title = { Text("战雷战术终端") },
            text = { Text("版本 ${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）\n\n" +
                "8111 与数据链独立连接。两路都使用明文传输，请只在可信网络中使用，不要把 8111 开放到公网。\n\n" +
                "地图可离线导入或手动检查更新。配置备份不包含地图库或本机设备标识。",
                Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(close) { Text("关闭") } })
    }
}

@Composable
private fun SettingChoices(title: String, choices: List<String>, selected: String, close: () -> Unit, onSelect: (String) -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                choices.forEach { item ->
                    Row(Modifier.fillMaxWidth().clickable { close(); onSelect(item) }
                        .padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(item, Modifier.weight(1f), fontSize = 16.sp)
                        if (selected == item) Symbol(Glyph.Check, color = colors.primary, description = "已选择")
                    }
                }
            }
        }, confirmButton = { TextButton(close) { Text("取消") } })
}

@Composable
fun LibraryPage(terminal: TerminalModel, back: () -> Unit, openUpdate: () -> Unit, onManualSelect: (String) -> Unit) {
    val library = terminal.library
    val state by library.state.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        library.select(uri)
    }
    var filter by rememberSaveable { mutableStateOf("全部") }
    var previewScene by rememberSaveable { mutableStateOf<String?>(null) }
    val filters = remember(state.catalog) {
        listOf("全部") + MapKind.entries.filter { kind -> state.catalog.any { it.kind == kind } }
            .map { it.title } + listOfNotNull("无坐标".takeIf { state.catalog.any { it.area == null } })
    }
    val selected = filter.takeIf { it in filters } ?: "全部"
    val matches = remember(query, state.catalog, selected) {
        val term = query.trim()
        state.catalog.filter { map ->
            map.matches(term) && when (selected) {
                "全部" -> true
                "无坐标" -> map.area == null
                else -> map.kind.title == selected
            }
        }
    }
    val phaseText = when (state.phase) {
        MapImportPhase.IDLE -> null
        MapImportPhase.PICKING -> "等待选择地图包"
        MapImportPhase.READING -> "正在读取地图包"
        MapImportPhase.PREPARING -> "正在校验和准备地图"
        MapImportPhase.CONFIRMING -> "等待用户确认"
        MapImportPhase.CHECKING -> "正在检查更新"
        MapImportPhase.UPDATE_READY -> "等待确认更新"
        MapImportPhase.DOWNLOADING -> "正在下载并校验地图"
        MapImportPhase.COMMITTING -> "正在启用地图"
        MapImportPhase.CANCELLING -> "正在取消"
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader("地图库", back) {
            TextButton(onClick = openUpdate, enabled = !state.busy) { Text("在线更新") }
        }
        LazyColumn(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 680.dp).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 18.dp)) {
            item {
                Panel {
                    Entry(Glyph.Layers, when {
                        state.loading -> "正在读取地图库"
                        state.mapCount > 0 -> "地图包已导入"
                        state.error != null -> "地图库状态异常"
                        else -> "尚未导入地图包"
                    }, if (!state.loading && (state.mapCount > 0 || state.error == null))
                        "${state.mapCount} 张底图" else "")
                    Text("${state.versionLabel}。同名场景更新，其他地图保留。无坐标的地图不叠加单位。",
                        Modifier.padding(start = 17.dp, end = 17.dp, bottom = 18.dp),
                        fontSize = 14.sp, lineHeight = 21.sp, color = colors.onSurfaceVariant)
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (phaseText != null) Text(phaseText, color = colors.primary, fontSize = 14.sp)
                        state.error?.let { Text(it, color = colors.error, fontSize = 14.sp) }
                        state.message?.let { Text(it, color = colors.primary, fontSize = 14.sp) }
                        Button(onClick = {
                            if (library.beginSelection()) {
                                try {
                                    picker.launch(arrayOf("*/*"))
                                } catch (_: Exception) {
                                    library.selectionFailed()
                                }
                            }
                        }, enabled = !state.loading && !state.busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            shape = RoundedCornerShape(16.dp),
                            contentPadding = PaddingValues(horizontal = 23.dp, vertical = 12.dp)) {
                            Symbol(Glyph.Import, 19, LocalContentColor.current)
                            Spacer(Modifier.width(9.dp))
                            Text(if (state.mapCount > 0) "重新导入地图 ZIP" else "导入地图 ZIP",
                                fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        }
                        if (state.phase == MapImportPhase.READING || state.phase == MapImportPhase.PREPARING) {
                            TextButton(onClick = { library.cancelImport() }, modifier = Modifier.align(Alignment.End)) {
                                Text("取消导入")
                            }
                        }
                    }
                }
                SectionHeader("当前有效坐标索引" + if (state.loading || (state.error != null && state.areas.isEmpty()))
                    "" else "  ·  ${state.areas.size} 条")
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                    shape = RoundedCornerShape(18.dp), leadingIcon = { Symbol(Glyph.Search, 20, colors.outline) },
                    placeholder = { Text("搜索地图名称") },
                    trailingIcon = {
                        if (query.isNotEmpty()) IconButton({ query = "" }) { Symbol(Glyph.Close, description = "清除搜索") }
                    })
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    filters.forEach { title ->
                        FilterChip(selected == title, { filter = title }, label = { Text(title) })
                    }
                }
                if (matches.isEmpty()) Hint(when {
                    state.loading -> "正在读取坐标索引"
                    state.error != null && state.areas.isEmpty() -> "有效坐标索引暂不可用"
                    else -> "没有匹配的地图"
                })
            }
            items(matches, key = { it.scene }) { map ->
                LibraryRow(map) { previewScene = map.scene }
            }
        }
    }
    if (previewScene != null) {
        state.catalog.firstOrNull { it.scene == previewScene && it.directory != null }?.let { map ->
                LibraryPreview(map, use = {
                    previewScene = null
                    onManualSelect(map.scene)
                }, dismiss = { previewScene = null })
        }
    }
    val preview = state.preview
    if (state.phase == MapImportPhase.CONFIRMING && preview != null) {
        AlertDialog(onDismissRequest = { library.cancelImport() },
            title = { Text("地图包导入确认") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text("地图数量  ${preview.mapCount}")
                    Text("新增地图  ${preview.added}")
                    Text("覆盖地图  ${preview.replaced}")
                    if (preview.resourceVersion != null) Text("资源版本  ${preview.resourceVersion}")
                    else Text(if (state.mapCount > 0) "此 ZIP 没有发布版本，可能覆盖较新的资源。请确认来源。"
                        else "此 ZIP 没有发布版本。请确认来源。", color = colors.error)
                    Text("坐标索引  ${preview.indexCount} 条")
                    Text("索引来源  " + when (preview.indexSource) {
                        MapIndexSource.ZIP -> "地图包"
                        MapIndexSource.ACTIVE -> "当前已启用索引"
                        MapIndexSource.BUNDLED -> "APK 内置索引"
                    })
                    if (preview.missingCoordinates > 0) Text("无坐标地图  ${preview.missingCoordinates}")
                    if (preview.generatedThumbnails > 0) Text("生成缩略图  ${preview.generatedThumbnails}")
                }
            },
            confirmButton = { TextButton(onClick = { library.confirmImport() }) { Text("确认导入") } },
            dismissButton = { TextButton(onClick = { library.cancelImport() }) { Text("取消") } })
    }
}

@Composable
fun MapSettingsPage(terminal: TerminalModel, back: () -> Unit, openLibrary: () -> Unit) {
    val preferences = terminal.settings
    val p = preferences.value
    val runtime by terminal.mapRuntime.state.collectAsState()
    val library by terminal.library.state.collectAsState()
    ScrollPage("地图设置", back) {
        SectionHeader("地图来源")
        Panel {
            MapSource.entries.forEachIndexed { index, source ->
                if (index > 0) DividerLine()
                Row(Modifier.fillMaxWidth().clickable {
                    terminal.mapRuntime.clearManual()
                    preferences.change { it.copy(mapSource = source) }
                }
                    .padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(source.caption, color = colors.onSurface, fontSize = 16.sp)
                        Text(when (source) {
                            MapSource.AUTO -> "优先使用 8111 原图识别结果"
                            MapSource.GROUND -> "使用已匹配地图的陆战场景或回退到原图"
                            MapSource.AIR -> "使用已匹配地图的空战场景或回退到原图"
                        }, color = colors.onSurfaceVariant, fontSize = 13.sp)
                    }
                    if (p.mapSource == source) Symbol(Glyph.Check, color = colors.primary, description = "已选择")
                }
            }
        }
        SectionHeader("绘制方式")
        Panel {
            MapSwitch("完全数据链绘制", p.fullMap) { value -> preferences.change { it.copy(fullMap = value) } }
            MapSummary("当前目标地图", "${runtime.selectedTitle} · ${runtime.sourceLabel}")
        }
        Hint(if (p.fullMap) "数据链绘制敌我单位，保留 8111 底图和适用的静态点。"
            else "8111 绘制原图单位，数据链补充敌方信息。切换绘制方式不影响连接和玩家列表。")
        Hint("固定陆战或空战缺少有效配对时使用游戏原图。手动指定只在本次运行有效，使用该图自己的坐标，不叠加无关战场的 8111 对象。")
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (runtime.manualSelection) PrimaryButton("恢复保存的地图来源", {
                terminal.mapRuntime.clearManual()
            }, Modifier.fillMaxWidth())
            PrimaryButton("浏览地图并手动指定", openLibrary, Modifier.fillMaxWidth(), Glyph.Search)
        }
        SectionHeader("地图状态")
        Hint(runtime.message)
        Hint("已安装 ${library.mapCount} 张地图 · 当前索引 ${library.areas.size} 条 · 配对图${if (runtime.pairedMapAvailable) "可用" else "不可用"}")
        if (runtime.identity == com.fishfy.wtmonitorterminal.data.maps.MapIdentityStatus.UNMATCHED) {
            Hint("身份识别不确定时保留 8111 原图，不会套用相似地图的坐标。")
        }
        MapEffectsSection(terminal, runtime)
    }
}
