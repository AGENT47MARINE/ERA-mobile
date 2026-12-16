package app.era.android

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Mono sunset, ERA's locked look (docs/DESIGN-SYSTEM.md): black and white, one sunset gradient for what matters most,
 * square boxes only, Bungee and Audiowide lettering, light and dark.
 */
@Immutable
data class EraColors(
    val bg: Color, val fg: Color, val muted: Color, val card: Color, val line: Color, val soft: Color,
    val pink: Color = Color(0xFFFF7A9C), val error: Color, val bar: Color, val grid: Color, val dark: Boolean,
)

object Era {
    val Peach = Color(0xFFFFB38A)
    val Pink = Color(0xFFFF7A9C)
    val Lilac = Color(0xFFC58BFF)
    val Cyan = Color(0xFF6EE7FF)
    val sunsetColors = listOf(Peach, Pink, Lilac)
    val sunset: Brush get() = Brush.horizontalGradient(sunsetColors)
    val sunsetDown: Brush get() = Brush.verticalGradient(sunsetColors)

    val Light = EraColors(bg = Color(0xFFFFFFFF), fg = Color(0xFF0E0E0E), muted = Color(0xFF6B6B6B), card = Color(0xFFFFFFFF),
        line = Color(0xFF0E0E0E), soft = Color(0xFFF3F3F3), error = Color(0xFFD6002A), bar = Color(0xFF0E0E0E), grid = Color(0xFF0E0E0E), dark = false)
    val Dark = EraColors(bg = Color(0xFF0B0B0D), fg = Color(0xFFF4F4F4), muted = Color(0xFF8D8D96), card = Color(0xFF121215),
        line = Color(0xFF3A3A42), soft = Color(0xFF18181C), error = Color(0xFFFF5A6E), bar = Color(0xFF000000), grid = Color(0xFFFFFFFF), dark = true)

    val Bungee = FontFamily(Font(R.font.bungee))
    val BungeeOutline = FontFamily(Font(R.font.bungee_outline))
    val Audiowide = FontFamily(Font(R.font.audiowide))

    val colors: EraColors @Composable get() = LocalEra.current
}

val LocalEra = staticCompositionLocalOf { Era.Light }

/** Light, dark, or the phone's setting (You → Appearance). Kept in plain preferences: it is not personal data. */
object Appearance {
    const val SYSTEM = "system"; const val LIGHT = "light"; const val DARK = "dark"
    var mode by mutableStateOf<String?>(null)
    fun load(c: Context): String = mode ?: (c.getSharedPreferences("era_ui", Context.MODE_PRIVATE).getString("mode", SYSTEM) ?: SYSTEM).also { mode = it }
    fun set(c: Context, m: String) { c.getSharedPreferences("era_ui", Context.MODE_PRIVATE).edit().putString("mode", m).apply(); mode = m }
}

@Composable
fun EraTheme(context: Context, content: @Composable () -> Unit) {
    val m = Appearance.mode ?: Appearance.load(context)
    val dark = when (m) { Appearance.DARK -> true; Appearance.LIGHT -> false; else -> isSystemInDarkTheme() }
    val c = if (dark) Era.Dark else Era.Light
    val scheme = if (dark) darkColorScheme(
        primary = c.fg, onPrimary = c.bg, primaryContainer = c.soft, onPrimaryContainer = c.fg,
        secondary = Era.Pink, onSecondary = Color(0xFF0E0E0E), secondaryContainer = Color(0xFF3A1A26), onSecondaryContainer = c.fg,
        tertiary = Era.Lilac, onTertiary = Color(0xFF0E0E0E), tertiaryContainer = Color(0xFF2A1F3D), onTertiaryContainer = c.fg,
        background = c.bg, onBackground = c.fg, surface = c.card, onSurface = c.fg, surfaceVariant = c.soft, onSurfaceVariant = c.muted,
        surfaceContainerLowest = c.bg, surfaceContainerLow = c.card, surfaceContainer = c.card, surfaceContainerHigh = c.card, surfaceContainerHighest = c.soft,
        outline = c.line, outlineVariant = Color(0xFF26262C), error = c.error, onError = Color.Black, errorContainer = Color(0xFF3D0D16), onErrorContainer = c.fg,
        inverseSurface = c.fg, inverseOnSurface = c.bg, inversePrimary = Era.Pink,
    ) else lightColorScheme(
        primary = c.fg, onPrimary = c.bg, primaryContainer = c.soft, onPrimaryContainer = c.fg,
        secondary = Era.Pink, onSecondary = Color(0xFF0E0E0E), secondaryContainer = Color(0xFFFFE3EA), onSecondaryContainer = c.fg,
        tertiary = Era.Lilac, onTertiary = Color(0xFF0E0E0E), tertiaryContainer = Color(0xFFF1E6FF), onTertiaryContainer = c.fg,
        background = c.bg, onBackground = c.fg, surface = c.card, onSurface = c.fg, surfaceVariant = c.soft, onSurfaceVariant = c.muted,
        surfaceContainerLowest = c.bg, surfaceContainerLow = c.card, surfaceContainer = c.card, surfaceContainerHigh = c.card, surfaceContainerHighest = c.soft,
        outline = c.line, outlineVariant = Color(0xFFDADADA), error = c.error, onError = Color.White, errorContainer = Color(0xFFFFE0E5), onErrorContainer = c.fg,
        inverseSurface = c.fg, inverseOnSurface = c.bg, inversePrimary = Era.Pink,
    )
    val base = Typography()
    fun TextStyle.bungee(size: Int) = copy(fontFamily = Era.Bungee, fontWeight = FontWeight.Normal, fontSize = size.sp, lineHeight = (size * 1.1).sp, letterSpacing = 0.sp)
    fun TextStyle.audio(size: Int, track: Double = 0.06) = copy(fontFamily = Era.Audiowide, fontWeight = FontWeight.Normal, fontSize = size.sp, letterSpacing = (size * track).sp)
    val type = base.copy(
        displayLarge = base.displayLarge.bungee(44), displayMedium = base.displayMedium.bungee(38), displaySmall = base.displaySmall.bungee(32),
        headlineLarge = base.headlineLarge.bungee(30), headlineMedium = base.headlineMedium.bungee(26), headlineSmall = base.headlineSmall.bungee(22),
        titleLarge = base.titleLarge.bungee(20),
        titleMedium = base.titleMedium.audio(14),
        titleSmall = base.titleSmall.copy(fontWeight = FontWeight.Bold),
        labelLarge = base.labelLarge.audio(11, 0.03), labelMedium = base.labelMedium.audio(11), labelSmall = base.labelSmall.audio(10),
    )
    val square = CutCornerShape(0.dp)
    val shapes = Shapes(extraSmall = square, small = square, medium = square, large = CutCornerShape(topEnd = 16.dp), extraLarge = CutCornerShape(topEnd = 20.dp))
    CompositionLocalProvider(LocalEra provides c) {
        MaterialTheme(colorScheme = scheme, typography = type, shapes = shapes, content = content)
    }
}
