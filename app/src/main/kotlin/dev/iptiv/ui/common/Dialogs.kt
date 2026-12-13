package dev.iptiv.ui.common

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.iptiv.ui.theme.IptivBrushes
import dev.iptiv.ui.theme.IptivColors

/** One choice in a [Choices] dialog. Picking it closes the dialog, then runs [onPick]. */
class Option(val label: String, val onPick: () -> Unit)

/**
 * A question with a short list of answers.
 *
 * @param text may change while the dialog is open (a countdown, say); it is read on every frame it changes.
 * @param onDismiss Back was pressed.
 */
class Choices(
    val title: String,
    val text: () -> String?,
    val options: List<Option>,
    val onDismiss: () -> Unit = {},
)

/**
 * The one place dialogs are shown, above the player and Home alike. Whichever screen is up
 * registers [refocus], so focus has somewhere to go back to when a dialog closes.
 */
@Stable
class DialogHost {
    var current by mutableStateOf<Choices?>(null)
        private set
    var refocus: () -> Unit = {}

    fun show(choices: Choices) {
        current = choices
    }

    /** Closes [choices] if it is the dialog showing; with no argument, whatever is showing. */
    fun close(choices: Choices? = current) {
        if (current === choices) current = null
    }

    /** A one-line message with nothing to choose. */
    fun tell(title: String, text: String) = show(Choices(title, { text }, listOf(Option("OK") {})))
}

val LocalDialogs = staticCompositionLocalOf { DialogHost() }

/** Draws the dialog in [host], if any, and hands focus back when it goes. */
@Composable
fun DialogLayer(host: DialogHost) {
    val choices = host.current
    var wasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(choices == null) {
        if (choices != null) wasOpen = true
        else if (wasOpen) {
            wasOpen = false
            // The buttons that had focus are gone only after this frame.
            withFrameNanos { }
            runCatching { host.refocus() }
        }
    }
    if (choices == null) return

    val focus = remember(choices) { List(choices.options.size) { FocusRequester() } }
    var index by remember(choices) { mutableStateOf(0) }
    LaunchedEffect(choices) { runCatching { focus.firstOrNull()?.requestFocus() } }
    BackHandler {
        host.close(choices)
        choices.onDismiss()
    }

    Box(
        Modifier.fillMaxSize().background(Color(0xCC05040F))
            // Focus must not wander off into the screen underneath, so the dialog moves it itself.
            .onPreviewKeyEvent { event ->
                val key = event.nativeKeyEvent
                when (key.keyCode) {
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
                    KeyEvent.KEYCODE_BACK -> false
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (key.action == KeyEvent.ACTION_DOWN) {
                            val step = if (key.keyCode == KeyEvent.KEYCODE_DPAD_UP) -1 else 1
                            index = (index + step).coerceIn(0, choices.options.lastIndex)
                            runCatching { focus[index].requestFocus() }
                        }
                        true
                    }
                    else -> true
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.width(560.dp)
                .background(IptivColors.Panel, RoundedCornerShape(16.dp))
                .border(1.5.dp, IptivBrushes.Brand, RoundedCornerShape(16.dp))
                .padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                choices.title, color = IptivColors.Text, style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            choices.text()?.let {
                Text(it, Modifier.padding(bottom = 12.dp), color = IptivColors.TextDim, style = MaterialTheme.typography.bodyLarge)
            }
            choices.options.forEachIndexed { i, option ->
                FocusPlate(
                    onClick = {
                        host.close(choices)
                        option.onPick()
                    },
                    selected = i == index,
                    modifier = Modifier.fillMaxWidth().focusRequester(focus[i]),
                ) {
                    Text(
                        option.label, Modifier.padding(horizontal = 16.dp, vertical = 11.dp),
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
