package dev.iptiv.ui.home

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.iptiv.data.profile.Profile
import dev.iptiv.data.profile.Viewer
import dev.iptiv.ui.common.FocusPlate
import dev.iptiv.ui.guide.GuideTab
import dev.iptiv.ui.search.SearchTab
import dev.iptiv.ui.settings.SettingsTab
import dev.iptiv.ui.vod.DetailScreen
import dev.iptiv.ui.vod.DetailTarget
import dev.iptiv.ui.vod.VodTab
import dev.iptiv.ui.vod.VodViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.iptiv.ui.player.Clock
import dev.iptiv.ui.theme.IptivBrushes
import dev.iptiv.ui.theme.drawBackdrop
import dev.iptiv.ui.guide.GuideViewModel
import dev.iptiv.ui.recordings.RecordingsTab
import dev.iptiv.ui.recordings.RecordingsViewModel
import dev.iptiv.ui.common.Dot
import dev.iptiv.ui.common.LocalDialogs
import dev.iptiv.ui.theme.IptivColors
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.border
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.drawBehind

object HomeDimens {
    val Side = 28.dp
    val TopBarHeight = 52.dp
    /** Height of the details area at the top of every tab; the live preview sits beside it. */
    val HeroHeight = 140.dp
    val PreviewWidth = 248.dp
}

enum class HomeTab(val label: String) {
    Guide("TV Guide"), Movies("Movies"), Series("Series"), Recordings("Recordings"), Search("Search"), Settings("Settings")
}

/**
 * Everything that is not full-screen viewing, in one place: the guide, movies, series,
 * search and settings share one tab bar and one layout, with the live picture kept
 * running in the corner.
 *
 * @param video draws the live preview into the given bounds.
 * @param onWatch leaves for full-screen viewing.
 */
@Composable
fun HomeScreen(
    profile: Profile,
    viewer: Viewer,
    video: @Composable (Modifier) -> Unit,
    onWatch: () -> Unit,
    onAddProfile: () -> Unit,
    onSwitchViewer: () -> Unit,
) {
    var tab by rememberSaveable { mutableStateOf(HomeTab.Guide) }
    var detail by remember { mutableStateOf<DetailTarget?>(null) }
    val contentFocus = remember { FocusRequester() }
    val tabFocus = remember { HomeTab.entries.associateWith { FocusRequester() } }
    val saved = rememberSaveableStateHolder()
    val vod: VodViewModel = viewModel()
    var onTabs by remember { mutableStateOf(false) }
    val guide: GuideViewModel = viewModel()
    val recordings: RecordingsViewModel = viewModel()
    // Opening Home lands in the guide, on the channel being watched. Coming back to the
    // guide from another tab does not: it stays exactly as it was left.
    LaunchedEffect(Unit) {
        guide.onOpened()
        runCatching { contentFocus.requestFocus() }
    }
    val dialogs = LocalDialogs.current
    DisposableEffect(dialogs) {
        // When a dialog closes, focus returns to the open tab's content, or to its tab if that is empty.
        dialogs.refocus = {
            if (runCatching { contentFocus.requestFocus() }.isFailure) runCatching { tabFocus.getValue(tab).requestFocus() }
        }
        onDispose { }
    }
    // Back climbs one level: content, then the tab bar, then live TV.
    BackHandler {
        if (onTabs || runCatching { tabFocus.getValue(tab).requestFocus() }.isFailure) onWatch()
    }

    Box(
        Modifier.fillMaxSize().drawBehind { drawBackdrop() }.onPreviewKeyEvent {
            val code = it.nativeKeyEvent.keyCode
            if (code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_GUIDE) {
                if (it.nativeKeyEvent.action == KeyEvent.ACTION_UP) onWatch()
                true
            } else false
        },
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = HomeDimens.Side)) {
            Row(
                // Coming up from the content always lands on the tab that is open.
                Modifier.fillMaxWidth().height(HomeDimens.TopBarHeight)
                    .onFocusChanged { onTabs = it.hasFocus }
                    .focusRestorer(tabFocus.getValue(tab)).focusGroup(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    "BIG CLASSIC TV", style = MaterialTheme.typography.titleSmall.copy(brush = IptivBrushes.Brand),
                    fontWeight = FontWeight.Black, modifier = Modifier.padding(end = 20.dp),
                )
                for (entry in HomeTab.entries) {
                    FocusPlate(
                        onClick = { runCatching { contentFocus.requestFocus() } },
                        selected = entry == tab,
                        corner = 50.dp,
                        modifier = Modifier
                            .focusRequester(tabFocus.getValue(entry))
                            .focusProperties { down = contentFocus }
                            .onFocusChanged {
                                if (it.isFocused && tab != entry) {
                                    tab = entry
                                    detail = null
                                    vod.movies.returnPending = false
                                    vod.series.returnPending = false
                                }
                            },
                    ) {
                        Text(
                            entry.label, Modifier.padding(horizontal = 16.dp, vertical = 7.dp),
                            style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                val recording by recordings.recorder.active.collectAsStateWithLifecycle()
                if (recording != null) {
                    Row(
                        Modifier.padding(end = 18.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        Dot(IptivColors.Rec)
                        Text("REC", color = IptivColors.Text, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black)
                    }
                }
                Clock()
            }
            Box(Modifier.fillMaxSize()) {
                val open = detail
                if (open != null) {
                    DetailScreen(open, vod, onClose = { detail = null }, onWatch = onWatch)
                } else saved.SaveableStateProvider(tab.name) {
                    when (tab) {
                        HomeTab.Guide -> GuideTab(gridFocus = contentFocus, onWatch = onWatch, vm = guide)
                        HomeTab.Movies -> VodTab(vod.movies, contentFocus) { detail = it }
                        HomeTab.Series -> VodTab(vod.series, contentFocus) { detail = it }
                        HomeTab.Recordings -> RecordingsTab(contentFocus, onWatch, recordings)
                        HomeTab.Search -> SearchTab(contentFocus, onWatch, onOpen = { detail = it })
                        HomeTab.Settings -> SettingsTab(profile, viewer, contentFocus, onAddProfile, onSwitchViewer)
                    }
                }
            }
        }
        // The live picture keeps playing in the same corner on every tab.
        Box(
            Modifier.align(Alignment.TopEnd)
                .padding(top = HomeDimens.TopBarHeight, end = HomeDimens.Side)
                .size(width = HomeDimens.PreviewWidth, height = HomeDimens.PreviewWidth * 9 / 16)
                .border(1.5.dp, IptivBrushes.Brand, RoundedCornerShape(10.dp))
                .padding(1.5.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(Color.Black),
        ) { video(Modifier.fillMaxSize()) }
    }
}

