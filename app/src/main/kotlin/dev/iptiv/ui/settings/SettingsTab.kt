package dev.iptiv.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.iptiv.data.AppSettings
import dev.iptiv.data.db.SyncStateEntity
import dev.iptiv.data.profile.Profile
import dev.iptiv.ui.common.FocusPlate
import dev.iptiv.ui.common.Formats
import dev.iptiv.ui.home.HomeDimens
import dev.iptiv.ui.theme.IptivColors

private enum class Page { Main, Hidden, Profiles }

/**
 * Settings on the left, account and sync status on the right.
 * @param onAddProfile opens the sign-in screen for another profile.
 */
@Composable
fun SettingsTab(
    current: Profile,
    contentFocus: FocusRequester,
    onAddProfile: () -> Unit,
    vm: SettingsViewModel = viewModel(),
) {
    var page by rememberSaveable { mutableStateOf(Page.Main) }
    if (page != Page.Main) BackHandler { page = Page.Main }
    // The row that had focus is gone after a page change: wait for the new rows, then focus them.
    var firstPage by remember { mutableStateOf(true) }
    LaunchedEffect(page) {
        if (firstPage) firstPage = false
        else {
            withFrameNanos { }
            runCatching { contentFocus.requestFocus() }
        }
    }

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
        LazyColumn(
            Modifier.width(470.dp).fillMaxHeight().focusRequester(contentFocus),
            contentPadding = PaddingValues(bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            when (page) {
                Page.Main -> mainPage(vm, current, open = { page = it })
                Page.Hidden -> hiddenPage(vm)
                Page.Profiles -> profilesPage(vm, current, onAddProfile)
            }
        }
        Status(vm, current, Modifier.padding(top = HomeDimens.PreviewWidth * 9 / 16 + 16.dp).fillMaxSize())
    }
}

private fun LazyListScope.header(text: String) = item(key = "h-$text") {
    Text(
        text.uppercase(), Modifier.padding(top = 14.dp, bottom = 6.dp, start = 4.dp),
        color = IptivColors.Accent, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
    )
}

@Composable
private fun SettingRow(label: String, value: String, onClick: () -> Unit) {
    FocusPlate(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(value, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

@Composable
private fun Choice(label: String, setting: AppSettings.IntSetting, format: (Int) -> String) {
    val value by setting.flow.collectAsStateWithLifecycle()
    SettingRow(label, format(value)) { setting.cycle() }
}

private fun minutes(value: Int) = if (value < 60) "$value min" else "${value / 60} h"
private fun hours(value: Int) = if (value < 48) "$value h" else "${value / 24} days"
private fun millis(value: Int) = if (value < 1000) "$value ms" else "${value / 1000.0} s"

private fun LazyListScope.mainPage(vm: SettingsViewModel, current: Profile, open: (Page) -> Unit) {
    val s = vm.settings
    header("Channels")
    item(key = "hidden") {
        val hidden by vm.hidden.collectAsStateWithLifecycle()
        SettingRow("Hidden categories", if (hidden.isEmpty()) "None" else hidden.size.toString()) { open(Page.Hidden) }
    }
    header("Guide and refresh")
    item(key = "refresh-now") {
        var asked by remember { mutableStateOf(false) }
        SettingRow("Refresh everything now", if (asked) "Started" else "") {
            vm.refreshNow()
            asked = true
        }
    }
    item(key = "cat-refresh") { Choice("Refresh channels every", s.refreshMinutes, ::minutes) }
    item(key = "epg-refresh") { Choice("Refresh guide every", s.epgRefreshMinutes, ::minutes) }
    item(key = "epg-past") { Choice("Keep past guide for", s.epgPastHours, ::hours) }
    item(key = "epg-future") { Choice("Guide looks ahead", s.epgFutureHours, ::hours) }
    header("Playback (applies after restarting the app)")
    item(key = "start") { Choice("Buffer before starting", s.startBufferMs, ::millis) }
    item(key = "rebuffer") { Choice("Buffer after a stall", s.rebufferMs, ::millis) }
    item(key = "timeshift") {
        Choice("Live pause and rewind storage", s.timeshiftMb) {
            when {
                it == 0 -> "Off"
                it < 1024 -> "$it MB"
                else -> "${it / 1024} GB"
            }
        }
    }
    item(key = "recordings") { Choice("Recordings storage", s.recordingsMb) { "${it / 1024} GB" } }
    item(key = "debug") {
        val on by s.debugOverlay.flow.collectAsStateWithLifecycle()
        SettingRow("Playback statistics overlay", if (on) "On" else "Off") { s.debugOverlay.toggle() }
    }
    header("Profile")
    item(key = "profiles") { SettingRow("Profiles", current.name) { open(Page.Profiles) } }
}

private fun LazyListScope.hiddenPage(vm: SettingsViewModel) {
    header("Hidden categories")
    item(key = "hint") {
        Text(
            "Hidden categories disappear from the guide and from All channels.",
            Modifier.padding(start = 4.dp, bottom = 8.dp),
            color = IptivColors.TextDim, style = MaterialTheme.typography.bodyMedium,
        )
    }
    item(key = "list") {
        val categories by vm.liveCategories.collectAsStateWithLifecycle()
        val hidden by vm.hidden.collectAsStateWithLifecycle()
        // A plain column inside one lazy item: toggling must not move focus.
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            for (category in categories) {
                val isHidden = category.categoryId in hidden
                SettingRow(category.name, if (isHidden) "Hidden" else "Shown") {
                    vm.setHidden(category.categoryId, !isHidden)
                }
            }
        }
    }
}

private fun LazyListScope.profilesPage(vm: SettingsViewModel, current: Profile, onAddProfile: () -> Unit) {
    header("Profiles")
    item(key = "list") {
        val profiles by vm.profiles.collectAsStateWithLifecycle()
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            for (profile in profiles) {
                SettingRow(profile.name, if (profile.id == current.id) "In use" else "Switch") {
                    if (profile.id != current.id) vm.switchTo(profile)
                }
            }
        }
    }
    item(key = "add") { SettingRow("Add a profile", "") { onAddProfile() } }
    item(key = "remove") {
        var confirm by remember { mutableStateOf(false) }
        SettingRow("Remove “${current.name}”", if (confirm) "Press again to remove" else "") {
            if (confirm) vm.remove(current) else confirm = true
        }
    }
}

@Composable
private fun Status(vm: SettingsViewModel, current: Profile, modifier: Modifier = Modifier) {
    val account by vm.account.collectAsStateWithLifecycle()
    val counts by vm.counts.collectAsStateWithLifecycle()
    val catalogueSync by vm.catalogueSync.collectAsStateWithLifecycle()
    val epgSync by vm.epgSync.collectAsStateWithLifecycle()
    val meta by vm.epgMeta.collectAsStateWithLifecycle()
    val programmes by vm.programmeCount.collectAsStateWithLifecycle()
    val unmatched by vm.unmatched.collectAsStateWithLifecycle()

    Column(
        modifier.background(IptivColors.Panel, RoundedCornerShape(10.dp)).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(current.name, color = IptivColors.Text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        // The address typed at sign-in, so it can be found again. No username or password.
        Fact("Server", current.host)
        Fact("Account", account?.status ?: "Unknown")
        Fact("Expires", account?.expiresAt?.let(Formats::date) ?: "No expiry given")
        Fact("Streams at once", account?.maxConnections?.toString() ?: "–")
        Fact("Channels", counts?.channels?.toString() ?: "–")
        Fact("Movies and series", counts?.let { "${it.movies} · ${it.series}" } ?: "–")
        Fact("Channels updated", describe(catalogueSync))
        Fact("Guide updated", describe(epgSync))
        Fact("Guide", "$programmes programmes")
        Fact("Last guide download", meta?.let { "${it.bytesRead / 1_048_576} MB in ${it.durationMs / 1000} s" } ?: "–")
        Fact("Guide matching", meta?.let { "${it.matchedChannels} matched · $unmatched unmatched" } ?: "–")
        (epgSync?.lastError ?: catalogueSync?.lastError)?.let {
            Text("Last problem: $it", color = IptivColors.Bad, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
        }
    }
}

private fun describe(state: SyncStateEntity?): String = state?.lastSuccessAt?.let(Formats::dateTimeMs) ?: "Not yet"

@Composable
private fun Fact(label: String, value: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.width(170.dp), color = IptivColors.TextDim, style = MaterialTheme.typography.bodyMedium)
        Text(value, color = IptivColors.Text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
