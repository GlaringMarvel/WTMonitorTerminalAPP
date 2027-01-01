package com.fishfy.wtmonitorterminal.ui

import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.fishfy.wtmonitorterminal.TerminalModel
import com.fishfy.wtmonitorterminal.settings.*
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val CONFIG_SAVE_ERROR = "配置过大或校验失败，未保存。请检查输入并减少配置内容后重试。"

/** Sensitive text stays in the Activity's retained memory, never SavedStateHandle or a Bundle. */
internal class ConfigurationMemory : ViewModel() {
    val config = ConfigurationDraft()
    val connectionImport = ConfigurationDraft()
    val connection = ConnectionDraft()
    val frp = ConnectionDraft()

    override fun onCleared() {
        config.clear()
        connectionImport.clear()
        connection.clear()
        frp.clear()
    }
}

internal class ConfigurationDraft {
    var editing by mutableStateOf(false)
    var text by mutableStateOf("")
    var oversized by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var message by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
    var preview by mutableStateOf<ConfigPreview?>(null)
    var pendingText: String? = null
    var base: Preferences? = null
    var requiredKind: ConfigKind? = null
    var useGameHost by mutableStateOf(false)
    var exportKind by mutableStateOf<ConfigKind?>(null)
    var includeGameHost by mutableStateOf(false)
    var confirmEdit by mutableStateOf(false)
    var exportSource by mutableStateOf<LinkSource?>(null)
    var pendingExport: String? = null
    var resetSection by mutableStateOf<SettingsSection?>(null)

    fun stage(source: String, current: Preferences, kind: ConfigKind? = null, keepChoice: Boolean = false) {
        cancelPreview()
        error = null
        message = null
        if (!keepChoice) useGameHost = false
        try {
            val prepared = prepareConfig(source, current, useGameHost)
            require(kind == null || prepared.kind == kind) { "这里仅接受连接资料，请到配置管理导入完整配置" }
            pendingText = source
            base = current
            requiredKind = kind
            preview = prepared
        } catch (e: IllegalArgumentException) {
            val reason = e.message ?: "配置校验失败，请检查版本、类型及字段范围"
            error = if (kind == ConfigKind.CONNECTION && reason.startsWith("JSON 格式无效"))
                "无法读取 JSON：$reason" else reason
        }
    }

    fun chooseGameHost(use: Boolean) {
        val source = pendingText ?: return
        val current = base ?: return
        val kind = requiredKind
        useGameHost = use
        stage(source, current, kind, keepChoice = true)
    }

    fun cancelPreview() {
        preview = null
        pendingText = null
        base = null
        requiredKind = null
    }

    fun clearEditor() {
        text = ""
        oversized = false
        editing = false
        cancelPreview()
        error = null
        message = null
    }

    fun clear() {
        clearEditor()
        busy = false
        useGameHost = false
        exportKind = null
        exportSource = null
        confirmEdit = false
        includeGameHost = false
        pendingExport = null
        resetSection = null
    }
}

internal class ConnectionDraft {
    private var initialized = false
    var host by mutableStateOf("")
    var port by mutableStateOf("1000")
    var key by mutableStateOf("")
    var auto by mutableStateOf(false)
    var server by mutableStateOf("")
    var error by mutableStateOf<String?>(null)
    private val lengthErrors = mutableStateMapOf<String, String>()
    val lengthError get() = lengthErrors.values.firstOrNull()

    /** Reject a large paste as a whole, and don't silently save the previous field instead. */
    fun edit(name: String, value: String, limit: Int, accept: (String) -> Unit) {
        error = null
        if (value.length > limit) {
            lengthErrors[name] = "${name}不能超过 $limit 个字符，请重新输入"
        } else {
            lengthErrors.remove(name)
            accept(value)
        }
    }

    fun initialize(current: LinkConfig?) {
        if (initialized) return
        initialized = true
        host = current?.host.orEmpty()
        port = (current?.port ?: 1000).toString()
        key = current?.key.orEmpty()
        auto = current?.autoConnect ?: false
        server = current?.preferredServer?.toString().orEmpty()
    }

    fun clear() {
        initialized = false
        host = ""
        port = "1000"
        key = ""
        auto = false
        server = ""
        error = null
        lengthErrors.clear()
    }
}

private fun Context.configurationActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.takeIf { it !== this }?.configurationActivity()
    else -> null
}

@Composable
internal fun SecureConfigurationWindow() {
    val window = LocalContext.current.configurationActivity()?.window
    DisposableEffect(window) {
        val flag = android.view.WindowManager.LayoutParams.FLAG_SECURE
        val restore = window != null && window.attributes.flags and flag == 0
        if (restore) window?.addFlags(flag)
        onDispose { if (restore) window?.clearFlags(flag) }
    }
}

@Composable
internal fun rememberConfigurationMemory(): ConfigurationMemory {
    val activity = LocalContext.current.configurationActivity()
    return remember(activity) {
        if (activity == null) ConfigurationMemory()
        else ViewModelProvider(activity)[ConfigurationMemory::class.java]
    }
}

@Composable
internal fun ClearConfigurationOnExit(clear: () -> Unit) {
    val activity = LocalContext.current.configurationActivity()
    val latestClear by rememberUpdatedState(clear)
    DisposableEffect(activity) {
        onDispose {
            // A new composition after rotation reuses the same ViewModel. Leaving the page releases it.
            if (activity?.isChangingConfigurations != true) latestClear()
        }
    }
}

/** Provider exception messages can contain a URI or user text, so only fixed messages reach the UI. */
internal fun configurationDocumentError(error: Exception, writing: Boolean): String = when (error) {
    is SecurityException -> "无权访问这个文件，请重新选择并授予访问权限"
    is IllegalArgumentException -> if (writing) "无法写入所选位置，请重新选择文件" else
        "配置文件必须是有效 UTF-8 文本，且不能超过 64 KB"
    else -> if (writing) "配置文件写入失败，请重新选择可写位置。目标文件可能不完整" else
        "配置文件读取失败，请重新选择可用文件"
}

internal fun readConfigurationDocument(resolver: ContentResolver, uri: Uri): String =
    resolver.openInputStream(uri)?.use { readConfigText(it) } ?: throw IOException()

internal fun writeConfigurationDocument(resolver: ContentResolver, uri: Uri, text: String) {
    val output = resolver.openOutputStream(uri, "wt") ?: throw IOException()
    output.use { it.write(text.toByteArray(Charsets.UTF_8)) }
}

@Composable
private fun ConfigurationDialog(title: String, dismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val height = with(LocalDensity.current) { (windowHeight.toDp() - 32.dp).coerceAtLeast(160.dp) }
    Dialog(dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(12.dp).heightIn(max = height),
            shape = RoundedCornerShape(24.dp)) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                content()
            }
        }
    }
}

@Composable
private fun ConfigurationCheck(value: Boolean, label: String, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value, role = Role.Checkbox, onValueChange = change)
        .padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(value, onCheckedChange = null)
        Text(label, Modifier.weight(1f).padding(start = 8.dp))
    }
}

@Composable
private fun ConfigurationPreview(settings: LocalSettings, draft: ConfigurationDraft, applied: () -> Unit) {
    val preview = draft.preview ?: return
    ConfigurationDialog("核对配置变更", draft::cancelPreview) {
        Text("已通过严格校验 · ${if (preview.kind == ConfigKind.CONNECTION) "仅连接资料" else "完整配置"} · 来源版本 ${preview.sourceVersion}")
        if (preview.kind == ConfigKind.CONNECTION) {
            Text("默认保留本机 8111 地址。本人昵称、队友名单与显示偏好保持不变。")
            ConfigurationCheck(draft.useGameHost, "使用资料中的 8111 地址（如有）", draft::chooseGameHost)
        }
        preview.summary.forEach { Text("• $it") }
        draft.message?.let { Text(it, color = colors.primary) }
        draft.error?.let { Text(it, color = colors.error) }
        Text("摘要已隐藏连接密钥。只有点击应用才会保存，受影响的链路会按配置重新连接。")
        PrimaryButton(if (draft.requiredKind == ConfigKind.CONNECTION) "确认导入" else "应用配置", {
            if (settings.value != draft.base) {
                val source = draft.pendingText.orEmpty()
                val kind = draft.requiredKind
                draft.stage(source, settings.value, kind, keepChoice = true)
                draft.message = "当前设置已变化，请核对更新后的摘要后再次应用"
            } else if (settings.change { preview.next }) {
                draft.clear()
                draft.message = "配置已应用"
                applied()
            } else draft.error = CONFIG_SAVE_ERROR
        }, Modifier.fillMaxWidth())
        TextButton(draft::cancelPreview, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("取消") }
    }
}

/** Shared by the connection page and configuration editor. No network request is needed to import. */
@Composable
internal fun ConfigurationImportControl(settings: LocalSettings, draft: ConfigurationDraft,
    connectionOnly: Boolean = false, applied: () -> Unit = {}) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            draft.error = null
            draft.message = null
            draft.busy = true
            try {
                val text = withContext(Dispatchers.IO) { readConfigurationDocument(resolver, uri) }
                draft.stage(text, settings.value, if (connectionOnly) ConfigKind.CONNECTION else null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                draft.error = configurationDocumentError(e, writing = false)
            } finally {
                draft.busy = false
            }
        }
    }
    OutlinedButton({
        try {
            picker.launch(arrayOf("*/*"))
        } catch (_: Exception) {
            draft.error = "系统文件选择器不可用，请使用配置文本编辑"
        }
    }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !draft.busy,
        shape = RoundedCornerShape(16.dp)) {
        Text(if (draft.busy) "正在读取…" else if (connectionOnly) "导入安卓连接资料" else "导入配置文件")
    }
    if (!draft.editing && draft.preview == null && draft.resetSection == null) {
        draft.error?.let { Text(it, Modifier.padding(6.dp), color = colors.error) }
    }
    if (draft.preview == null) draft.message?.let { Hint(it) }
    ConfigurationPreview(settings, draft, applied)
}

private fun SettingsSection.configurationLabel(): String = when (this) {
    SettingsSection.CONNECTION -> "连接与网络"
    SettingsSection.IDENTITY -> "本人身份与队友名单"
    SettingsSection.MAP -> "地图绘制与视角"
    SettingsSection.PLAYER_FIELDS -> "玩家显示字段"
    SettingsSection.ROCKET_FIELDS -> "火箭弹显示字段"
    SettingsSection.BOMB_FIELDS -> "炸弹显示字段"
    SettingsSection.AMMO_FILTERS -> "弹药筛选"
    SettingsSection.APPLICATION -> "应用外观与地图更新地址"
    SettingsSection.QUICK_AND_CIRCLE -> "快捷区与探测圈"
    SettingsSection.ALL -> "全部配置"
}

private fun SettingsSection.configurationImpact(): String = when (this) {
    SettingsSection.CONNECTION -> "清除 Hub 和 FRP 两套连接资料与游戏电脑 8111 地址，关闭自动连接。"
    SettingsSection.IDENTITY -> "清除本人昵称与队友名单。连接资料和显示偏好保持不变。"
    SettingsSection.MAP -> "恢复地图绘制、显示和视角偏好，重置数据链跟随，退出全屏并展开功能栏。连接资料、名单和快捷区折叠设置保持不变。"
    SettingsSection.PLAYER_FIELDS, SettingsSection.ROCKET_FIELDS, SettingsSection.BOMB_FIELDS ->
        "只恢复对应默认、快捷与圈内三组显示字段。触发方式、探测圈半径、网络、名单及筛选保持不变。"
    SettingsSection.AMMO_FILTERS -> "恢复火箭弹和炸弹的筛选开关与阈值。绘制开关、图标尺寸和显示字段保持不变。"
    SettingsSection.APPLICATION -> "恢复主题、屏幕方向、常亮及地图更新地址等应用偏好。"
    SettingsSection.QUICK_AND_CIRCLE -> "恢复快捷区布局、触发方式、探测圈开关和半径。显示字段、网络和名单保持不变。"
    SettingsSection.ALL -> "清除 Hub 和 FRP 两套连接资料、8111 地址、本人昵称、队友名单与地图更新地址，恢复全部长期偏好，退出全屏并展开功能栏。"
}

@Composable
fun ConfigPage(terminal: TerminalModel, back: () -> Unit) {
    val draft = rememberConfigurationMemory().config
    val settings = terminal.settings
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    ClearConfigurationOnExit(draft::clear)
    if (draft.editing) SecureConfigurationWindow()
    val configured = LinkSource.entries.filter { settings.value.connection(it) != null }
    fun openEditor() {
        draft.confirmEdit = false
        draft.clearEditor()
        try {
            draft.text = exportConfig(settings.value, ConfigKind.FULL)
            draft.editing = true
        } catch (_: IllegalArgumentException) {
            draft.error = "当前设置无法导出，请检查设置后重试"
        }
    }
    if (draft.confirmEdit) ConfigurationDialog("确认查看连接密钥", { draft.confirmEdit = false }) {
        Text("完整配置将显示 ${configured.joinToString { it.caption }} 的全部明文密钥，请注意周围环境。")
        PrimaryButton("继续编辑", ::openEditor, Modifier.fillMaxWidth())
        TextButton({ draft.confirmEdit = false }) { Text("取消") }
    }
    val writer = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val text = draft.pendingExport
        if (uri == null || text == null) {
            draft.pendingExport = null
            if (uri == null) draft.message = "已取消导出"
        } else scope.launch {
            draft.busy = true
            draft.error = null
            try {
                withContext(Dispatchers.IO) { writeConfigurationDocument(resolver, uri, text) }
                draft.message = "配置已导出，请妥善保管文件"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                draft.error = configurationDocumentError(e, writing = true)
            } finally {
                draft.pendingExport = null
                draft.busy = false
            }
        }
    }
    ScrollPage("配置管理", { draft.clear(); back() }) {
        Hint("仅连接资料用于共享获授权的连接。完整配置用于个人备份和换机。两者都不包含设备标识、运行态或地图资源。地图全屏与收起功能栏只保存在本机，导入时保持不变。")
        if (settings.repairMessage.isNotBlank()) Hint(settings.repairMessage)
        SectionHeader("导入与配置文本")
        ConfigurationImportControl(settings, draft)
        Hint("配置文本可能包含明文连接密钥。草稿仅保留在内存，旋转屏幕可继续编辑，离开页面会清除。系统回收应用后需重新输入。")
        OutlinedButton({
            if (configured.isEmpty()) openEditor() else draft.confirmEdit = true
        }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !draft.busy) { Text("编辑当前完整配置") }
        OutlinedButton({
            draft.clearEditor()
            draft.editing = true
        }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !draft.busy) { Text("输入配置文本") }
        if (draft.editing && draft.preview == null) {
            // Do not let the editor or its internal undo state participate in Activity state saving.
            CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
                OutlinedTextField(draft.text, { value ->
                    if (value.length <= MAX_CONFIG_BYTES && value.toByteArray(Charsets.UTF_8).size <= MAX_CONFIG_BYTES) {
                        draft.text = value
                        draft.oversized = false
                        draft.error = null
                        draft.message = null
                    } else {
                        draft.oversized = true
                        draft.error = "配置文本不能超过 64 KB，请重新输入"
                    }
                }, Modifier.fillMaxWidth().testTag("configuration-text"),
                    label = { Text("配置 JSON 文本") }, minLines = 8, maxLines = 18,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, autoCorrectEnabled = false))
            }
            draft.error?.let { Text(it, Modifier.padding(6.dp), color = colors.error) }
            Button({ draft.stage(draft.text, settings.value) }, Modifier.fillMaxWidth().heightIn(min = 48.dp),
                enabled = !draft.busy && !draft.oversized && draft.text.isNotBlank()) { Text("校验并查看摘要") }
            TextButton(draft::clearEditor, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("取消文本编辑") }
        }
        SectionHeader("导出备份")
        Hint("旧版 APP 可读 Hub 单套资料。FRP 单套和新版完整备份需要支持双来源的 APP。")
        OutlinedButton({
            draft.exportSource = configured.singleOrNull()
            draft.exportKind = ConfigKind.CONNECTION
            draft.includeGameHost = false
        },
            Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !draft.busy) { Text("导出仅连接资料") }
        OutlinedButton({ draft.exportKind = ConfigKind.FULL }, Modifier.fillMaxWidth().heightIn(min = 48.dp),
            enabled = !draft.busy) { Text("导出完整配置") }
        SectionHeader("恢复默认配置")
        SettingsSection.entries.forEach { section ->
            OutlinedButton({ draft.error = null; draft.resetSection = section }, Modifier.fillMaxWidth().heightIn(min = 48.dp),
                enabled = !draft.busy) { Text("重置${section.configurationLabel()}") }
        }
        Hint("已启用的地图资源与本机设备标识独立保存，恢复默认不会删除它们。")
    }
    draft.exportKind?.let { kind ->
        ConfigurationDialog("确认导出风险", { draft.exportKind = null }) {
            val single = kind == ConfigKind.CONNECTION
            if (single) {
                if (configured.isEmpty()) Text("请先配置数据链再导出连接资料")
                else {
                    Text("选择一套连接资料")
                    configured.forEach { source ->
                        ConfigurationCheck(draft.exportSource == source, source.caption) { draft.exportSource = source }
                    }
                }
            }
            val included = if (single) configured.filter { it == draft.exportSource } else configured
            if (included.isNotEmpty()) Text("将导出 ${included.joinToString { it.caption }}，包含 ${included.size} 份明文连接密钥。请仅保存到可信位置，并仅向获授权的人分享。")
            Text(if (kind == ConfigKind.CONNECTION) "仅导出连接资料，不包含本人昵称、队友名单或显示偏好。" else
                "完整配置包含 8111 地址、本人昵称、队友名单与长期偏好。地图全屏与收起功能栏、设备标识、运行态和地图资源不会导出。")
            if (kind == ConfigKind.CONNECTION) ConfigurationCheck(draft.includeGameHost,
                "同时导出游戏电脑 8111 地址") { draft.includeGameHost = it }
            if (!single || included.isNotEmpty()) PrimaryButton("了解风险并选择保存位置", {
                draft.error = null
                draft.message = null
                draft.exportKind = null
                draft.pendingExport = try {
                    exportConfig(settings.value, kind, draft.includeGameHost, draft.exportSource ?: LinkSource.HUB)
                } catch (e: IllegalArgumentException) {
                    draft.error = e.message ?: "配置导出失败，请检查设置"
                    null
                }
                if (draft.pendingExport != null) try {
                    writer.launch(if (kind == ConfigKind.CONNECTION) "wtmonitor-${draft.exportSource?.field}.json" else "wtmonitor-full.json")
                } catch (_: Exception) {
                    draft.pendingExport = null
                    draft.error = "无法打开文件保存界面，请稍后重试"
                }
            }, Modifier.fillMaxWidth())
            TextButton({ draft.exportKind = null }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("取消") }
        }
    }
    draft.resetSection?.let { section ->
        ConfigurationDialog("确认重置${section.configurationLabel()}", { draft.resetSection = null }) {
            Text(section.configurationImpact())
            Text("已启用的地图资源与本机设备标识保持不变。")
            draft.error?.let { Text(it, color = colors.error) }
            PrimaryButton("确认重置", {
                if (settings.reset(section)) {
                    draft.clear()
                    draft.message = "已恢复${section.configurationLabel()}默认值"
                } else draft.error = CONFIG_SAVE_ERROR
            }, Modifier.fillMaxWidth())
            TextButton({ draft.resetSection = null }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("取消") }
        }
    }
}
