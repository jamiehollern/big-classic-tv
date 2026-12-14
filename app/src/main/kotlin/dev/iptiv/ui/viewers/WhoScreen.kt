package dev.iptiv.ui.viewers

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.iptiv.data.profile.PinResult
import dev.iptiv.data.profile.Viewer
import dev.iptiv.data.profile.ViewerRepository
import dev.iptiv.ui.common.FocusPlate
import dev.iptiv.ui.common.PillButton
import dev.iptiv.ui.theme.IptivColors
import dev.iptiv.ui.theme.drawBackdrop
import kotlinx.coroutines.launch

/**
 * "Who's watching?": shown at start when the viewer to start as has a PIN, and from
 * Settings to switch. Nothing plays behind it.
 *
 * @param enter switches to a viewer; the PIN is null for one that has none.
 * @param onCancel Back from the list, when there is a viewer to go back to.
 */
@Composable
fun WhoScreen(
    viewers: List<Viewer>,
    current: Viewer?,
    enter: suspend (Viewer, String?) -> PinResult,
    onCancel: (() -> Unit)?,
) {
    var asking by remember { mutableStateOf<Viewer?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val listFocus = remember { FocusRequester() }
    BackHandler(asking != null || onCancel != null) {
        if (asking != null) {
            asking = null
            error = null
        } else onCancel?.invoke()
    }
    LaunchedEffect(asking == null, viewers.isEmpty()) {
        if (asking == null) runCatching { listFocus.requestFocus() }
    }

    Box(Modifier.fillMaxSize().drawBehind { drawBackdrop() }, contentAlignment = Alignment.Center) {
        val who = asking
        if (who != null) {
            PinPad("PIN for ${who.name}", "Back to choose somebody else", error) { pin ->
                scope.launch {
                    error = when (enter(who, pin)) {
                        PinResult.OK -> null
                        PinResult.WRONG -> "That is not the PIN. Try again."
                        PinResult.WAIT -> "Too many wrong tries. Wait a minute, then try again."
                    }
                }
            }
        } else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(28.dp)) {
            Text(
                "Who's watching?", color = IptivColors.Text,
                style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold,
            )
            val focusOn = viewers.firstOrNull { it.id == current?.id } ?: viewers.firstOrNull()
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                for (viewer in viewers) {
                    FocusPlate(
                        onClick = { if (viewer.hasPin) asking = viewer else scope.launch { enter(viewer, null) } },
                        selected = viewer.id == current?.id,
                        corner = 14.dp,
                        focusedScale = 1.05f,
                        modifier = if (viewer === focusOn) Modifier.focusRequester(listFocus) else Modifier,
                    ) {
                        Column(
                            Modifier.width(190.dp).padding(horizontal = 14.dp, vertical = 26.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                viewer.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, textAlign = TextAlign.Center,
                            )
                            Text(
                                when {
                                    viewer.hasPin -> "PIN"
                                    viewer.limited -> "Limited"
                                    else -> " "
                                },
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * A number pad for the remote: move with the arrows, OK on a digit. Number keys work too.
 * [onEntered] gets the PIN as soon as it is complete, and the pad empties for another go.
 */
@Composable
fun PinPad(title: String, message: String?, error: String?, modifier: Modifier = Modifier, onEntered: (String) -> Unit) {
    var digits by remember { mutableStateOf("") }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }

    fun press(digit: Char) {
        val next = digits + digit
        if (next.length >= ViewerRepository.PIN_LENGTH) {
            digits = ""
            onEntered(next)
        } else digits = next
    }

    Column(
        modifier.onPreviewKeyEvent { event ->
            val key = event.nativeKeyEvent
            val digit = when (key.keyCode) {
                in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> '0' + (key.keyCode - KeyEvent.KEYCODE_0)
                in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> '0' + (key.keyCode - KeyEvent.KEYCODE_NUMPAD_0)
                KeyEvent.KEYCODE_DEL -> '<'
                else -> return@onPreviewKeyEvent false
            }
            if (key.action == KeyEvent.ACTION_DOWN) {
                if (digit == '<') digits = digits.dropLast(1) else press(digit)
            }
            true
        },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, color = IptivColors.Text, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Text(
            error ?: message ?: " ", color = if (error != null) IptivColors.Bad else IptivColors.TextDim,
            style = MaterialTheme.typography.bodyLarge,
        )
        Row(Modifier.padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            repeat(ViewerRepository.PIN_LENGTH) { i ->
                Box(
                    Modifier.size(18.dp)
                        .then(
                            if (i < digits.length) Modifier.background(IptivColors.Focus, CircleShape)
                            else Modifier.border(2.dp, IptivColors.TextFaint, CircleShape),
                        ),
                )
            }
        }
        for (row in listOf("123", "456", "789", " 0<")) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (c in row) {
                    if (c == ' ') Box(Modifier.size(width = 76.dp, height = 58.dp))
                    else FocusPlate(
                        onClick = { if (c == '<') digits = digits.dropLast(1) else press(c) },
                        modifier = if (c == '1') Modifier.focusRequester(first) else Modifier,
                    ) {
                        Box(Modifier.size(width = 76.dp, height = 58.dp), contentAlignment = Alignment.Center) {
                            Text(
                                if (c == '<') "⌫" else c.toString(),
                                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Asks for a new PIN twice, and gives it to [onDone] when both are the same. */
@Composable
fun NewPin(name: String, modifier: Modifier = Modifier, onDone: (String) -> Unit) {
    var first by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val once = first
    key(once) {
        PinPad(
            if (once == null) "Choose a PIN for $name" else "Enter it again",
            if (once == null) "${ViewerRepository.PIN_LENGTH} digits. There is no way to recover it, so pick one you will remember." else null,
            error, modifier,
        ) { pin ->
            when (once) {
                null -> {
                    error = null
                    first = pin
                }
                pin -> onDone(pin)
                else -> {
                    error = "Those were not the same. Start again."
                    first = null
                }
            }
        }
    }
}

/** One line of text, for a viewer's name. OK on the field opens the keyboard. */
@Composable
fun NamePrompt(title: String, initial: String, modifier: Modifier = Modifier, onDone: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    var focused by remember { mutableStateOf(false) }
    val field = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { field.requestFocus() } }
    Column(modifier.width(460.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(title, color = IptivColors.Text, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        BasicTextField(
            value = text,
            onValueChange = { text = it.take(MAX_NAME) },
            singleLine = true,
            textStyle = TextStyle(color = IptivColors.Text, fontSize = 20.sp),
            cursorBrush = SolidColor(IptivColors.Accent),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (text.isNotBlank()) onDone(text) }),
            modifier = Modifier.fillMaxWidth().focusRequester(field)
                .onFocusChanged { focused = it.isFocused }
                .background(IptivColors.Panel, RoundedCornerShape(8.dp))
                .border(2.dp, if (focused) IptivColors.Accent else Color.Transparent, RoundedCornerShape(8.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
        )
        PillButton("Save", { if (text.isNotBlank()) onDone(text) })
    }
}

private const val MAX_NAME = 18
