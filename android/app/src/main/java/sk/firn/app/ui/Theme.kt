package sk.firn.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

private val Light = lightColorScheme(
    primary = Color(0xFF0B5C74), secondary = Color(0xFF0B5C74), onPrimary = Color.White, background = Color(0xFFEEF3F4), onBackground = Color(0xFF12262E),
    surface = Color(0xFFEEF3F4), onSurface = Color(0xFF12262E), onSurfaceVariant = Color(0xFF53676F),
    surfaceContainer = Color.White, secondaryContainer = Color(0xFFD3E6EC), onSecondaryContainer = Color(0xFF12262E),
    outlineVariant = Color(0xFFCFDADD), error = Color(0xFFA3262A),
)
private val Dark = darkColorScheme(
    primary = Color(0xFF7CC8DE), secondary = Color(0xFF7CC8DE), onPrimary = Color(0xFF0C181D), background = Color(0xFF0C181D), onBackground = Color(0xFFE6EFF1),
    surface = Color(0xFF0C181D), onSurface = Color(0xFFE6EFF1), onSurfaceVariant = Color(0xFF9DB2B9),
    surfaceContainer = Color(0xFF14252C), secondaryContainer = Color(0xFF24424E), onSecondaryContainer = Color(0xFFE6EFF1),
    outlineVariant = Color(0xFF2A4049), error = Color(0xFFFF9A94),
)

/** Farby stavov. Vždy ich sprevádza text, farba nikdy nie je jediná informácia. */
@Immutable data class StatusColors(val open: Color, val closed: Color, val warning: Color, val lift: Color)

val LocalStatus = staticCompositionLocalOf { StatusColors(Color.Green, Color.Red, Color.Yellow, Color.Gray) }

@Composable
fun FirnTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val status = if (dark) {
        StatusColors(Color(0xFF6FD39B), Color(0xFFFF9A94), Color(0xFFFFBF80), Color(0xFF9DB2B9))
    } else {
        StatusColors(Color(0xFF116B3D), Color(0xFFA3262A), Color(0xFF8A4300), Color(0xFF53676F))
    }
    CompositionLocalProvider(LocalStatus provides status) {
        MaterialTheme(colorScheme = if (dark) Dark else Light, content = content)
    }
}
