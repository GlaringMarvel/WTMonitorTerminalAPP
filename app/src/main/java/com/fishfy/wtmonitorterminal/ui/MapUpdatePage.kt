package com.fishfy.wtmonitorterminal.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.fishfy.wtmonitorterminal.TerminalModel
import com.fishfy.wtmonitorterminal.data.maps.MapImportPhase
import com.fishfy.wtmonitorterminal.settings.isMapUpdateUrl

@Composable
internal fun MapUpdatePage(terminal: TerminalModel, back: () -> Unit, requestLan: () -> Unit) {
    val library = terminal.library
    val state by library.state.collectAsState()
    val allowed by terminal.allowed.collectAsState()
    val saved = terminal.settings.value.mapUpdateUrl
    var draft by remember(saved) { mutableStateOf(saved) }
    var showResult by rememberSaveable { mutableStateOf(false) }
    var saveFailed by remember(saved, draft) { mutableStateOf(false) }
    val url = draft.trim()
    val valid = url.isEmpty() || isMapUpdateUrl(url)
    val editable = !state.busy && !state.loading
    val status = when (state.phase) {
        MapImportPhase.CHECKING -> "正在取得清单并比对本地文件"
        MapImportPhase.DOWNLOADING -> "正在下载并校验地图文件"
        MapImportPhase.COMMITTING -> "正在启用已校验的资源"
        MapImportPhase.CANCELLING -> "正在取消更新"
        else -> null
    }
    ScrollPage("在线更新", back) {
        Panel { Entry(Glyph.Layers, state.versionLabel, "${state.mapCount} 张底图 · ${state.areas.size} 条坐标") }
        SectionHeader("地图资源清单")
        OutlinedTextField(draft, { draft = it }, Modifier.fillMaxWidth(), enabled = editable,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
            singleLine = true, isError = !valid, label = { Text("清单地址") },
            trailingIcon = {
                if (draft.isNotEmpty()) IconButton({ draft = "" }, enabled = editable) {
                    Symbol(Glyph.Close, description = "清空地址")
                }
            })
        if (!valid) Text("请输入完整的 HTTP 或 HTTPS 地址，不含用户名、密码或片段。", color = colors.error)
        if (saveFailed) Text(CONFIG_SAVE_ERROR, color = colors.error)
        if (url.startsWith("http://", ignoreCase = true)) {
            Text("HTTP 无法验证发布方身份，清单与文件均可能被替换。仅限可信网络，建议使用 HTTPS。",
                Modifier.padding(vertical = 8.dp), color = colors.error)
        }
        Hint("由地图发布方提供地址。留空保存可停用。只在手动检查时访问清单，确认前不下载地图。")
        if (!allowed) TextButton(requestLan) { Text("使用局域网地址？申请局域网权限") }
        if (url != saved) {
            Button({
                showResult = false
                saveFailed = !terminal.settings.change { it.copy(mapUpdateUrl = url) }
            },
                Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = editable && valid) {
                Text(if (url.isEmpty()) "清除已保存的地址" else "保存地址")
            }
        } else {
            Button({ showResult = true; library.checkUpdate(saved) }, Modifier.fillMaxWidth().heightIn(min = 48.dp),
                enabled = editable && url.isNotEmpty() && valid) { Text("检查更新") }
        }
        if (status != null) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 16.dp))
            Hint(status)
        }
        if (state.phase == MapImportPhase.CHECKING || state.phase == MapImportPhase.DOWNLOADING) {
            TextButton(library::cancelUpdate) { Text("取消更新") }
        }
        if (showResult && url == saved) {
            state.error?.let { Text(it, Modifier.padding(vertical = 8.dp), color = colors.error) }
            state.message?.let { Text(it, Modifier.padding(vertical = 8.dp), color = colors.primary) }
        }
    }
    state.update?.let { update ->
        AlertDialog(onDismissRequest = library::cancelUpdate, title = { Text("确认地图更新") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(state.versionLabel)
                    Text("发布版本  ${update.resourceVersion}")
                    Text("变化文件  ${update.changedCount} 个")
                    Text("预计下载  ${update.downloadBytes} 字节")
                    Text(if (update.changedCount == 0) "本地文件已一致，仅校验并启用此版本。"
                        else "复用本地相同文件，全部校验通过后一起生效。下载期间离开此页或进入后台将取消更新。")
                }
            }, confirmButton = { TextButton(library::confirmUpdate) { Text("确认更新") } },
            dismissButton = { TextButton(library::cancelUpdate) { Text("取消") } })
    }
}
