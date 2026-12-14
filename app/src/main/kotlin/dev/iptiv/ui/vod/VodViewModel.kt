package dev.iptiv.ui.vod

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.iptiv.data.AppSettings
import dev.iptiv.data.catalogue.CatalogueRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import dev.iptiv.data.db.CategoryEntity
import dev.iptiv.data.db.EpisodeEntity
import dev.iptiv.data.db.VodDetailEntity
import dev.iptiv.data.vod.VodRepository
import dev.iptiv.playback.Playback
import dev.iptiv.playback.WatchProgress
import dev.iptiv.provider.ContentKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** A movie or a series as the poster grid shows it. */
data class Poster(
    val id: Long,
    val name: String,
    val image: String?,
    val rating: Double?,
    val plot: String?,
    val year: Int? = null,
    /** How far through it the viewer is, 0..1; null when it has not been started. */
    val progress: Float? = null,
)

/** The orders a shelf can be put in. Kept in settings by position, so add new ones at the end. */
enum class VodSort(val label: String) {
    Listed("As listed"), Rating("Top rated"), Year("Newest release"), Name("A to Z");

    fun arrange(list: List<Poster>, minRating: Int): List<Poster> {
        val kept = if (minRating <= 0) list else list.filter { (it.rating ?: 0.0) >= minRating }
        return when (this) {
            Listed -> kept
            Rating -> kept.sortedByDescending { it.rating ?: 0.0 }
            Year -> kept.sortedByDescending { it.year ?: 0 }
            Name -> kept.sortedBy { it.name.lowercase() }
        }
    }

    companion object {
        fun of(position: Int): VodSort = entries.getOrElse(position) { Listed }
    }
}

/** What a details page is showing. */
sealed interface DetailTarget {
    val id: Long
    data class Movie(override val id: Long) : DetailTarget
    data class Series(override val id: Long) : DetailTarget
}

/** One shelf: Movies or Series. Both behave the same, so they share this state. */
class Shelf(
    val kind: ContentKind,
    val categories: StateFlow<List<CategoryEntity>>,
    /** Null is "Recently added"; [CONTINUE] is what the viewer has started. */
    val category: MutableStateFlow<String?>,
    val posters: StateFlow<List<Poster>?>,
    /** True when the viewer has started something, so "Continue watching" is offered. */
    val hasContinue: StateFlow<Boolean>,
    /** Position in [VodSort]. */
    val sort: AppSettings.IntSetting,
    /** The lowest rating shown; 0 is any. */
    val minRating: AppSettings.IntSetting,
) {
    /** The poster last opened, so focus can return to it. */
    var lastOpened: Long? = null

    /** True from opening a details page until focus has been put back, or the tab was left. */
    var returnPending = false

    companion object {
        /** Stands in for a category id; no provider id starts with a NUL. */
        const val CONTINUE = "\u0000continue"
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class VodViewModel @Inject constructor(
    private val playback: Playback,
    private val catalogue: CatalogueRepository,
    private val vod: VodRepository,
    settings: AppSettings,
) : ViewModel() {
    private val profileId = playback.currentProfileId

    val movies = shelf(
        ContentKind.VOD, settings.movieSort, settings.movieMinRating,
        load = { id, category ->
            vod.movies(id, category).map { list -> list.map { Poster(it.streamId, it.name, it.poster, it.rating, null, it.year) } }
        },
        started = { id ->
            vod.moviesInProgress(id).map { list ->
                list.map {
                    val done = if (it.durationMs > 0) it.positionMs.toFloat() / it.durationMs else 0f
                    Poster(it.vod.streamId, it.vod.name, it.vod.poster, it.vod.rating, null, it.vod.year, done)
                }
            }
        },
    )
    val series = shelf(
        ContentKind.SERIES, settings.seriesSort, settings.seriesMinRating,
        load = { id, category ->
            vod.series(id, category).map { list -> list.map { Poster(it.seriesId, it.name, it.cover, it.rating, it.plot, it.year) } }
        },
        started = { id ->
            vod.seriesInProgress(id).map { list -> list.map { Poster(it.seriesId, it.name, it.cover, it.rating, it.plot, it.year) } }
        },
    )

    private fun shelf(
        kind: ContentKind,
        sort: AppSettings.IntSetting,
        minRating: AppSettings.IntSetting,
        load: (Long, String?) -> Flow<List<Poster>>,
        started: (Long) -> Flow<List<Poster>>,
    ): Shelf {
        val category = MutableStateFlow<String?>(null)
        val continuing = profileId.filterNotNull().flatMapLatest(started)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
        return Shelf(
            kind,
            profileId.filterNotNull().flatMapLatest { catalogue.categories(it, kind) }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList()),
            category,
            combine(profileId.filterNotNull(), category, ::Pair)
                .flatMapLatest { (id, c) ->
                    // What was started keeps its own order, the latest first, and is never filtered.
                    if (c == Shelf.CONTINUE) continuing
                    else combine(load(id, c), sort.flow, minRating.flow) { list, order, min ->
                        VodSort.of(order).arrange(list, min)
                    }.flowOn(Dispatchers.Default)
                }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null),
            continuing.map { !it.isNullOrEmpty() }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false),
            sort,
            minRating,
        )
    }

    // --- details ---

    class MovieInfo(val name: String, val poster: String?, val rating: Double?, val extension: String, val resumeMs: Long)
    class SeriesInfo(val name: String, val cover: String?, val rating: Double?, val plot: String?)

    private val _movie = MutableStateFlow<MovieInfo?>(null)
    val movie: StateFlow<MovieInfo?> = _movie
    private val _series = MutableStateFlow<SeriesInfo?>(null)
    val seriesInfo: StateFlow<SeriesInfo?> = _series
    private val _offline = MutableStateFlow(false)
    /** True when the provider could not be reached for the details being shown. */
    val offline: StateFlow<Boolean> = _offline
    private val target = MutableStateFlow<DetailTarget?>(null)

    val movieDetail: StateFlow<VodDetailEntity?> = combine(profileId, target, ::Pair)
        .flatMapLatest { (id, t) -> if (id != null && t is DetailTarget.Movie) vod.movieDetail(id, t.id) else flowOf(null) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val episodes: StateFlow<List<EpisodeEntity>> = combine(profileId, target, ::Pair)
        .flatMapLatest { (id, t) -> if (id != null && t is DetailTarget.Series) vod.episodes(id, t.id) else flowOf(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Shows what is cached at once and refreshes it from the provider in the background. */
    fun open(t: DetailTarget) {
        val id = profileId.value ?: return
        target.value = t
        _offline.value = false
        _movie.value = null
        _series.value = null
        viewModelScope.launch {
            when (t) {
                is DetailTarget.Movie -> {
                    val row = vod.movie(id, t.id) ?: return@launch
                    val resume = vod.progress(id, WatchProgress.MOVIE, t.id)?.positionMs ?: 0
                    _movie.value = MovieInfo(row.name, row.poster, row.rating, row.extension, resume)
                    _offline.value = !vod.refreshMovieDetail(id, t.id)
                }
                is DetailTarget.Series -> {
                    val row = vod.seriesItem(id, t.id) ?: return@launch
                    _series.value = SeriesInfo(row.name, row.cover, row.rating, row.plot)
                    _offline.value = !vod.refreshEpisodes(id, t.id)
                }
            }
        }
    }

    fun playMovie(streamId: Long, fromStart: Boolean) {
        val id = profileId.value ?: return
        val info = _movie.value ?: return
        viewModelScope.launch {
            if (fromStart) vod.clearProgress(id, WatchProgress.MOVIE, streamId)
            playback.playMovie(streamId, info.extension, info.name)
        }
    }

    fun playEpisode(episode: EpisodeEntity) {
        val name = _series.value?.name.orEmpty()
        playback.playEpisode(
            episode.episodeId, episode.extension, name,
            "S${episode.season} E${episode.episodeNum}  ${episode.title}",
        )
    }
}
