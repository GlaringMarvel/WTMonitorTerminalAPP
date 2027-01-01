package com.fishfy.wtmonitorterminal.ui

import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fishfy.wtmonitorterminal.data.link.SNAP_LAYOUT
import com.fishfy.wtmonitorterminal.settings.*
import com.fishfy.wtmonitorterminal.TerminalModel
import java.net.Inet4Address
import kotlinx.coroutines.launch

@Composable
private fun NetworkStatus(label: String, allowed: Boolean, requestLan: () -> Unit) {
    val cm = LocalContext.current.getSystemService(ConnectivityManager::class.java)
    var address by remember { mutableStateOf<String?>(null) }
    DisposableEffect(cm) {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                address = properties.linkAddresses.map { it.address }
                    .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
            }
            override fun onLost(network: Network) { address = null }
        }
        cm.registerDefaultNetworkCallback(callback, Handler(Looper.getMainLooper()))
        onDispose { cm.unregisterNetworkCallback(callback) }
    }
    Panel {
        Entry(Glyph.Signal, "本机 IPv4", address ?: "未获取")
        DividerLine()
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Symbol(Glyph.Link, 21, colors.primary)
            Text(label, Modifier.padding(start = 14.dp), color = colors.onSurface, fontSize = 15.sp)
        }
    }
    if (!allowed) {
        ErrorLine("未获得局域网访问权限。如系统不再询问，请在应用权限中允许后返回。")
        TextButton(onClick = requestLan) { Text("重新请求权限") }
    }
}

@Composable
private fun Field(value: String, label: String, keyboard: KeyboardType = KeyboardType.Uri,
                  secret: Boolean = false, edit: (String) -> Unit) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(value, edit, Modifier.fillMaxWidth().padding(vertical = 5.dp), singleLine = true,
        shape = RoundedCornerShape(16.dp), label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false),
        visualTransformation = if (secret && !visible) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon = {
            if (secret) IconButton({ visible = !visible }) {
                Symbol(Glyph.Eye, 21, if (visible) colors.primary else colors.outline,
                    if (visible) "隐藏密钥" else "显示密钥")
            } else if (value.isNotEmpty()) IconButton({ edit("") }) {
                Symbol(Glyph.Close, 20, colors.outline, "清空")
            }
        })
}

@Composable
private fun ErrorLine(error: String?) {
    if (error != null) Text(error, Modifier.padding(6.dp), color = colors.error, fontSize = 14.sp)
}

@Composable
fun GamePage(terminal: TerminalModel, back: () -> Unit, requestLan: () -> Unit) {
    val settings = terminal.settings
    val game by terminal.game.collectAsState()
    val allowed by terminal.allowed.collectAsState()
    val scope = rememberCoroutineScope()
    val current = settings.value.gameHost
    var host by rememberSaveable { mutableStateOf(current) }
    var oversized by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    var success by remember { mutableStateOf(false) }
    fun saveAddress(value: String) {
        if (settings.change { it.copy(gameHost = value) }) back() else error = CONFIG_SAVE_ERROR
    }
    fun check(save: Boolean) {
        val value = host.trim()
        if (checking || oversized) return
        if (save && value.isEmpty()) {
            saveAddress("")
        } else if (!isHost(value)) {
            error = "请输入有效的电脑 IPv4 或主机名，点号请用英文半角"
        } else if (save && (current.isEmpty() || current == value || success)) {
            saveAddress(value)
        } else if (!allowed) {
            requestLan()
        } else {
            checking = true
            scope.launch {
                val failure = terminal.checkGame(value)
                checking = false
                if (oversized || host.trim() != value) return@launch
                error = failure
                success = failure == null
                if (success && save) saveAddress(value)
            }
        }
    }
    ScrollPage("游戏电脑 · 8111", back) {
        NetworkStatus(if (current.isEmpty()) "未配置" else game.label, allowed, requestLan)
        if (game.online) {
            val info = game.info
            if (info != null) {
                val type = if (info.hud == 0) "空战" else "地面"
                val image = game.map?.let { "${it.compressed.size / 1024} KB" } ?: "等待原图"
                Hint("$type · 地图版本 ${info.generation} · $image\n对象 ${game.objects?.rows?.length() ?: 0} 个 · 已收 ${game.frames} 帧")
            }
            if (game.problem.isNotBlank()) ErrorLine(game.problem)
        }
        SectionHeader("游戏电脑地址")
        Field(host, "电脑的 IPv4 地址或主机名") {
            oversized = it.length > 253
            success = false
            if (oversized) error = "电脑地址不能超过 253 个字符，请重新输入"
            else { host = it; error = null }
        }
        ErrorLine(error)
        if (success) Text("8111 接口可用", color = colors.primary)
        Hint("只填游戏电脑地址，端口固定为 8111。更换地址时会先测试，失败保留原配置。留空保存可清除。")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            OutlinedButton({ check(false) }, Modifier.weight(1f).heightIn(min = 48.dp), enabled = !checking) {
                Text(if (checking) "测试中…" else "测试连接")
            }
            PrimaryButton("保存", { check(true) }, Modifier.weight(1f))
        }
        if (current.isNotBlank() && !game.online && allowed) {
            TextButton({ terminal.reconnectGame() }) { Text("重试已保存地址") }
        }
    }
}

@Composable
fun LinkPage(terminal: TerminalModel, back: () -> Unit, requestLan: () -> Unit) {
    val settings = terminal.settings
    val status by terminal.link.collectAsState()
    val allowed by terminal.allowed.collectAsState()
    val current = settings.value.connection(status.source)
    var editSource by rememberSaveable { mutableStateOf(status.source) }
    val memory = rememberConfigurationMemory()
    val draft = if (editSource == LinkSource.HUB) memory.connection else memory.frp
    draft.initialize(settings.value.connection(editSource))
    SecureConfigurationWindow()
    ClearConfigurationOnExit { memory.connection.clear(); memory.frp.clear(); memory.connectionImport.clear() }
    fun save(connect: Boolean) {
        if (draft.lengthError != null) return
        try {
            val number = draft.server.trim().takeIf { it.isNotEmpty() }?.let {
                it.toIntOrNull() ?: throw IllegalArgumentException("请输入整数服务器编号，或留空")
            }
            val link = LinkConfig(draft.host.trim(), draft.port.trim().toIntOrNull() ?: 0, draft.key.trim(), draft.auto, number)
            if (!settings.change { it.withConnection(editSource, link) }) {
                draft.error = CONFIG_SAVE_ERROR
                return
            }
            if (connect) terminal.switchLink(editSource)
            back()
        } catch (e: IllegalArgumentException) {
            draft.error = e.message
        }
    }

    ScrollPage("连接与网络状态", back) {
        SectionHeader("当前来源 · ${status.source.caption}")
        if (settings.repairMessage.isNotBlank()) ErrorLine(settings.repairMessage)
        NetworkStatus(if (current == null) "未配置" else status.label, allowed, requestLan)
        if (current != null) {
            val latency = status.ping?.let { "$it ms" } ?: if (status.heartbeat) "已连接" else "离线"
            val server = status.server?.let { "数据口 #$it" } ?: if (status.fallback) "降级" else "等待数据"
            val seq = status.snapshot?.seq?.toString() ?: "—"
            val link = if (status.protocol > 0) {
                " · 协议 v${status.protocol} 布局 $SNAP_LAYOUT"
            } else ""
            Hint("心跳 $latency · $server$link · ${status.bytesPerSecond / 1024} KB/s\n已收 ${status.count} 帧 · ${status.rate} 帧/秒 · 序号 $seq")
            if (status.protocol > 0) {
                fun compression(online: Boolean, lz4: Boolean) = if (!online) "未连接" else if (lz4) "LZ4" else "无压缩"
                Hint("心跳口 ${compression(status.heartbeat, status.heartbeatLz4)} · 数据口 ${compression(status.server != null, status.dataLz4)}")
                when {
                    status.fallback -> Hint("仅玩家流，暂不提供弹药和炮口信息")
                    status.full && terminal.mapRuntime.directory.identity.me?.state != 0 -> Hint("未识别到存活的本人，个人告警暂不可用")
                }
            }
            if (status.closingFallback) Hint("等待后端确认关闭降级流")
            if (status.active && status.problem.isNotBlank()) ErrorLine(status.problem)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PrimaryButton(if (status.active) "重新连接" else "手动连接",
                    { terminal.reconnectLink() }, Modifier.weight(1f))
                if (status.active) OutlinedButton({ terminal.disconnectLink() },
                    Modifier.heightIn(min = 48.dp)) { Text("断开") }
            }
        }
        Spacer(Modifier.height(12.dp))
        ConfigurationImportControl(settings, memory.connectionImport, connectionOnly = true, applied = back)
        SectionHeader("手动填写数据链")
        OptionTabs(LinkSource.entries, editSource, LinkSource::caption) { editSource = it }
        Hint("两套资料分别保存。切换标签只编辑，冷启动默认选择 Hub。")
        key(editSource) {
            Field(draft.host, "心跳主机名或 IPv4 地址") { draft.edit("心跳地址", it, 253) { value -> draft.host = value } }
            Field(draft.port, "心跳端口", KeyboardType.Number) { draft.edit("心跳端口", it, 5) { value -> draft.port = value } }
            CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
                Field(draft.key, "连接密钥 · 32 位十六进制", KeyboardType.Password, secret = true) {
                    draft.edit("连接密钥", it, 32) { value -> draft.key = value }
                }
            }
            Field(draft.server, "首选服务器编号（可选）", KeyboardType.Number) {
                draft.edit("服务器编号", it, 10) { value -> draft.server = value }
            }
            if (editSource == LinkSource.HUB) {
                Row(Modifier.fillMaxWidth().padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("自动连接", Modifier.weight(1f), color = colors.onSurface)
                    Switch(draft.auto, { draft.auto = it })
                }
            } else Hint("FRP 需手动连接。请确认心跳口和服务器公布的数据口均可从手机访问。")
            ErrorLine(draft.lengthError ?: draft.error)
            Hint("密钥保存在应用本地。数据链使用明文传输，请仅在可信网络内使用。")
            PrimaryButton("保存", { save(false) }, Modifier.fillMaxWidth())
            if (editSource != status.source) {
                OutlinedButton({ save(true) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("切换并连接") }
            }
        }
    }
}
