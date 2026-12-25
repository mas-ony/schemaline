package app.schemaline.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/*
 * The paper that reports were once printed on: white and pale green bars, the green of the press, and an amber pencil
 * for what the reader marks.
 */

private val Light = lightColorScheme(
    primary = Color(0xFF1C5B45), onPrimary = Color.White, primaryContainer = Color(0xFFCDE8D9), onPrimaryContainer = Color(0xFF08291C), inversePrimary = Color(0xFF8FD4B2),
    secondary = Color(0xFF465A51), onSecondary = Color.White, secondaryContainer = Color(0xFFDDEBE2), onSecondaryContainer = Color(0xFF13211A),
    tertiary = Color(0xFF855600), onTertiary = Color.White, tertiaryContainer = Color(0xFFFFE2AE), onTertiaryContainer = Color(0xFF2B1A00),
    background = Color(0xFFFCFDFA), onBackground = Color(0xFF17211C), surface = Color(0xFFFCFDFA), onSurface = Color(0xFF17211C),
    surfaceVariant = Color(0xFFE6EEE8), onSurfaceVariant = Color(0xFF53615A), surfaceTint = Color(0xFF1C5B45),
    error = Color(0xFFB3261E), onError = Color.White, errorContainer = Color(0xFFF9DEDC), onErrorContainer = Color(0xFF5C1512),
    outline = Color(0xFF75837B), outlineVariant = Color(0xFFD2DDD5),
    surfaceBright = Color(0xFFFCFDFA), surfaceDim = Color(0xFFDCE4DE), surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF6FAF5),
    surfaceContainer = Color(0xFFF1F6F1), surfaceContainerHigh = Color(0xFFEBF2EC), surfaceContainerHighest = Color(0xFFE5EDE7),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF8FD4B2), onPrimary = Color(0xFF06301F), primaryContainer = Color(0xFF1F4A38), onPrimaryContainer = Color(0xFFCDE8D9), inversePrimary = Color(0xFF1C5B45),
    secondary = Color(0xFFB4C9BE), onSecondary = Color(0xFF1F322A), secondaryContainer = Color(0xFF2B3B33), onSecondaryContainer = Color(0xFFD5E6DC),
    tertiary = Color(0xFFF2BE5C), onTertiary = Color(0xFF3E2800), tertiaryContainer = Color(0xFF553A06), onTertiaryContainer = Color(0xFFFFE2AE),
    background = Color(0xFF101613), onBackground = Color(0xFFE4ECE6), surface = Color(0xFF101613), onSurface = Color(0xFFE4ECE6),
    surfaceVariant = Color(0xFF26302B), onSurfaceVariant = Color(0xFFA6B4AC), surfaceTint = Color(0xFF8FD4B2),
    error = Color(0xFFF2B8B5), onError = Color(0xFF601410), errorContainer = Color(0xFF5E1B17), onErrorContainer = Color(0xFFF9DEDC),
    outline = Color(0xFF78877F), outlineVariant = Color(0xFF323E38),
    surfaceBright = Color(0xFF29332E), surfaceDim = Color(0xFF101613), surfaceContainerLowest = Color(0xFF0B100D), surfaceContainerLow = Color(0xFF151C18),
    surfaceContainer = Color(0xFF19211D), surfaceContainerHigh = Color(0xFF202A25), surfaceContainerHighest = Color(0xFF29342E),
)

/** The colours that Material has no name for. */
@Immutable
class Inks(
    val bar: Color, val marked: Color, val keyword: Color, val function: Color, val text: Color, val number: Color, val comment: Color, val variable: Color,
    /** For charts, in this order. Neighbours stay apart for colour-blind people, too; checked for both themes. */
    val series: List<Color>,
)

private fun colors(vararg hex: Long) = hex.map { Color(0xFF000000 or it) }

private val LightInks = Inks(
    bar = Color(0xFFEDF6EF), marked = Color(0xFFFFE9C2), keyword = Color(0xFF0B6848), function = Color(0xFF1F5FA8), text = Color(0xFFA3341C), number = Color(0xFF7A4B00), comment = Color(0xFF66736C), variable = Color(0xFF5A3FA8),
    series = colors(0x008A17, 0x6A4CE2, 0xEC4647, 0x257DE0, 0xF47230, 0x00B894, 0xF2A600, 0xEE7FAC),
)
private val DarkInks = Inks(
    bar = Color(0xFF17211B), marked = Color(0xFF4A3508), keyword = Color(0xFF7FD6AE), function = Color(0xFF8FC1F5), text = Color(0xFFF0A48C), number = Color(0xFFE6BE6C), comment = Color(0xFF8E9B93), variable = Color(0xFFBDA8FF),
    series = colors(0x0AAC23, 0x9887EF, 0xEB6263, 0x338CED, 0xE76624, 0x00A888, 0xD28E05, 0xE24D8B),
)

val LocalInks = staticCompositionLocalOf { LightInks }

/** What a group of servers can be marked with. */
val GROUP_COLORS = colors(0x1C5B45, 0x257DE0, 0x6A4CE2, 0xC2410C, 0xB3261E, 0xD28E05, 0x53615A)

@Composable
fun SchemalineTheme(dark: Boolean, content: @Composable () -> Unit) = CompositionLocalProvider(LocalInks provides if (dark) DarkInks else LightInks) {
    MaterialTheme(if (dark) Dark else Light, content = content)
}
