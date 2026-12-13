package dev.iptiv.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme

object IptivColors {
    /** Deep indigo, not grey: the base everything else glows against. */
    val Background = Color(0xFF0B0A22)
    val BackgroundDeep = Color(0xFF05040F)
    val Panel = Color(0xFF18173C)
    val PanelRaised = Color(0xFF27245E)
    /** The part of an on-air programme that has already been broadcast. */
    val PanelElapsed = Color(0xFF3A3590)
    val Line = Color(0xFF35327A)
    /** Amber, the brand colour: focus, ratings, favourites. */
    val Accent = Color(0xFFFFB020)
    /** Hot pink: anything live or happening now (the now-line, ON NOW, progress). */
    val Hot = Color(0xFFFF3D7F)
    /** Cyan: things you can go back to (catch-up, resume). */
    val Cool = Color(0xFF35D0FF)
    val Violet = Color(0xFF7A4DFF)
    /** Focus is always an amber plate with dark text, so it is never ambiguous. */
    val Focus = Color(0xFFFFC53D)
    val OnFocus = Color(0xFF1B1300)
    val Text = Color(0xFFF4F3FF)
    val TextDim = Color(0xFFA9A6CF)
    val TextFaint = Color(0xFF6B6896)
    /** Red: a recording being made or planned. */
    val Rec = Color(0xFFFF3B30)
    val Good = Color(0xFF4CE0A0)
    val Bad = Color(0xFFFF6B6B)
}

object IptivBrushes {
    /** Amber into pink: the wordmark, progress bars and the outline of whatever is selected. */
    val Brand = Brush.horizontalGradient(listOf(IptivColors.Accent, IptivColors.Hot))
    val Scrim = Brush.verticalGradient(listOf(Color.Transparent, Color(0xE60B0A22), Color(0xF505040F)))
}

/** The backdrop behind every Home tab: indigo fading to black, with two soft pools of colour. */
fun DrawScope.drawBackdrop() {
    drawRect(Brush.verticalGradient(listOf(IptivColors.Background, IptivColors.BackgroundDeep)))
    drawRect(
        Brush.radialGradient(
            listOf(IptivColors.Violet.copy(alpha = 0.30f), Color.Transparent),
            center = Offset(size.width * 0.12f, 0f), radius = size.width * 0.55f,
        ),
    )
    drawRect(
        Brush.radialGradient(
            listOf(IptivColors.Hot.copy(alpha = 0.13f), Color.Transparent),
            center = Offset(size.width, size.height), radius = size.width * 0.5f,
        ),
    )
}

private val Scheme = darkColorScheme(
    primary = IptivColors.Accent,
    onPrimary = IptivColors.OnFocus,
    background = IptivColors.Background,
    onBackground = IptivColors.Text,
    surface = IptivColors.Panel,
    onSurface = IptivColors.Text,
    surfaceVariant = IptivColors.PanelRaised,
    onSurfaceVariant = IptivColors.TextDim,
    error = IptivColors.Bad,
)

@Composable
fun IptivTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, content = content)
}
