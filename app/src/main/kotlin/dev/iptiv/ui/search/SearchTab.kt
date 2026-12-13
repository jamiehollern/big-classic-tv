package dev.iptiv.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.iptiv.ui.common.ChannelLogo
import dev.iptiv.ui.common.FocusPlate
import dev.iptiv.ui.common.Formats
import dev.iptiv.ui.home.HomeDimens
import dev.iptiv.ui.theme.IptivColors
import dev.iptiv.ui.vod.DetailTarget
import dev.iptiv.ui.vod.PosterCard

/** One box that searches channels, what's on, movies and series together. */
@Composable
fun SearchTab(
    contentFocus: FocusRequester,
    onWatch: () -> Unit,
    onOpen: (DetailTarget) -> Unit,
    vm: SearchViewModel = viewModel(),
) {
    val query by vm.query.collectAsStateWithLifecycle()
    val results by vm.results.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    var fieldFocused by remember { mutableStateOf(false) }
    val now = System.currentTimeMillis() / 1000

    LazyColumn(
        // Everything stays left of the live preview.
        Modifier.fillMaxSize().padding(end = HomeDimens.PreviewWidth + 24.dp),
        contentPadding = PaddingValues(bottom = 40.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item(key = "field") {
            Box(
                Modifier.padding(bottom = 14.dp).fillMaxWidth()
                    .background(IptivColors.Panel, RoundedCornerShape(10.dp))
                    .border(
                        2.dp, if (fieldFocused) IptivColors.Focus else IptivColors.Line, RoundedCornerShape(10.dp),
                    )
                    .padding(horizontal = 18.dp, vertical = 14.dp),
            ) {
                if (query.isEmpty()) {
                    Text(
                        "Search channels, programmes, movies and series",
                        color = IptivColors.TextFaint, style = MaterialTheme.typography.titleMedium,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = { vm.query.value = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.titleMedium.copy(color = IptivColors.Text),
                    cursorBrush = SolidColor(IptivColors.Accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focus.moveFocus(FocusDirection.Down) }),
                    modifier = Modifier.fillMaxWidth().focusRequester(contentFocus)
                        .onFocusChanged { fieldFocused = it.isFocused },
                )
            }
        }
        if (results.query.length >= 2 && results.isEmpty) {
            item(key = "none") {
                Text(
                    "Nothing found for “${results.query}”", Modifier.padding(top = 20.dp),
                    color = IptivColors.TextFaint, style = MaterialTheme.typography.titleMedium,
                )
            }
        }
        if (results.channels.isNotEmpty()) {
            item(key = "h-channels") { Header("Channels") }
            items(results.channels, key = { "c${it.streamId}" }) { channel ->
                ResultRow(
                    logo = channel.logo, title = channel.name, trailing = (channel.sortIndex + 1).toString(),
                    onClick = {
                        vm.watch(channel)
                        onWatch()
                    },
                )
            }
        }
        if (results.programmes.isNotEmpty()) {
            item(key = "h-programmes") { Header("On TV") }
            items(results.programmes, key = { "p${it.streamId}-${it.startUtc}" }) { hit ->
                val onNow = hit.startUtc <= now && hit.endUtc > now
                ResultRow(
                    logo = null, title = hit.title,
                    trailing = hit.channelName + "  ·  " +
                        if (onNow) "On now" else "${Formats.day(hit.startUtc)} ${Formats.time(hit.startUtc)}",
                    onClick = { vm.watch(hit, onWatch) },
                )
            }
        }
        if (results.movies.isNotEmpty()) {
            item(key = "h-movies") { Header("Movies") }
            item(key = "movies") {
                PosterRow(results.movies) { onOpen(DetailTarget.Movie(it)) }
            }
        }
        if (results.series.isNotEmpty()) {
            item(key = "h-series") { Header("Series") }
            item(key = "series") {
                PosterRow(results.series) { onOpen(DetailTarget.Series(it)) }
            }
        }
    }
}

@Composable
private fun Header(text: String) {
    Text(
        text.uppercase(), Modifier.padding(top = 14.dp, bottom = 6.dp, start = 4.dp),
        color = IptivColors.Accent, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
    )
}

@Composable
private fun ResultRow(logo: String?, title: String, trailing: String, onClick: () -> Unit) {
    FocusPlate(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (logo != null) ChannelLogo(logo, Modifier.size(width = 46.dp, height = 28.dp))
            Text(
                title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(trailing, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
        }
    }
}

@Composable
private fun PosterRow(posters: List<dev.iptiv.ui.vod.Poster>, onOpen: (Long) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(horizontal = 2.dp)) {
        items(posters, key = { it.id }) { poster ->
            PosterCard(poster, Modifier.width(132.dp)) { onOpen(poster.id) }
        }
    }
}
