package com.fishfy.wtmonitorterminal.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Owned by one collapsed map. Pending taps and idle time never overlap. */
internal class MapOverlay(private val scope: CoroutineScope, private val timeout: Long) {
    var visible by mutableStateOf(false)
        private set
    private var timer: Job? = null
    private var touching = false
    private var pressing = false
    private var showOnTap = false

    fun mapDown() {
        timer?.cancel()
        touching = true
        showOnTap = !visible
    }

    fun mapUp(tapDelay: Long? = null) {
        touching = false
        if (tapDelay == null || pressing) idle()
        else timer = scope.launch {
            delay(tapDelay)
            display(showOnTap)
        }
    }

    fun buttonDown(pressed: Boolean) {
        pressing = pressed
        if (pressed) timer?.cancel() else idle()
    }

    fun display(show: Boolean) {
        visible = show
        idle()
    }

    fun cancelInput() {
        touching = false
        idle()
    }

    private fun idle() {
        timer?.cancel()
        if (visible && !touching && !pressing) timer = scope.launch {
            delay(timeout)
            visible = false
        }
    }
}

@Composable
internal fun rememberMapOverlay(fullscreen: Boolean, scene: Long, inputSession: Int): MapOverlay {
    val scope = rememberCoroutineScope()
    val timeout = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(
        4000L, containsIcons = true, containsText = false, containsControls = true) ?: 4000L
    val overlay = remember(fullscreen, scene, inputSession, timeout) { MapOverlay(scope, timeout) }
    DisposableEffect(overlay) { onDispose { overlay.display(false) } }
    return overlay
}

@Composable
internal fun MapWindowActions(
    fullscreen: Boolean, overlay: MapOverlay?, toggleFullscreen: () -> Unit, togglePanels: () -> Unit,
    modifier: Modifier = Modifier
) {
    val touch = if (overlay == null) Modifier else Modifier.pointerInput(overlay) {
        // Observe the initial pass without consuming anything from the two IconButtons.
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            overlay.buttonDown(true)
            try {
                do { val event = awaitPointerEvent(PointerEventPass.Initial) }
                while (event.changes.any { it.pressed })
            } finally { overlay.buttonDown(false) }
        }
    }
    Surface(modifier, shape = RoundedCornerShape(24.dp), color = colors.surface,
        shadowElevation = if (overlay == null) 0.dp else 4.dp) {
        Row(touch) {
            IconButton({ overlay?.display(false); toggleFullscreen() }, Modifier.size(48.dp)) {
                Symbol(if (fullscreen) Glyph.ExitFullscreen else Glyph.Fullscreen, 23, colors.primary,
                    if (fullscreen) "退出全屏" else "全屏")
            }
            IconButton({ overlay?.display(false); togglePanels() }, Modifier.size(48.dp)) {
                Symbol(if (overlay == null) Glyph.HidePanels else Glyph.ShowPanels, 23, colors.primary,
                    if (overlay == null) "收起功能栏" else "展开功能栏")
            }
        }
    }
}
