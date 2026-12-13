package dev.iptiv.ui.vod

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import dev.iptiv.data.db.EpisodeEntity
import dev.iptiv.ui.common.FocusPlate
import dev.iptiv.ui.common.Formats
import dev.iptiv.ui.common.PillButton
import dev.iptiv.ui.home.HomeDimens
import dev.iptiv.ui.theme.IptivColors

/** The page for one movie or one series. Shows cached data at once; the rest fills in. */
@Composable
fun DetailScreen(target: DetailTarget, vm: VodViewModel, onClose: () -> Unit, onWatch: () -> Unit) {
    BackHandler(onBack = onClose)
    LaunchedEffect(target) { vm.open(target) }
    Box(Modifier.fillMaxSize().padding(top = 4.dp)) {
        when (target) {
            is DetailTarget.Movie -> MovieDetail(target.id, vm, onWatch)
            is DetailTarget.Series -> SeriesDetail(vm, onWatch)
        }
    }
}

@Composable
private fun Cover(url: String?, modifier: Modifier = Modifier) {
    Box(modifier.aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp)).background(IptivColors.Panel)) {
        if (url != null) {
            AsyncImage(url, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun MovieDetail(streamId: Long, vm: VodViewModel, onWatch: () -> Unit) {
    val info by vm.movie.collectAsStateWithLifecycle()
    val detail by vm.movieDetail.collectAsStateWithLifecycle()
    val offline by vm.offline.collectAsStateWithLifecycle()
    val play = remember { FocusRequester() }
    val movie = info ?: return
    LaunchedEffect(movie) { runCatching { play.requestFocus() } }

    Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
        Cover(movie.poster, Modifier.width(200.dp))
        Column(
            Modifier.fillMaxSize().padding(end = HomeDimens.PreviewWidth + 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                movie.name, color = IptivColors.Text, style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            val facts = listOfNotNull(
                detail?.year?.takeIf { it.isNotBlank() },
                detail?.durationSecs?.takeIf { it > 0 }?.let { "${it / 60} min" },
                detail?.genre?.takeIf { it.isNotBlank() },
                movie.rating?.takeIf { it > 0 }?.let { "★ ${"%.1f".format(it)}" },
            )
            Text(facts.joinToString("  ·  "), color = IptivColors.TextDim, style = MaterialTheme.typography.bodyLarge)
            Row(Modifier.padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (movie.resumeMs > 0) {
                    PillButton("Resume from ${Formats.duration(movie.resumeMs)}", {
                        vm.playMovie(streamId, fromStart = false)
                        onWatch()
                    }, Modifier.focusRequester(play))
                    PillButton("Start again", {
                        vm.playMovie(streamId, fromStart = true)
                        onWatch()
                    })
                } else {
                    PillButton("Play", {
                        vm.playMovie(streamId, fromStart = false)
                        onWatch()
                    }, Modifier.focusRequester(play))
                }
            }
            Text(
                detail?.plot ?: if (offline) "Details aren't available right now." else "",
                color = IptivColors.TextDim, style = MaterialTheme.typography.bodyLarge,
                maxLines = 8, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SeriesDetail(vm: VodViewModel, onWatch: () -> Unit) {
    val info by vm.seriesInfo.collectAsStateWithLifecycle()
    val episodes by vm.episodes.collectAsStateWithLifecycle()
    val offline by vm.offline.collectAsStateWithLifecycle()
    val series = info ?: return
    val seasons = remember(episodes) { episodes.map { it.season }.distinct().sorted() }
    var season by remember(seasons) { mutableStateOf(seasons.firstOrNull()) }
    var focused by remember { mutableStateOf<EpisodeEntity?>(null) }
    val seasonFocus = remember { FocusRequester() }
    val listFocus = remember { FocusRequester() }
    LaunchedEffect(seasons.isEmpty()) { if (seasons.isNotEmpty()) runCatching { listFocus.requestFocus() } }

    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Column(Modifier.width(200.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Cover(series.cover, Modifier.fillMaxWidth())
            series.rating?.takeIf { it > 0 }?.let {
                Text("★ ${"%.1f".format(it)}", color = IptivColors.Accent, style = MaterialTheme.typography.bodyMedium)
            }
        }
        Column(Modifier.fillMaxSize()) {
            Column(
                // As tall as the live preview beside it, so the episode list starts below it.
                Modifier.padding(end = HomeDimens.PreviewWidth + 24.dp).fillMaxWidth().height(HomeDimens.HeroHeight + 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    series.name, color = IptivColors.Text, style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    focused?.plot?.takeIf { it.isNotBlank() } ?: series.plot.orEmpty(),
                    color = IptivColors.TextDim, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 4, overflow = TextOverflow.Ellipsis,
                )
            }
            if (episodes.isEmpty()) {
                Text(
                    if (offline) "Episodes aren't available right now." else "Loading episodes…",
                    color = IptivColors.TextFaint, style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 24.dp),
                )
                return@Column
            }
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                LazyColumn(
                    Modifier.width(150.dp).fillMaxHeight().focusProperties { right = listFocus },
                    contentPadding = PaddingValues(bottom = 24.dp),
                ) {
                    items(seasons, key = { it }) { number ->
                        val selected = number == season
                        FocusPlate(
                            onClick = { runCatching { listFocus.requestFocus() } },
                            selected = selected,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)
                                .then(if (selected) Modifier.focusRequester(seasonFocus) else Modifier)
                                .onFocusChanged { if (it.isFocused) season = number },
                        ) {
                            Text(
                                if (number == 0) "Specials" else "Season $number",
                                Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
                val shown = remember(episodes, season) { episodes.filter { it.season == season } }
                LazyColumn(
                    Modifier.fillMaxSize().focusRequester(listFocus).focusProperties { left = seasonFocus },
                    contentPadding = PaddingValues(bottom = 32.dp),
                ) {
                    items(shown, key = { it.episodeId }) { episode ->
                        FocusPlate(
                            onClick = {
                                vm.playEpisode(episode)
                                onWatch()
                            },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)
                                .onFocusChanged { if (it.isFocused) focused = episode },
                        ) {
                            Row(
                                Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                Text(
                                    episode.episodeNum.toString(), Modifier.width(30.dp),
                                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    episode.title, Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                if (episode.durationSecs > 0) {
                                    Text("${episode.durationSecs / 60} min", style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
