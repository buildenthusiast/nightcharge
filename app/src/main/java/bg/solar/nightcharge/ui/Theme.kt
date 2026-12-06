package bg.solar.nightcharge.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * BE стил (общ за приложенията на Build Enthusiast): графитен фон и тъмни карти,
 * злато само за знака BE, а акцентът на BE Solar е слънчево оранжево.
 */
val Ink = Color(0xFF0E0F12)
val CardBg = Color(0xFF17191E)
val CardHi = Color(0xFF1F2228)
val Line = Color(0xFF2C2F36)
val Muted = Color(0xFFA3A6AD)
val Text0 = Color(0xFFF2F2F3)
val Accent = Color(0xFFFF9F1C)
val AccentBg = Color(0xFF2A1C0A)
val Brand = Color(0xFFF5B323)

private val colors = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF2B1700),
    primaryContainer = AccentBg,
    onPrimaryContainer = Color(0xFFFFDDB8),
    secondary = Accent,
    onSecondary = Color(0xFF2B1700),
    secondaryContainer = CardHi,
    onSecondaryContainer = Text0,
    background = Ink,
    onBackground = Text0,
    surface = Ink,
    onSurface = Text0,
    surfaceVariant = CardBg,
    onSurfaceVariant = Muted,
    surfaceContainerLowest = Ink,
    surfaceContainerLow = CardBg,
    surfaceContainer = CardBg,
    surfaceContainerHigh = CardBg,
    surfaceContainerHighest = CardHi,
    outline = Line,
    outlineVariant = Line,
    error = Color(0xFFFF6B6B),
)

private val shapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun BeTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, shapes = shapes, content = content)
}

@Composable
fun BrandHeader() {
    Row(Modifier.padding(start = 20.dp, top = 12.dp, end = 20.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("BE ", color = Brand, fontSize = 15.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
        Text("SOLAR", color = Accent, fontSize = 15.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
    }
}
