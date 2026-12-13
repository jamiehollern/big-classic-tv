package dev.iptiv.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.graphics.Brush
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import dev.iptiv.ui.theme.IptivBrushes
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import dev.iptiv.ui.theme.IptivColors

/**
 * The one focusable surface used for every list row, tab and button, so focus looks
 * the same everywhere: an amber plate with dark content. [selected] marks the row
 * that is current but not focused.
 */
@Composable
fun FocusPlate(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    corner: Dp = 8.dp,
    focusedScale: Float = 1f,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(corner)
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier,
        shape = ClickableSurfaceDefaults.shape(shape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = focusedScale, pressedScale = focusedScale * 0.98f),
        // What is selected but not focused wears the brand gradient as an outline.
        border = ClickableSurfaceDefaults.border(
            border = if (selected) Border(BorderStroke(1.5.dp, IptivBrushes.Brand), shape = shape) else Border.None,
            focusedBorder = Border.None,
            pressedBorder = Border.None,
        ),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) IptivColors.PanelRaised else Color.Transparent,
            contentColor = if (selected) IptivColors.Text else IptivColors.TextDim,
            focusedContainerColor = IptivColors.Focus,
            focusedContentColor = IptivColors.OnFocus,
            pressedContainerColor = IptivColors.Focus,
            pressedContentColor = IptivColors.OnFocus,
        ),
    ) { content() }
}

@Composable
fun PillButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(50)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.04f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = IptivColors.PanelRaised,
            contentColor = IptivColors.Text,
            focusedContainerColor = IptivColors.Focus,
            focusedContentColor = IptivColors.OnFocus,
        ),
    ) {
        Box(Modifier.height(44.dp), contentAlignment = Alignment.Center) {
            Text(
                text,
                modifier = Modifier.padding(horizontal = 22.dp),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Channel logo on a dark tile; shows nothing when there is no logo or it fails to load. */
@Composable
fun ChannelLogo(url: String?, modifier: Modifier = Modifier) {
    Box(
        modifier.clip(RoundedCornerShape(6.dp)).background(IptivColors.Panel),
        contentAlignment = Alignment.Center,
    ) {
        if (url != null) {
            AsyncImage(
                model = url,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth(0.82f).fillMaxHeight(0.82f),
            )
        }
    }
}

/** A thin progress bar; [fraction] is 0..1. */
@Composable
fun ProgressLine(fraction: Float, modifier: Modifier = Modifier, brush: Brush = IptivBrushes.Brand) {
    Box(modifier.height(5.dp).clip(RoundedCornerShape(3.dp)).background(Color.White.copy(alpha = 0.18f))) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).clip(RoundedCornerShape(3.dp)).background(brush))
    }
}

/** A small filled label: ON NOW, CATCH-UP, LIVE. */
@Composable
fun Badge(text: String, color: Color, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.background(color, RoundedCornerShape(4.dp)).padding(horizontal = 7.dp, vertical = 2.dp),
        color = IptivColors.BackgroundDeep, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Black,
    )
}

@Composable
fun Dot(color: Color, modifier: Modifier = Modifier) {
    Box(modifier.size(8.dp).clip(RoundedCornerShape(50)).background(color))
}
