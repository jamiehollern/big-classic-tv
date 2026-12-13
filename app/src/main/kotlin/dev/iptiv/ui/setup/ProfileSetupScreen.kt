package dev.iptiv.ui.setup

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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.iptiv.ui.theme.IptivColors

@Composable
fun ProfileSetupScreen(vm: ProfileSetupViewModel = viewModel()) {
    val focus = LocalFocusManager.current
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.requestFocus() }

    Box(Modifier.fillMaxSize().background(IptivColors.Background), contentAlignment = Alignment.Center) {
        Column(Modifier.width(520.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Connect your TV provider", style = MaterialTheme.typography.headlineMedium, color = IptivColors.Text)
            Text(
                "Your details are stored encrypted on this device only.",
                style = MaterialTheme.typography.bodyMedium,
                color = IptivColors.TextDim,
            )
            Field("Name (optional)", vm.name, { vm.name = it }, Modifier.focusRequester(first))
            Field("Server address", vm.host, { vm.host = it }, keyboardType = KeyboardType.Uri)
            Field("Username", vm.username, { vm.username = it })
            Field(
                "Password", vm.password, { vm.password = it },
                keyboardType = KeyboardType.Password,
                visual = PasswordVisualTransformation(),
                imeAction = ImeAction.Done,
                onDone = { focus.moveFocus(FocusDirection.Down) },
            )
            Button(onClick = vm::connect, enabled = !vm.busy) {
                Text(if (vm.busy) "Connecting…" else "Connect")
            }
            vm.error?.let { Text(it, color = IptivColors.Bad, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Text,
    visual: VisualTransformation = VisualTransformation.None,
    imeAction: ImeAction = ImeAction.Next,
    onDone: (() -> Unit)? = null,
) {
    val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = IptivColors.TextDim)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = TextStyle(color = IptivColors.Text, fontSize = 18.sp),
            cursorBrush = SolidColor(IptivColors.Accent),
            visualTransformation = visual,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = keyboardType,
                imeAction = imeAction,
            ),
            keyboardActions = KeyboardActions(
                onNext = { focus.moveFocus(FocusDirection.Down) },
                onDone = { onDone?.invoke() },
            ),
            modifier = modifier
                .fillMaxWidth()
                .onFocusChanged { focused = it.isFocused }
                .background(IptivColors.Panel, RoundedCornerShape(8.dp))
                .border(2.dp, if (focused) IptivColors.Accent else Color.Transparent, RoundedCornerShape(8.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
        )
    }
}
