package com.fishfy.wtmonitorterminal.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val dark = darkColorScheme(
    background = Color(0xFF0D1215), onBackground = Color(0xFFF2F6F8),
    surface = Color(0xFF181F23), onSurface = Color(0xFFF2F6F8),
    surfaceContainer = Color(0xFF1A2327), surfaceVariant = Color(0xFF243035),
    onSurfaceVariant = Color(0xFFA3B1B8), outline = Color(0xFF73868C),
    outlineVariant = Color(0xFF2B393E), primary = Color(0xFF69E1BF),
    onPrimary = Color(0xFF052A23), primaryContainer = Color(0xFF183C36),
    onPrimaryContainer = Color(0xFF8AF3D4), secondary = Color(0xFF8BB2F6)
)
private val light = lightColorScheme(
    background = Color(0xFFF3F6F7), onBackground = Color(0xFF142123),
    surface = Color.White, onSurface = Color(0xFF142123),
    surfaceContainer = Color.White, surfaceVariant = Color(0xFFECF1F2),
    onSurfaceVariant = Color(0xFF53656B), outline = Color(0xFF6C8084),
    outlineVariant = Color(0xFFDAE3E4), primary = Color(0xFF007C62),
    onPrimary = Color.White, primaryContainer = Color(0xFFCCF3E7),
    onPrimaryContainer = Color(0xFF00644D), secondary = Color(0xFF406BB2)
)

val colors @Composable get() = MaterialTheme.colorScheme

@Composable
fun TerminalTheme(isLight: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isLight) light else dark, content = content)
}

enum class Glyph(val path: String) {
    Fullscreen("M9 3H3V9 M15 3H21V9 M3 15V21H9 M15 21H21V15"),
    ExitFullscreen("M3 9H9V3 M15 3V9H21 M3 15H9V21 M15 21V15H21"),
    HidePanels("M3 4H21V20H3Z M15 4V20 M7 9L10 12 7 15"),
    ShowPanels("M3 4H21V20H3Z M15 4V20 M10 9L7 12 10 15"),
    Map("M2 5.5L8.5 3 15.5 5.5 22 3V18.5L15.5 21 8.5 18.5 2 21Z M8.5 3V18.5 M15.5 5.5V21"),
    People("M14 8a4 4 0 1 1-8 0a4 4 0 1 1 8 0 M2.5 20v-1a5 5 0 0 1 5-5h5a5 5 0 0 1 5 5v1 M17 4.5a4 4 0 0 1 0 7 M19 14.5a5 5 0 0 1 2.8 4.5v1"),
    Settings("M9.5 4L10 2h4l.5 2 2 1.15 2-.5 2.1 3.6-1.5 1.6v3.8l1.5 1.6-2.1 3.6-2-.5-2 1.15L14 22h-4l-.5-2.5-2-1.15-2 .5-2.1-3.6 1.5-1.6v-3.8l-1.5-1.6 2.1-3.6 2 .5Z M15.5 12a3.5 3.5 0 1 1-7 0a3.5 3.5 0 1 1 7 0"),
    Sun("M17 12a5 5 0 1 1-10 0a5 5 0 1 1 10 0 M12 2V4 M12 20V22 M2 12H4 M20 12H22 M5 5L6.3 6.3 M17.7 17.7L19 19 M5 19L6.3 17.7 M17.7 6.3L19 5"),
    Moon("M20.8 15A9.2 9.2 0 0 1 9 3.2 9.3 9.3 0 1 0 20.8 15Z"),
    Desktop("M4 4H20Q22 4 22 6V15Q22 17 20 17H4Q2 17 2 15V6Q2 4 4 4Z M12 17V21 M8 21H16"),
    Signal("M3 9Q12 1 21 9 M6.5 12.5Q12 7.5 17.5 12.5 M10 16Q12 14 14 16 M12 19H12.1"),
    Link("M8 14.5L5.5 17A2.8 2.8 0 0 1 1.5 13L6 8.5A4 4 0 0 1 11.5 8 M16 9.5L18.5 7A2.8 2.8 0 0 1 22.5 11L18 15.5A4 4 0 0 1 12.5 16 M8.5 12H15.5"),
    Radio("M14 12a2 2 0 1 1-4 0a2 2 0 1 1 4 0 M7.7 7.7a6 6 0 0 0 0 8.6 M16.3 7.7a6 6 0 0 1 0 8.6 M4.9 4.9a10 10 0 0 0 0 14.2 M19.1 4.9a10 10 0 0 1 0 14.2"),
    Layers("M2 7L12 2 22 7 12 12Z M2 12L12 17 22 12 M2 17L12 22 22 17"),
    Right("M9 6L15 12 9 18"),
    Back("M20 12H4 M11 5L4 12 11 19"),
    User("M16.2 8a4.2 4.2 0 1 1-8.4 0a4.2 4.2 0 1 1 8.4 0 M4.6 20a7.5 6 0 0 1 14.8 0"),
    Pen("M4 16L17 3Q18 2 19 3L21 5Q22 6 21 7L8 20 3 21Z M15 5L19 9"),
    Phone("M7 2H17Q19 2 19 4V20Q19 22 17 22H7Q5 22 5 20V4Q5 2 7 2Z M11 18H13"),
    Import("M12 3V15 M7.5 10.5L12 15 16.5 10.5 M3 15V19Q3 21 5 21H19Q21 21 21 19V15"),
    Search("M18 10.5a7.5 7.5 0 1 1-15 0a7.5 7.5 0 1 1 15 0 M16 16L21 21"),
    Eye("M2 12Q12 -3 22 12Q12 27 2 12Z M15 12a3 3 0 1 1-6 0a3 3 0 1 1 6 0"),
    Check("M4 12L10 18 20 6"),
    Close("M6 6L18 18 M6 18L18 6"),
}

@Composable
fun Symbol(icon: Glyph, size: Int = 22, color: Color = colors.onSurface, description: String? = null) {
    val path = remember(icon) { PathParser().parsePathString(icon.path).toPath() }
    Canvas(Modifier.size(size.dp).semantics { if (description != null) contentDescription = description }) {
        scale(this.size.width / 24f, pivot = Offset.Zero) {
            drawPath(path, color, style = Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
fun PageHeader(title: String, back: (() -> Unit)? = null, action: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = if (back == null) 21.dp else 6.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (back != null) IconButton(back) { Symbol(Glyph.Back, 24, description = "返回") }
        Text(title, Modifier.weight(1f), color = colors.onBackground,
            fontSize = if (back == null) 26.sp else 21.sp, lineHeight = if (back == null) 32.sp else 27.sp,
            fontWeight = FontWeight.Bold)
        action()
    }
}

@Composable
fun SectionHeader(text: String) {
    Text(text, Modifier.padding(start = 6.dp, top = 18.dp, bottom = 9.dp),
        color = colors.onSurfaceVariant, fontSize = 13.sp, fontWeight = FontWeight.Medium)
}

@Composable
fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(colors.surface),
        content = content)
}

@Composable
fun Entry(icon: Glyph, label: String, hint: String = "", click: (() -> Unit)? = null,
          control: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().then(if (click != null) Modifier.clickable(onClick = click) else Modifier)
        .heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(35.dp).background(colors.primaryContainer, CircleShape), Alignment.Center) {
            Symbol(icon, 19, colors.primary)
        }
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 16.sp, lineHeight = 22.sp, color = colors.onSurface)
            if (hint.isNotBlank()) Text(hint, fontSize = 14.sp, lineHeight = 19.sp, color = colors.onSurfaceVariant)
        }
        if (control != null) control()
        else if (click != null) Symbol(Glyph.Right, 16, colors.outline)
    }
}

@Composable
fun DividerLine() {
    HorizontalDivider(Modifier.padding(start = 62.dp, end = 16.dp), color = colors.outlineVariant.copy(alpha = .58f))
}

@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: Glyph? = null) {
    Button(onClick = onClick, modifier = modifier.heightIn(min = 48.dp), shape = RoundedCornerShape(16.dp),
        contentPadding = PaddingValues(horizontal = 23.dp, vertical = 12.dp)) {
        if (icon != null) {
            Symbol(icon, 19, colors.onPrimary)
            Spacer(Modifier.width(9.dp))
        }
        Text(text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun Hint(text: String) {
    Text(text, Modifier.padding(horizontal = 6.dp, vertical = 10.dp),
        fontSize = 13.sp, lineHeight = 20.sp, color = colors.onSurfaceVariant)
}
