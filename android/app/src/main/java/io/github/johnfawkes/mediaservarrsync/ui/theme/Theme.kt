package io.github.johnfawkes.mediaservarrsync.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp

/** The web UI's palette, so the app and the dashboard look like one product. */
object Palette {
    val Bg = Color(0xFF0D0D0F)
    val Surface = Color(0xFF161618)
    val SurfaceHigh = Color(0xFF1E1E21)
    val Border = Color(0xFF2A2A2E)
    val Accent = Color(0xFFE5A00D)
    val Text = Color(0xFFE8E8E8)
    val Muted = Color(0xFF8A8A8F)          // a touch lighter than the web's #666 for small text on phones
    val Success = Color(0xFF4ADE80)
    val Warn = Color(0xFFFB923C)
    val Error = Color(0xFFF87171)
    val Info = Color(0xFF60A5FA)
    val Profile = Color(0xFF34D399)
    val Format = Color(0xFFA78BFA)
}

val Mono = FontFamily.Monospace

private val colors = darkColorScheme(
    primary = Palette.Accent,
    onPrimary = Color(0xFF0D0D0F),
    primaryContainer = Color(0x33E5A00D),
    onPrimaryContainer = Palette.Accent,
    // Selected tabs and filter chips: the accent, like the web UI, not Material's default lavender.
    secondary = Palette.Accent,
    onSecondary = Color(0xFF0D0D0F),
    secondaryContainer = Color(0x33E5A00D),
    onSecondaryContainer = Palette.Accent,
    background = Palette.Bg,
    onBackground = Palette.Text,
    surface = Palette.Bg,
    onSurface = Palette.Text,
    surfaceVariant = Palette.Surface,
    onSurfaceVariant = Palette.Muted,
    surfaceContainer = Palette.Surface,
    surfaceContainerLow = Palette.Surface,
    surfaceContainerHigh = Palette.SurfaceHigh,
    surfaceContainerHighest = Palette.SurfaceHigh,
    outline = Palette.Border,
    outlineVariant = Palette.Border,
    error = Palette.Error,
    onError = Color(0xFF0D0D0F),
)

private val base = Typography()
private val typography = base.copy(
    labelSmall = base.labelSmall.copy(fontFamily = Mono, letterSpacing = 0.6.sp),
    labelMedium = base.labelMedium.copy(fontFamily = Mono, letterSpacing = 0.8.sp),
)

val PathStyle = TextStyle(fontFamily = Mono, fontSize = 13.sp, lineHeight = 18.sp)

/** Outlined buttons for primary actions: Material 3's default outlined colour is a muted grey. */
@Composable
fun accentOutlinedColors() = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = Palette.Accent)

@Composable
fun ServarrTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, typography = typography, content = content)
}
