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
import dev.iptiv.data.profile.Viewer
import dev.iptiv.provider.ContentKind
import dev.iptiv.ui.common.Choices
import dev.iptiv.ui.common.DialogHost
import dev.iptiv.ui.common.LocalDialogs
import dev.iptiv.ui.common.Option
import dev.iptiv.ui.viewers.NamePrompt
import dev.iptiv.ui.viewers.NewPin
import androidx.compose.foundation.layout.Box
import dev.iptiv.ui.common.FocusPlate
import dev.iptiv.ui.common.Formats
import dev.iptiv.ui.home.HomeDimens
import dev.iptiv.ui.theme.IptivColors

private enum class Page { Main, Hidden, Accounts, Viewers, Viewer, Allowed }

/** Something that takes over the tab for a moment: typing a name, choosing a PIN. */
private sealed interface Asking {
    class Name(val title: String, val initial: String, val onDone: (String) -> Unit) : Asking
    class Pin(val name: String, val onDone: (String) -> Unit) : Asking
}

/**
 * Settings on the left, account and sync status on the right. A limited viewer gets one
 * row, to switch viewer: everything else here could undo the limit.
 *
 * @param onAddProfile opens the sign-in screen for another provider account.
 * @param onSwitchViewer opens the list of viewers.
 */
@Composable
fun SettingsTab(
    current: Profile,
    viewer: Viewer,
    contentFocus: FocusRequester,
    onAddProfile: () -> Unit,
    onSwitchViewer: () -> Unit,
    vm: SettingsViewModel = viewModel(),
) {
    var page by rememberSaveable { mutableStateOf(Page.Main) }
    var editId by rememberSaveable { mutableStateOf(0L) }
    var kindName by rememberSaveable { mutableStateOf(ContentKind.LIVE.name) }
    var asking by remember { mutableStateOf<Asking?>(null) }
    val dialogs = LocalDialogs.current
    if (viewer.limited) LaunchedEffect(Unit) {
        page = Page.Main
        asking = null
    }
    if (asking != null) BackHandler { asking = null }
    else if (page != Page.Main) BackHandler {
        page = when (page) {
            Page.Allowed -> Page.Viewer
            Page.Viewer -> Page.Viewers
            else -> Page.Main
        }
    }
    // The row that had focus is gone after a page change: wait for the new rows, then focus them.
    var firstPage by remember { mutableStateOf(true) }
    LaunchedEffect(page, asking == null) {
        if (firstPage) firstPage = false
        else if (asking == null) {
            withFrameNanos { }
            runCatching { contentFocus.requestFocus() }
        }
    }

    when (val ask = asking) {
        is Asking.Name -> {
            Box(Modifier.fillMaxSize().padding(top = 30.dp)) {
                NamePrompt(ask.title, ask.initial) {
                    asking = null
                    ask.onDone(it)
                }
            }
            return
        }
        is Asking.Pin -> {
            Box(Modifier.fillMaxSize().padding(end = HomeDimens.PreviewWidth), contentAlignment = Alignment.TopCenter) {
                NewPin(ask.name) {
                    asking = null
                    ask.onDone(it)
                }
            }
            return
        }
        null -> Unit
    }

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
        LazyColumn(
            Modifier.width(470.dp).fillMaxHeight().focusRequester(contentFocus),
            contentPadding = PaddingValues(bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            when {
                viewer.limited -> limitedPage(viewer, onSwitchViewer)
                page == Page.Main -> mainPage(vm, current, viewer, onSwitchViewer, open = { page = it })
                page == Page.Hidden -> hiddenPage(vm)
                page == Page.Accounts -> profilesPage(vm, current, onAddProfile)
                page == Page.Viewers -> viewersPage(
                    vm, viewer,
                    edit = {
                        editId = it
                        page = Page.Viewer
                    },
                    ask = { asking = it },
                )
                page == Page.Viewer -> viewerPage(
                    vm, editId, viewer, dialogs,
                    ask = { asking = it },
                    openAllowed = {
                        kindName = it.name
                        page = Page.Allowed
                    },
                    gone = { page = Page.Viewers },
                )
                else -> allowedPage(vm, editId, ContentKind.valueOf(kindName))
            }
        }
        Status(vm, current, Modifier.padding(top = HomeDimens.PreviewWidth * 9 / 16 + 16.dp).fillMaxSize())
    }
}

private fun LazyListScope.limitedPage(viewer: Viewer, onSwitchViewer: () -> Unit) {
    header("Profile")
    item(key = "switch") { SettingRow("Switch profile", viewer.name) { onSwitchViewer() } }
}

private fun LazyListScope.viewersPage(vm: SettingsViewModel, current: Viewer, edit: (Long) -> Unit, ask: (Asking) -> Unit) {
    header("Profiles")
    item(key = "hint") {
        Text(
            "Each profile has its own favourites and its own place in movies and series. " +
                "A PIN keeps others out of it; a limit hides everything except the categories you allow.",
            Modifier.padding(start = 4.dp, bottom = 8.dp),
            color = IptivColors.TextDim, style = MaterialTheme.typography.bodyMedium,
        )
    }
    item(key = "list") {
        val viewers by vm.viewers.collectAsStateWithLifecycle()
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            for (viewer in viewers) {
                val notes = listOfNotNull(
                    "In use".takeIf { viewer.id == current.id },
                    "Limited".takeIf { viewer.limited },
                    "PIN".takeIf { viewer.hasPin },
                )
                SettingRow(viewer.name, notes.joinToString("  ·  ")) { edit(viewer.id) }
            }
        }
    }
    item(key = "add") {
        SettingRow("Add a profile", "") {
            ask(Asking.Name("Name the new profile", "") { name -> vm.addViewer(name) { edit(it.id) } })
        }
    }
    item(key = "start") {
        val viewers by vm.viewers.collectAsStateWithLifecycle()
        val start by vm.startViewerId.collectAsStateWithLifecycle()
        SettingRow("The app starts as", viewers.firstOrNull { it.id == start }?.name ?: "Whoever used it last") {
            vm.cycleStartViewer()
        }
    }
    item(key = "start-hint") {
        Text(
            "A profile with a PIN always asks for it when the app starts, and again after five minutes away.",
            Modifier.padding(start = 4.dp, top = 6.dp),
            color = IptivColors.TextFaint, style = MaterialTheme.typography.bodyMedium,
        )
    }
}

private fun LazyListScope.viewerPage(
    vm: SettingsViewModel,
    id: Long,
    current: Viewer,
    dialogs: DialogHost,
    ask: (Asking) -> Unit,
    openAllowed: (ContentKind) -> Unit,
    gone: () -> Unit,
) {
    item(key = "viewer") {
        val viewers by vm.viewers.collectAsStateWithLifecycle()
        val viewer = viewers.firstOrNull { it.id == id } ?: return@item
        // A plain column inside one lazy item: changing a value must not move focus.
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                viewer.name.uppercase(), Modifier.padding(top = 14.dp, bottom = 6.dp, start = 4.dp),
                color = IptivColors.Accent, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
            )
            SettingRow("Name", viewer.name) {
                ask(Asking.Name("Name", viewer.name) { vm.renameViewer(id, it) })
            }
            SettingRow("PIN", if (viewer.hasPin) "Set" else "None") {
                val choose = { ask(Asking.Pin(viewer.name) { vm.setPin(id, it) }) }
                if (!viewer.hasPin) choose()
                else dialogs.show(
                    Choices(
                        "PIN for ${viewer.name}", { null },
                        listOf(Option("Change it") { choose() }, Option("Remove it") { vm.setPin(id, null) }, Option("Close") {}),
                    ),
                )
            }
            SettingRow("Limit what this profile can watch", if (viewer.limited) "On" else "Off") {
                vm.setLimited(id, !viewer.limited) { changed ->
                    when {
                        !changed -> dialogs.tell(
                            "One profile has to stay without a limit",
                            "Only a profile without a limit can open these settings. Add another profile first, then limit this one.",
                        )
                        !viewer.limited && viewers.none { it.id != id && !it.limited && it.hasPin } -> dialogs.tell(
                            "Now give the other profiles a PIN",
                            "${viewer.name} sees only the categories allowed below. Anything that looked adult starts out " +
                                "blocked, so go through the lists. A profile without a limit and without a PIN can be " +
                                "switched to by anybody.",
                        )
                    }
                }
            }
            if (viewer.limited) {
                for ((kind, label) in listOf(
                    ContentKind.LIVE to "Live TV categories",
                    ContentKind.VOD to "Movie categories",
                    ContentKind.SERIES to "Series categories",
                )) {
                    val all by remember(kind) { vm.categoriesOf(kind) }.collectAsStateWithLifecycle(emptyList())
                    val allowed by remember(id, kind) { vm.allowed(id, kind) }.collectAsStateWithLifecycle(emptySet())
                    SettingRow(label, "${all.count { it.categoryId in allowed }} of ${all.size} allowed") { openAllowed(kind) }
                }
            }
            if (viewer.id != current.id) {
                var confirm by remember { mutableStateOf(false) }
                SettingRow("Remove “${viewer.name}”", if (confirm) "Press again to remove" else "") {
                    if (!confirm) confirm = true
                    else vm.removeViewer(id) { removed ->
                        if (removed) gone()
                        else dialogs.tell("Can't remove this profile", "One profile has to stay without a limit.")
                    }
                }
            }
        }
    }
}

private fun LazyListScope.allowedPage(vm: SettingsViewModel, viewerId: Long, kind: ContentKind) {
    header(
        when (kind) {
            ContentKind.LIVE -> "Live TV categories"
            ContentKind.VOD -> "Movie categories"
            ContentKind.SERIES -> "Series categories"
        },
    )
    item(key = "hint") {
        Text(
            "Only allowed categories are shown to this profile. A category the provider adds later starts out blocked.",
            Modifier.padding(start = 4.dp, bottom = 8.dp),
            color = IptivColors.TextDim, style = MaterialTheme.typography.bodyMedium,
        )
    }
    item(key = "list") {
        val categories by remember(kind) { vm.categoriesOf(kind) }.collectAsStateWithLifecycle(emptyList())
        val allowed by remember(viewerId, kind) { vm.allowed(viewerId, kind) }.collectAsStateWithLifecycle(emptySet())
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            SettingRow("Allow all", "") { vm.setAllAllowed(viewerId, kind, true) }
            SettingRow("Block all", "") { vm.setAllAllowed(viewerId, kind, false) }
            for (category in categories) {
                val isAllowed = category.categoryId in allowed
                SettingRow(category.name, if (isAllowed) "Allowed" else "Blocked") {
                    vm.setAllowed(viewerId, kind, category.categoryId, !isAllowed)
                }
            }
        }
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

private fun LazyListScope.mainPage(
    vm: SettingsViewModel,
    current: Profile,
    viewer: Viewer,
    onSwitchViewer: () -> Unit,
    open: (Page) -> Unit,
) {
    val s = vm.settings
    header("Profile")
    item(key = "switch") { SettingRow("Switch profile", viewer.name) { onSwitchViewer() } }
    item(key = "viewers") {
        val viewers by vm.viewers.collectAsStateWithLifecycle()
        SettingRow("Profiles, PINs and limits", viewers.size.toString()) { open(Page.Viewers) }
    }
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
    header("TV provider")
    item(key = "profiles") { SettingRow("Provider accounts", current.name) { open(Page.Accounts) } }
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
    header("Provider accounts")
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
    item(key = "add") { SettingRow("Add an account", "") { onAddProfile() } }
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
