package dev.iptiv.ui.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.iptiv.data.AppSettings
import dev.iptiv.data.catalogue.CatalogueRepository
import dev.iptiv.data.db.SyncKind
import dev.iptiv.data.epg.EpgRepository
import dev.iptiv.data.profile.Profile
import dev.iptiv.data.sync.SyncScheduler
import dev.iptiv.ui.common.Dot
import dev.iptiv.ui.common.PillButton
import dev.iptiv.ui.theme.IptivBrushes
import dev.iptiv.ui.theme.IptivColors
import dev.iptiv.ui.theme.drawBackdrop
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import javax.inject.Inject

/** How far the first download has got. */
data class FirstRunProgress(
    val channels: Int,
    val movies: Int,
    val series: Int,
    val programmes: Int,
    /** Channels, movies and series are all in. */
    val catalogueDone: Boolean,
    val guideDone: Boolean,
    val problem: String?,
)

@HiltViewModel
class FirstRunViewModel @Inject constructor(
    private val catalogue: CatalogueRepository,
    private val epg: EpgRepository,
    private val settings: AppSettings,
    private val scheduler: SyncScheduler,
) : ViewModel() {
    fun progress(profileId: Long): Flow<FirstRunProgress> = combine(
        catalogue.counts(profileId),
        catalogue.syncState(profileId, SyncKind.CATALOGUE),
        catalogue.syncState(profileId, SyncKind.EPG),
        epg.programmeCount(profileId),
    ) { counts, catalogueSync, epgSync, programmes ->
        FirstRunProgress(
            channels = counts.channels, movies = counts.movies, series = counts.series, programmes = programmes,
            catalogueDone = catalogueSync?.lastSuccessAt != null,
            guideDone = epgSync?.lastSuccessAt != null,
            problem = (catalogueSync?.lastError ?: epgSync?.lastError),
        )
    }

    fun finish(profileId: Long) = settings.markSetUp(profileId)

    fun retry() = scheduler.syncNow(force = true)
}

/**
 * Shown once, straight after signing in, while the channel list downloads for the first
 * time: without it the first thing a new profile sees is an empty guide. It never appears
 * again, because every later start plays from what is already saved. The download itself
 * is the ordinary refresh that the activity keeps running; this only watches it.
 *
 * @param preview keeps the screen up even though everything is downloaded, to look at it.
 */
@Composable
fun FirstRunScreen(profile: Profile, onDone: () -> Unit, preview: Boolean = false, vm: FirstRunViewModel = viewModel()) {
    val flow = remember(profile.id) { vm.progress(profile.id) }
    val progress by flow.collectAsStateWithLifecycle(initialValue = null)
    val button = remember { FocusRequester() }
    val canStart = (progress?.channels ?: 0) > 0

    fun leave() {
        vm.finish(profile.id)
        onDone()
    }
    // Everything to watch is in (the guide can finish behind the picture): carry on by itself.
    LaunchedEffect(progress?.catalogueDone, canStart) {
        val now = progress ?: return@LaunchedEffect
        if (now.catalogueDone && canStart && !preview) {
            // A profile from before this screen existed is already complete: don't flash the screen at it.
            if (!now.guideDone) delay(LEAVE_DELAY_MS)
            leave()
        }
    }
    LaunchedEffect(canStart, progress?.problem != null) { runCatching { button.requestFocus() } }

    val now = progress
    Box(Modifier.fillMaxSize().drawBehind { drawBackdrop() }, contentAlignment = Alignment.Center) {
        // Nothing is drawn until the first answer from the database, which takes a frame or two.
        if (now == null || (now.catalogueDone && now.guideDone && !preview)) return@Box
        Column(Modifier.width(520.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "BIG CLASSIC TV", style = MaterialTheme.typography.titleMedium.copy(brush = IptivBrushes.Brand),
                fontWeight = FontWeight.Black,
            )
            Text(
                "Getting ${profile.name} ready", color = IptivColors.Text,
                style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                "This happens once. After today the app opens straight onto live TV.",
                Modifier.padding(bottom = 10.dp), color = IptivColors.TextDim, style = MaterialTheme.typography.bodyLarge,
            )
            Step("Channels", now.channels, done = now.channels > 0, active = now.channels == 0)
            Step("Movies", now.movies, done = now.movies > 0 || now.catalogueDone, active = now.channels > 0)
            Step("Series", now.series, done = now.series > 0 || now.catalogueDone, active = now.movies > 0)
            Step(
                "TV guide", now.programmes, done = now.guideDone, active = true,
                unit = "programmes", waiting = "Downloading, and it carries on while you watch",
            )
            now.problem?.let {
                Text(
                    "There was a problem: $it", Modifier.padding(top = 6.dp),
                    color = IptivColors.Bad, style = MaterialTheme.typography.bodyMedium, maxLines = 2,
                )
            }
            Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (canStart) PillButton("Start watching now", onClick = ::leave, modifier = Modifier.focusRequester(button))
                else if (now.problem != null) PillButton("Try again", onClick = vm::retry, modifier = Modifier.focusRequester(button))
            }
        }
    }
}

@Composable
private fun Step(
    label: String, count: Int, done: Boolean, active: Boolean,
    unit: String = "", waiting: String = "Downloading…",
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Dot(if (done) IptivColors.Good else if (active) IptivColors.Accent else IptivColors.TextFaint)
        Text(
            label, Modifier.width(110.dp), color = IptivColors.Text,
            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
        )
        Text(
            when {
                done -> "%,d %s".format(count, unit).trim()
                active && count > 0 -> "%,d %s so far".format(count, unit).replace("  ", " ")
                active -> waiting
                else -> "Waiting"
            },
            color = if (done) IptivColors.Text else IptivColors.TextDim, style = MaterialTheme.typography.bodyLarge,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

private const val LEAVE_DELAY_MS = 1_200L
