package dev.emufleet.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.emufleet.domain.InstanceStatus
import dev.emufleet.domain.LogLevel

/** Brand palette. A dark, slightly blue base with a mint accent. */
object EmuColors {
    val Background = Color(0xFF0E1116)
    val Surface = Color(0xFF161B22)
    val SurfaceHigh = Color(0xFF1F2630)
    val Outline = Color(0xFF2D3540)
    val Accent = Color(0xFF3DDC97)
    val AccentDim = Color(0xFF1E5C45)
    val Secondary = Color(0xFF7AA2F7)
    val TextPrimary = Color(0xFFE6EDF3)
    val TextSecondary = Color(0xFF8B949E)

    val Running = Color(0xFF3DDC97)
    val Booting = Color(0xFFE5C07B)
    val Stopping = Color(0xFFF78C6C)
    val Stopped = Color(0xFF5C6773)
    val Error = Color(0xFFFF6B6B)
}

fun InstanceStatus.color(): Color = when (this) {
    InstanceStatus.RUNNING -> EmuColors.Running
    InstanceStatus.STARTING, InstanceStatus.BOOTING -> EmuColors.Booting
    InstanceStatus.STOPPING -> EmuColors.Stopping
    InstanceStatus.STOPPED -> EmuColors.Stopped
}

fun InstanceStatus.label(): String = when (this) {
    InstanceStatus.RUNNING -> "Running"
    InstanceStatus.STARTING -> "Starting"
    InstanceStatus.BOOTING -> "Booting"
    InstanceStatus.STOPPING -> "Stopping"
    InstanceStatus.STOPPED -> "Stopped"
}

fun LogLevel.color(): Color = when (this) {
    LogLevel.INFO -> EmuColors.TextSecondary
    LogLevel.SUCCESS -> EmuColors.Running
    LogLevel.WARNING -> EmuColors.Booting
    LogLevel.ERROR -> EmuColors.Error
}

private val colorScheme = darkColorScheme(
    primary = EmuColors.Accent,
    onPrimary = Color(0xFF00281A),
    primaryContainer = EmuColors.AccentDim,
    onPrimaryContainer = EmuColors.TextPrimary,
    secondary = EmuColors.Secondary,
    background = EmuColors.Background,
    onBackground = EmuColors.TextPrimary,
    surface = EmuColors.Surface,
    onSurface = EmuColors.TextPrimary,
    surfaceVariant = EmuColors.SurfaceHigh,
    onSurfaceVariant = EmuColors.TextSecondary,
    surfaceContainer = EmuColors.Surface,
    surfaceContainerHigh = EmuColors.SurfaceHigh,
    surfaceContainerHighest = EmuColors.SurfaceHigh,
    outline = EmuColors.Outline,
    outlineVariant = EmuColors.Outline,
    error = EmuColors.Error,
)

private val typography = Typography().let { base ->
    base.copy(
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 20.sp),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        labelSmall = base.labelSmall.copy(letterSpacing = 0.4.sp),
    )
}

val MonoStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp)

@Composable
fun EmuFleetTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = colorScheme,
        typography = typography,
        shapes = Shapes(
            small = RoundedCornerShape(8.dp),
            medium = RoundedCornerShape(12.dp),
            large = RoundedCornerShape(16.dp),
        ),
        content = content,
    )
}
