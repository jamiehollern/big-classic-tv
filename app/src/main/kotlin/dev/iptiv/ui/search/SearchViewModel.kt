package dev.iptiv.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.iptiv.data.catalogue.CatalogueRepository
import dev.iptiv.data.db.ChannelEntity
import dev.iptiv.data.db.ProgrammeHit
import dev.iptiv.data.epg.EpgRepository
import dev.iptiv.data.vod.VodRepository
import dev.iptiv.playback.Playback
import dev.iptiv.ui.vod.Poster
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

class SearchResults(
    val query: String = "",
    val channels: List<ChannelEntity> = emptyList(),
    val programmes: List<ProgrammeHit> = emptyList(),
    val movies: List<Poster> = emptyList(),
    val series: List<Poster> = emptyList(),
) {
    val isEmpty get() = channels.isEmpty() && programmes.isEmpty() && movies.isEmpty() && series.isEmpty()
}

/** Search runs only against the local database, so results follow typing. */
@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val playback: Playback,
    private val catalogue: CatalogueRepository,
    private val epg: EpgRepository,
    private val vod: VodRepository,
) : ViewModel() {
    val query = MutableStateFlow("")

    val results: StateFlow<SearchResults> = query
        .debounce(TYPING_PAUSE_MS)
        .mapLatest { raw ->
            val text = raw.trim()
            val id = playback.currentProfileId.value
            if (id == null || text.length < MIN_LENGTH) SearchResults(text)
            else coroutineScope {
                val channels = async { catalogue.searchChannels(id, text, 12) }
                val programmes = async { epg.search(id, text, 12) }
                val movies = async { vod.searchMovies(id, text, 18) }
                val series = async { vod.searchSeries(id, text, 18) }
                SearchResults(
                    text, channels.await(), programmes.await(),
                    movies.await().map { Poster(it.streamId, it.name, it.poster, it.rating, null) },
                    series.await().map { Poster(it.seriesId, it.name, it.cover, it.rating, it.plot) },
                )
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SearchResults())

    fun watch(channel: ChannelEntity) = playback.tune(channel)

    fun watch(hit: ProgrammeHit, then: () -> Unit) {
        val id = playback.currentProfileId.value ?: return
        viewModelScope.launch {
            catalogue.channel(id, hit.streamId)?.let {
                playback.tune(it)
                then()
            }
        }
    }

    private companion object {
        const val TYPING_PAUSE_MS = 120L
        const val MIN_LENGTH = 2
    }
}
