package dev.iptiv.playback

import android.util.Log
import dev.iptiv.data.AppSettings
import dev.iptiv.data.ProviderFactory
import dev.iptiv.data.catalogue.CatalogueRepository
import dev.iptiv.data.catalogue.Lineup
import dev.iptiv.data.db.ChannelEntity
import dev.iptiv.data.profile.Profile
import dev.iptiv.player.PlayerEngine
import dev.iptiv.provider.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

sealed interface NowPlaying {
    data class Live(val channel: ChannelEntity) : NowPlaying

    /** A past programme from the provider's archive. Times are epoch seconds. */
    data class Catchup(val channel: ChannelEntity, val title: String, val startUtc: Long, val endUtc: Long) : NowPlaying

    /** A movie or an episode. [kind] and [itemId] key the saved position. */
    data class Video(val title: String, val subtitle: String?, val kind: String, val itemId: Long) : NowPlaying
}

/**
 * What is on screen and how the remote moves through channels. One instance for the
 * app, shared by the player screen, the guide and the movie screens. Main thread only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class Playback @Inject constructor(
    private val repo: CatalogueRepository,
    private val providers: ProviderFactory,
    private val settings: AppSettings,
    private val progress: WatchProgress,
    val engine: PlayerEngine,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var profile: Profile? = null
    private var provider: Provider? = null
    private val profileId = MutableStateFlow<Long?>(null)
    val currentProfileId: StateFlow<Long?> = profileId

    private val _lineup = MutableStateFlow<Lineup>(Lineup.All)
    val lineup: StateFlow<Lineup> = _lineup

    /** The channels Up/Down zap through. */
    val channels: StateFlow<List<ChannelEntity>> =
        combine(profileId.filterNotNull(), _lineup, ::Pair)
            .flatMapLatest { (id, lineup) -> repo.channels(id, lineup) }
            .stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val _nowPlaying = MutableStateFlow<NowPlaying?>(null)
    val nowPlaying: StateFlow<NowPlaying?> = _nowPlaying

    /** The live channel the banner shows. Runs ahead of [nowPlaying] while a zap key is held. */
    private val _shown = MutableStateFlow<ChannelEntity?>(null)
    val shownChannel: StateFlow<ChannelEntity?> = _shown

    private val _maxConnections = MutableStateFlow(1)
    val maxConnections: StateFlow<Int> = _maxConnections

    private var liveId: Long? = null
    private var previousId: Long? = null
    private var pendingZap: Job? = null
    private var watchedJob: Job? = null
    private var stopped = false

    init {
        scope.launch {
            engine.stats.collect { stats ->
                stats.zapMs?.let { Log.i(TAG, "first frame after ${it}ms ${stats.width}x${stats.height} ${stats.videoDecoder}") }
            }
        }
        scope.launch { engine.state.collect { Log.i(TAG, "state ${it::class.simpleName}") } }
        scope.launch { settings.timeshiftMb.flow.collect { engine.timeshiftMaxBytes = it * 1024L * 1024L } }
        scope.launch {
            channels.collect { list ->
                val id = liveId
                when {
                    // First run: nothing watched yet, so start on the first channel.
                    id == null && list.isNotEmpty() && _lineup.value == Lineup.All -> tune(list[0])
                    id != null -> list.firstOrNull { it.streamId == id }?.let { fresh ->
                        if (_shown.value?.streamId == id) _shown.value = fresh
                    }
                }
            }
        }
    }

    /** Called as soon as the active profile is known. Starts the last-watched channel at once. */
    fun bind(profile: Profile) {
        if (this.profile == profile) return
        this.profile = profile
        val provider = providers.create(profile).also { this.provider = it }
        engine.config = engine.config.copy(
            startBufferMs = settings.startBufferMs.value,
            rebufferMs = settings.rebufferMs.value,
        )
        engine.warmUp(provider.origin)
        liveId = null
        previousId = null
        _shown.value = null
        _nowPlaying.value = null

        val last = settings.lastChannel(profile.id)
        if (last != null) {
            // Play before Room has answered: the URL only needs the id.
            _lineup.value = Lineup.fromKey(last.lineupKey)
            liveId = last.streamId
            engine.play(provider.liveUrl(last.streamId))
            scope.launch {
                val channel = repo.channel(profile.id, last.streamId)
                if (channel != null && liveId == channel.streamId) {
                    _shown.value = channel
                    _nowPlaying.value = NowPlaying.Live(channel)
                }
            }
        }
        profileId.value = profile.id
        scope.launch { repo.account(profile.id).collect { _maxConnections.value = it?.maxConnections ?: 1 } }
    }

    val isLive: Boolean get() = _nowPlaying.value.let { it == null || it is NowPlaying.Live }

    /** [held] is true while the key auto-repeats: the banner follows at once, the stream after a pause. */
    fun zap(delta: Int, held: Boolean) {
        val list = channels.value
        if (list.isEmpty() || !isLive) return
        val from = list.indexOfFirst { it.streamId == (_shown.value?.streamId ?: liveId) }
        val next = list[if (from < 0) 0 else (from + delta).mod(list.size)]
        _shown.value = next
        pendingZap?.cancel()
        if (held) pendingZap = scope.launch {
            delay(HELD_ZAP_SETTLE_MS)
            commit(next)
        } else commit(next)
    }

    fun tune(channel: ChannelEntity, lineup: Lineup? = null) {
        lineup?.let { _lineup.value = it }
        pendingZap?.cancel()
        _shown.value = channel
        commit(channel)
    }

    /** Returns false when there is no such channel number. */
    suspend fun tuneNumber(number: Int): Boolean {
        val id = profile?.id ?: return false
        val channel = repo.channelByNumber(id, number) ?: return false
        tune(channel, if (channels.value.any { it.streamId == channel.streamId }) null else Lineup.All)
        return true
    }

    /** Swaps to the channel watched before this one. Returns false when there is none. */
    fun previous(): Boolean {
        val id = profile?.id ?: return false
        val target = previousId ?: return false
        scope.launch { repo.channel(id, target)?.let { tune(it) } }
        return true
    }

    fun playCatchup(channel: ChannelEntity, title: String, startUtc: Long, endUtc: Long) {
        val profile = profile ?: return
        val provider = provider ?: return
        saveProgress()
        pendingZap?.cancel()
        scope.launch {
            val zone = repo.accountNow(profile.id)?.serverTimezone
                ?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()
            val minutes = ((endUtc - startUtc) / 60).toInt().coerceAtLeast(1)
            _nowPlaying.value = NowPlaying.Catchup(channel, title, startUtc, endUtc)
            engine.play(provider.catchupUrl(channel.streamId, startUtc, minutes, zone), live = false)
        }
    }

    fun playMovie(streamId: Long, extension: String, title: String) =
        playVideo(provider?.vodUrl(streamId, extension), title, null, WatchProgress.MOVIE, streamId)

    fun playEpisode(episodeId: Long, extension: String, seriesName: String, episodeTitle: String) =
        playVideo(provider?.episodeUrl(episodeId, extension), seriesName, episodeTitle, WatchProgress.EPISODE, episodeId)

    private fun playVideo(url: String?, title: String, subtitle: String?, kind: String, itemId: Long) {
        val profile = profile ?: return
        url ?: return
        saveProgress()
        pendingZap?.cancel()
        scope.launch {
            val resumeAt = progress.resumePosition(profile.id, kind, itemId)
            _nowPlaying.value = NowPlaying.Video(title, subtitle, kind, itemId)
            engine.play(url, live = false, positionMs = resumeAt)
        }
    }

    /** Leaves a movie or catch-up and goes back to the live channel. */
    fun returnToLive() {
        saveProgress()
        val provider = provider ?: return
        val id = liveId
        val channel = _shown.value
        if (id == null) {
            engine.stop()
            _nowPlaying.value = null
            return
        }
        _nowPlaying.value = channel?.let { NowPlaying.Live(it) }
        engine.play(provider.liveUrl(id))
    }

    /** App left the screen: free the provider connection. */
    fun onStop() {
        stopped = true
        pendingZap?.cancel()
        saveProgress()
        engine.stop()
    }

    fun onStart() {
        if (!stopped) return
        stopped = false
        // Movies do not auto-resume after the app was left; live TV does.
        returnToLive()
    }

    private fun commit(channel: ChannelEntity) {
        val profile = profile ?: return
        val provider = provider ?: return
        if (channel.streamId == liveId && _nowPlaying.value is NowPlaying.Live) return
        saveProgress()
        if (liveId != channel.streamId) previousId = liveId
        liveId = channel.streamId
        _nowPlaying.value = NowPlaying.Live(channel)
        engine.play(provider.liveUrl(channel.streamId))
        settings.saveLastChannel(profile.id, channel.streamId, _lineup.value.key)
        watchedJob?.cancel()
        watchedJob = scope.launch {
            // Only channels actually watched, not ones zapped past, count as recent.
            delay(RECENT_AFTER_MS)
            repo.markWatched(profile.id, channel.streamId)
        }
    }

    private fun saveProgress() {
        val profile = profile ?: return
        val video = _nowPlaying.value as? NowPlaying.Video ?: return
        val position = engine.positionMs()
        val duration = engine.durationMs()
        scope.launch { progress.save(profile.id, video.kind, video.itemId, position, duration) }
    }

    private companion object {
        const val TAG = "BigClassic"
        const val HELD_ZAP_SETTLE_MS = 180L
        const val RECENT_AFTER_MS = 10_000L
    }
}
