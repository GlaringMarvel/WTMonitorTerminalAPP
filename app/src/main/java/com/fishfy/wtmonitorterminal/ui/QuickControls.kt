package com.fishfy.wtmonitorterminal.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fishfy.wtmonitorterminal.Detail
import com.fishfy.wtmonitorterminal.settings.InfoOptions
import com.fishfy.wtmonitorterminal.settings.QuickPriority

@Composable
internal fun QuickControls(side: Boolean, options: InfoOptions, paired: Boolean, active: Boolean,
                           swap: () -> Unit, quick: (Boolean) -> Unit, reset: () -> Unit,
                           fold: () -> Unit, open: (Detail) -> Unit) {
    val height = when (options.priority) {
        QuickPriority.MAP -> 48.dp
        QuickPriority.BALANCED -> 56.dp
        QuickPriority.QUICK -> 68.dp
    }
    val padding = PaddingValues(4.dp)
    val main: @Composable RowScope.() -> Unit = {
        val item = (if (side) Modifier.weight(1f) else Modifier).heightIn(min = height)
        TextButton(swap, item, enabled = paired, contentPadding = padding) { Text("陆空切换") }
        QuickButton(item, active, options.hold, quick)
    }
    val view: @Composable RowScope.() -> Unit = {
        val item = (if (side) Modifier.weight(1f) else Modifier).heightIn(min = height)
        TextButton(reset, item, contentPadding = padding) { Text("复位") }
        TextButton(fold, item, contentPadding = padding) { Text("折叠") }
    }
    val settings: @Composable RowScope.() -> Unit = {
        val item = if (side) Modifier.weight(1f) else Modifier
        TextButton({ open(Detail.MapSettings) }, item, contentPadding = padding) { Text("地图设置") }
        TextButton({ open(Detail.Library) }, item, contentPadding = padding) { Text("地图库") }
    }
    val display: @Composable () -> Unit = {
        TextButton({ open(Detail.MapDisplay) }, if (side) Modifier.fillMaxWidth() else Modifier,
            contentPadding = padding) { Text("地图显示") }
    }
    if (side) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // Two four-character labels plus the quick button's horizontal padding on each side.
            val columns = if (maxWidth < 32.dp + 112.dp * LocalDensity.current.fontScale) 1 else 2
            FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = columns,
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                main(); view(); settings()
            }
        }
        display()
    } else Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
        main(); view(); settings(); display()
    }
}

@Composable
private fun QuickButton(modifier: Modifier, active: Boolean, hold: Boolean, change: (Boolean) -> Unit) {
    val set by rememberUpdatedState(change)
    // 按压手势只跟踪从按钮起按的那根手指。地图有自己的命中区域及手势检测器。
    val input = if (!hold) Modifier.clickable(role = Role.Button) { set(!active) } else
        Modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                down.consume()
                try {
                    set(true)
                    while (true) {
                        val drag = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (!drag.pressed || drag.isConsumed || drag.position.x !in 0f..size.width.toFloat() ||
                            drag.position.y !in 0f..size.height.toFloat()) break
                    }
                } finally { set(false) }
            }
        }
    Box(modifier.clip(RoundedCornerShape(18.dp))
        .background(if (active) colors.primary else colors.primaryContainer)
        .semantics(mergeDescendants = true) {
            role = Role.Button
            selected = active
            stateDescription = if (hold) "按住显示" else if (active) "已开启" else "已关闭"
        }.then(input).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
        Text("快捷信息", color = if (active) colors.onPrimary else colors.onPrimaryContainer,
            fontSize = 14.sp, textAlign = TextAlign.Center)
    }
}
