package dev.iptiv.ui.guide

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.iptiv.data.AppSettings
import dev.iptiv.data.catalogue.CatalogueRepository
import dev.iptiv.data.catalogue.Lineup
import dev.iptiv.data.db.CategoryEntity
import dev.iptiv.data.db.ChannelEntity
import dev.iptiv.data.db.SyncKind
import dev.iptiv.data.epg.EpgRepository
import dev.iptiv.playback.NowPlaying
import dev.iptiv.playback.Playback
import dev.iptiv.playback.Recorder
import dev.iptiv.data.db.RecordingEntity
import dev.iptiv.data.db.RecordingStatus
import dev.iptiv.provider.ContentKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class GuideViewModel @Inject constructor(
    private val playback: Playback,
    private val repo: CatalogueRepository,
    private val epg: EpgRepository,
    private val settings: AppSettings,
    private val recorder: Recorder,
) : ViewModel() {
    val state = GuideState(System.currentTimeMillis() / 1000)

    private val profileId: StateFlow<Long?> = playback.currentProfileId
    private val _lineup = MutableStateFlow(playback.lineup.value)
    /** The list being browsed. It becomes the zapping lineup only when a channel is picked from it. */
    val lineup: StateFlow<Lineup> = _lineup

    val categories: StateFlow<List<CategoryEntity>> = profileId.filterNotNull()
        .flatMapLatest { repo.categories(it, ContentKind.LIVE) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val pending = HashSet<String>()
    private var loadJob: Job? = null
    private var pendingFocusId: Long? = playback.shownChannel.value?.streamId

    init {
        // The lineup being browsed. The playback lineup is already in memory, so opening is instant.
        if (_lineup.value == playback.lineup.value && playback.channels.value.isNotEmpty()) {
            state.setChannels(playback.channels.value, pendingFocusId)
            ensureLoaded()
        }
        viewModelScope.launch {
            combine(profileId.filterNotNull(), _lineup, ::Pair)
                .flatMapLatest { (id, lineup) -> repo.channels(id, lineup) }
                .collect { list ->
                    val keep = pendingFocusId ?: state.focusedChannel?.streamId
                    pendingFocusId = null
                    state.setChannels(list, keep)
                    ensureLoaded()
                }
        }
        viewModelScope.launch {
            profileId.filterNotNull().flatMapLatest { repo.favouriteIds(it) }.collect { state.favourites = it.toHashSet() }
        }
        viewModelScope.launch {
            playback.nowPlaying.collect { state.playingId = (it as? NowPlaying.Live)?.channel?.streamId ?: -1L }
        }
        viewModelScope.launch {
            profileId.filterNotNull().flatMapLatest { recorder.list(it) }.collect { list ->
                planned = list.filter { it.status == RecordingStatus.SCHEDULED || it.status == RecordingStatus.RECORDING }
                state.recordings = planned.map { GuideState.recordingKey(it.streamId, it.startUtc) }.sorted().toLongArray()
            }
        }
        // A finished guide refresh invalidates everything loaded.
        viewModelScope.launch {
            profileId.filterNotNull()
                .flatMapLatest { repo.syncState(it, SyncKind.EPG) }
                .map { it?.lastSuccessAt }
                .distinctUntilChanged()
                .collectLatest {
                    state.rows.clear()
                    pending.clear()
                    state.dataVersion++
                    ensureLoaded()
                }
        }
        viewModelScope.launch {
            while (true) {
                delay(20_000)
                val now = System.currentTimeMillis() / 1000
                val wasOnNow = state.anchor in (state.now - 60)..(state.now + 60)
                state.now = now
                state.windowStart = now - settings.epgPastHours.value * 3600L
                state.windowEnd = now + settings.epgFutureHours.value * 3600L
                if (wasOnNow && state.isSettled) state.resetToNow()
            }
        }
        state.windowStart = state.now - settings.epgPastHours.value * 3600L
        state.windowEnd = state.now + settings.epgFutureHours.value * 3600L
    }

    /** Called when the guide is opened: focus the channel being watched, on now. */
    fun onOpened() {
        state.now = System.currentTimeMillis() / 1000
        val watching = playback.shownChannel.value?.streamId
        if (_lineup.value != playback.lineup.value) {
            pendingFocusId = watching
            _lineup.value = playback.lineup.value
        } else if (watching != null) state.focusOn(watching)
        state.resetToNow()
        ensureLoaded()
    }

    fun browse(lineup: Lineup) {
        if (_lineup.value == lineup) return
        pendingFocusId = playback.shownChannel.value?.streamId
        _lineup.value = lineup
    }

    /** Loads programmes for the rows around focus that are not in memory yet. */
    fun ensureLoaded() {
        val id = profileId.value ?: return
        val channels = state.channels
        if (channels.isEmpty()) return
        val from = (state.focusRow - LOAD_RADIUS).coerceAtLeast(0)
        val to = (state.focusRow + LOAD_RADIUS).coerceAtMost(channels.size - 1)
        val wanted = ArrayList<String>()
        for (i in from..to) {
            val key = channels[i].epgChannelId?.lowercase() ?: continue
            if (key !in state.rows && pending.add(key)) wanted += key
        }
        if (wanted.isEmpty()) return
        val windowStart = state.windowStart
        val windowEnd = state.windowEnd
        viewModelScope.launch {
            val loaded = epg.programmes(id, wanted, windowStart, windowEnd)
            if (state.rows.size > MAX_ROWS_IN_MEMORY) trim()
            for (key in wanted) {
                state.rows[key] = loaded[key]?.let(RowData::of) ?: RowData.EMPTY
                pending.remove(key)
            }
            state.dataVersion++
        }
    }

    private fun trim() {
        val keep = HashSet<String>()
        val channels = state.channels
        val from = (state.focusRow - 2 * LOAD_RADIUS).coerceAtLeast(0)
        val to = (state.focusRow + 2 * LOAD_RADIUS).coerceAtMost(channels.size - 1)
        for (i in from..to) channels[i].epgChannelId?.lowercase()?.let(keep::add)
        state.rows.keys.retainAll(keep)
    }

    private var planned: List<RecordingEntity> = emptyList()

    /** The planned recording of [cell]'s programme, if there is one. */
    fun plannedFor(cell: FocusedCell): RecordingEntity? =
        planned.firstOrNull { it.streamId == cell.channel.streamId && it.startUtc == cell.startUtc }

    /** The focused cell when it is a programme that has not started: OK offers to record it instead of tuning. */
    fun upcoming(): FocusedCell? = state.focusedCell()?.takeIf { it.hasProgramme && it.startUtc > state.now }

    /** Plans a recording of [cell]; [onProblem] gets a message when it can't be planned. */
    fun record(cell: FocusedCell, onProblem: (String) -> Unit) {
        val id = profileId.value ?: return
        viewModelScope.launch {
            recorder.schedule(id, cell.channel, cell.title.orEmpty(), cell.startUtc, cell.endUtc)?.let(onProblem)
        }
    }

    fun cancelRecording(recording: RecordingEntity) = recorder.remove(recording)

    /** Tunes to the focused cell's channel whatever the programme. */
    fun watchChannel() {
        val cell = state.focusedCell() ?: return
        playback.tune(cell.channel, _lineup.value)
    }

    /** OK on the focused cell. Returns true when playback started and the guide should close. */
    fun activate(): Boolean {
        val cell = state.focusedCell() ?: return false
        val now = state.now
        if (cell.hasProgramme && cell.endUtc <= now && cell.channel.hasArchive) {
            playback.playCatchup(cell.channel, cell.title.orEmpty(), cell.startUtc, cell.endUtc)
        } else {
            playback.tune(cell.channel, _lineup.value)
        }
        return true
    }

    fun toggleFavourite() {
        val id = profileId.value ?: return
        val channel = state.focusedChannel ?: return
        viewModelScope.launch { repo.toggleFavourite(id, channel.streamId) }
    }

    private companion object {
        const val LOAD_RADIUS = 40
        const val MAX_ROWS_IN_MEMORY = 600
    }
}
