package com.fishfy.wtmonitorterminal.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.fishfy.wtmonitorterminal.data.maps.LibraryMap
import com.fishfy.wtmonitorterminal.data.maps.decodeMapImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun LibraryRow(map: LibraryMap, open: () -> Unit) {
    val installed = map.directory != null
    Row(Modifier.fillMaxWidth().clickable(enabled = installed, onClickLabel = "预览地图", onClick = open)
        .padding(horizontal = 6.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (installed) LibraryImage(map, thumbnail = true,
            modifier = Modifier.size(54.dp).clip(RoundedCornerShape(10.dp)))
        Column(Modifier.weight(1f)) {
            Text(map.title, fontSize = 16.sp, color = colors.onSurface)
            if (map.title != map.scene) Text(map.scene, fontSize = 13.sp, color = colors.onSurfaceVariant)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(map.kind.title, color = colors.primary, fontSize = 13.sp)
            if (!installed || map.area == null)
                Text(if (!installed) "未安装" else "无坐标", color = colors.onSurfaceVariant, fontSize = 12.sp)
        }
    }
    HorizontalDivider(color = colors.outlineVariant)
}

@Composable
internal fun LibraryPreview(map: LibraryMap, use: () -> Unit = {}, dismiss: () -> Unit) {
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(12.dp).widthIn(max = 800.dp).fillMaxSize(), shape = RoundedCornerShape(20.dp)) {
            BoxWithConstraints(Modifier.padding(14.dp)) {
                val previewHeight = (maxHeight - 144.dp).coerceAtLeast(140.dp)
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(map.scene, fontSize = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(map.kind.title + if (map.area == null) " · 无坐标，可设为底图，不叠加数据链" else " · 已配置坐标",
                                color = colors.onSurfaceVariant, fontSize = 13.sp)
                        }
                        TextButton(onClick = dismiss) { Text("关闭") }
                    }
                    Spacer(Modifier.height(10.dp))
                    LibraryImage(map, thumbnail = false, modifier = Modifier.fillMaxWidth().height(previewHeight)
                        .clip(RoundedCornerShape(10.dp)))
                    Spacer(Modifier.height(8.dp))
                    PrimaryButton("用作当前地图", use, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun LibraryImage(map: LibraryMap, thumbnail: Boolean, modifier: Modifier) {
    val dir = map.directory ?: return
    // 版本目录变化时丢弃旧图。LazyColumn 只为当前可见行请求缩略图。
    key(dir, thumbnail) {
        val result by produceState<Result<ImageBitmap>?>(null) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    val thumb = dir.resolve("thumb.png")
                    val file = if (thumbnail && thumb.isFile) thumb else dir.resolve("base.png")
                    file.decodeMapImage(if (thumbnail) 160 else 2048).asImageBitmap()
                }
            }
        }
        Box(modifier.background(colors.surfaceVariant), contentAlignment = Alignment.Center) {
            val image = result?.getOrNull()
            when {
                image != null -> Image(image, if (thumbnail) null else "底图预览 · ${map.scene}",
                    Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                result != null -> Text(if (thumbnail) "无图" else "底图读取失败", fontSize = 13.sp)
                !thumbnail -> CircularProgressIndicator()
            }
        }
    }
}
