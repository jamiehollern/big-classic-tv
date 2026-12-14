package dev.iptiv.ui.guide

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.iptiv.data.catalogue.Lineup
import dev.iptiv.ui.common.Badge
import dev.iptiv.ui.common.Choices
import dev.iptiv.ui.common.LocalDialogs
import dev.iptiv.ui.common.Option
import dev.iptiv.ui.common.FocusPlate
import dev.iptiv.ui.common.Formats
import dev.iptiv.ui.home.HomeDimens
import dev.iptiv.ui.theme.IptivColors

/**
 * The merged Live TV and guide screen: details of the focused programme on top,
 * channel lists on the left, the grid on the right.
 *
 * @param gridFocus requested when the tab opens, and the target of Down from the tab bar.
 */
@Composable
fun GuideTab(gridFocus: FocusRequester, onWatch: () -> Unit, vm: GuideViewModel = viewModel()) {
    val state = vm.state
    val lineup by vm.lineup.collectAsStateWithLifecycle()
    val categories by vm.categories.collectAsStateWithLifecycle()
    val railFocus = remember { FocusRequester() }
    val dialogs = LocalDialogs.current

    /** OK on a programme that has not started yet: record it, or just go to the channel. */
    fun offerRecording(cell: FocusedCell) {
        val planned = vm.plannedFor(cell)
        val options = buildList {
            if (planned != null) add(Option("Cancel the recording") { vm.cancelRecording(planned) })
            else add(Option("Record this programme") { vm.record(cell) { dialogs.tell("Can't record that", it) } })
            add(Option("Watch ${cell.channel.name} now") {
                vm.watchChannel()
                onWatch()
            })
            add(Option("Close") {})
        }
        dialogs.show(
            Choices(
                cell.title.orEmpty(),
                { "${cell.channel.name}  ·  ${Formats.day(cell.startUtc)}  ${Formats.range(cell.startUtc, cell.endUtc)}" },
                options,
            ),
        )
    }

    Column(Modifier.fillMaxSize()) {
        Details(state, Modifier.height(HomeDimens.HeroHeight).fillMaxWidth().padding(end = HomeDimens.PreviewWidth + 24.dp))
        Row(Modifier.fillMaxSize().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            val entries = remember(categories) {
                listOf(Lineup.Favourites to "Favourites", Lineup.Recent to "Recently watched", Lineup.All to "All channels") +
                    categories.map { Lineup.Category(it.categoryId) to it.name }
            }
            val selectedIndex = entries.indexOfFirst { it.first == lineup }.coerceAtLeast(0)
            val listState = rememberLazyListState(initialFirstVisibleItemIndex = (selectedIndex - 2).coerceAtLeast(0))
            // Left from the grid goes to the selected list. It can only take focus while it is
            // on screen, so bring it back whenever the selection moved without the list following.
            LaunchedEffect(selectedIndex) {
                if (listState.layoutInfo.visibleItemsInfo.none { it.index == selectedIndex }) {
                    listState.scrollToItem((selectedIndex - 2).coerceAtLeast(0))
                }
            }
            // An empty list has no grid to focus, so the selected list stands in for it: Down from
            // the tabs then lands there instead of nowhere.
            val empty = state.channels.isEmpty()
            LaunchedEffect(Unit) {
                // The last channel went from under the focus (the last favourite was removed).
                snapshotFlow { state.channels.isEmpty() }.collect { nowEmpty ->
                    if (nowEmpty && state.hasFocus) {
                        repeat(2) { withFrameNanos { } }
                        runCatching { gridFocus.requestFocus() }
                    }
                }
            }
            LazyColumn(
                Modifier.width(176.dp).fillMaxHeight()
                    .focusProperties { right = if (empty) FocusRequester.Cancel else gridFocus },
                state = listState,
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                items(entries, key = { it.first.key }) { (entry, name) ->
                    val selected = entry == lineup
                    FocusPlate(
                        onClick = { runCatching { gridFocus.requestFocus() } },
                        selected = selected,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)
                            .then(if (selected) Modifier.focusRequester(railFocus) else Modifier)
                            .then(if (selected && empty) Modifier.focusRequester(gridFocus) else Modifier)
                            // Moving through the list switches lineup at once: it is a local query.
                            .onFocusChanged { if (it.isFocused) vm.browse(entry) },
                    ) {
                        Text(
                            name, Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Box(Modifier.fillMaxSize()) {
            // Nothing to list: no ruler and no "now" line either, just the message.
            if (empty && state.loaded) EmptyLineup(lineup)
            else GuideGrid(
                state = state,
                onActivate = {
                    val upcoming = vm.upcoming()
                    if (upcoming != null) offerRecording(upcoming) else if (vm.activate()) onWatch()
                },
                onLongPress = vm::toggleFavourite,
                onFocusMoved = vm::ensureLoaded,
                modifier = Modifier.fillMaxSize()
                    .then(if (empty) Modifier else Modifier.focusRequester(gridFocus))
                    .focusProperties { left = railFocus },
            )
            }
        }
    }
}

/** What the grid's place shows for a list with nothing in it. */
@Composable
private fun EmptyLineup(lineup: Lineup) {
    val (title, hint) = when (lineup) {
        Lineup.Favourites -> "No favourites yet" to
            "Press Play/Pause on a channel in the guide, or hold OK, to add it here. The same again removes it."
        Lineup.Recent -> "Nothing watched yet" to "Channels you watch are listed here, the latest first."
        else -> "No channels here" to "This list is empty. Pick another on the left."
    }
    Column(
        Modifier.fillMaxSize().padding(bottom = 60.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, color = IptivColors.Text, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Text(
            hint, Modifier.padding(horizontal = 80.dp), color = IptivColors.TextDim,
            style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun Details(state: GuideState, modifier: Modifier = Modifier) {
    // Reading dataVersion makes the pane update when the focused row's data arrives.
    state.dataVersion
    val cell = state.focusedCell()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        if (cell == null) return@Column
        val channel = cell.channel
        Text(
            "${channel.sortIndex + 1}   ${channel.name}",
            color = IptivColors.Accent, style = MaterialTheme.typography.labelLarge, maxLines = 1,
        )
        Text(
            cell.title ?: channel.name,
            color = IptivColors.Text, style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (cell.hasProgramme) {
            val now = state.now
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "${Formats.day(cell.startUtc)}  ${Formats.range(cell.startUtc, cell.endUtc)}  ·  ${(cell.endUtc - cell.startUtc) / 60} min",
                    color = IptivColors.TextDim, style = MaterialTheme.typography.bodyMedium,
                )
                val badge = when {
                    cell.startUtc <= now && cell.endUtc > now -> "ON NOW"
                    cell.endUtc <= now && channel.hasArchive -> "CATCH-UP"
                    cell.endUtc <= now -> "ENDED"
                    else -> null
                }
                if (state.recordings.isNotEmpty() && state.isRecording(channel.streamId, cell.startUtc)) {
                    Badge(if (cell.startUtc <= now) "RECORDING" else "WILL RECORD", IptivColors.Rec)
                }
                when (badge) {
                    "ON NOW" -> Badge(badge, IptivColors.Hot)
                    "CATCH-UP" -> Badge(badge, IptivColors.Cool)
                    null -> Unit
                    else -> Text(
                        badge, color = IptivColors.TextFaint,
                        style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
                    )
                }
            }
            Text(
                cell.description.orEmpty(),
                color = IptivColors.TextDim, style = MaterialTheme.typography.bodyMedium,
                maxLines = 3, overflow = TextOverflow.Ellipsis,
            )
        } else {
            Text("No programme information", color = IptivColors.TextFaint, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
