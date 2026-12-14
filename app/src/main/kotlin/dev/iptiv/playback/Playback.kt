package dev.iptiv.playback

import android.util.Log
import dev.iptiv.data.AppSettings
import dev.iptiv.data.ProviderFactory
import dev.iptiv.data.catalogue.CatalogueRepository
import dev.iptiv.data.catalogue.Lineup
import dev.iptiv.data.db.ChannelEntity
import dev.iptiv.data.profile.Profile
import dev.iptiv.data.profile.Who
import kotlinx.coroutines.flow.first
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
import android.net.Uri
import java.io.File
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
    private var who = Who()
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
    /** True while a viewer's last channel is being looked up, so nothing else picks one first. */
    private var restoring = false

    /** True while the app is on screen. */
    var visible = false
        private set

    private val _pendingSwitch = MutableStateFlow<(() -> Unit)?>(null)
    /**
     * Something the viewer asked for that would end the recording in progress, because the
     * account plays one stream at a time. Non-null while the screen is asking them to choose.
     */
    val pendingSwitch: StateFlow<(() -> Unit)?> = _pendingSwitch

    /** The channel on the live connection, whether or not it is what is on screen. */
    val liveChannelId: Long? get() = liveId

    val boundProfileId: Long? get() = profile?.id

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
                    id == null && !restoring && list.isNotEmpty() && _lineup.value == Lineup.All -> tune(list[0])
                    id != null -> list.firstOrNull { it.streamId == id }?.let { fresh ->
                        if (_shown.value?.streamId == id) _shown.value = fresh
                    }
                }
            }
        }
    }

    /**
     * Called as soon as the active profile and the viewer are known, and again when either
     * changes. Starts the viewer's last-watched channel at once.
     */
    fun bind(profile: Profile, who: Who) {
        if (this.profile == profile && this.who == who) return
        // Switching profile ends a recording made on the old one. A first bind does not:
        // a scheduled recording may have started before the app was opened. Nor does a
        // change of viewer: the recording is the household's.
        if (this.profile != null && this.profile != profile) engine.stopRecording()
        saveProgress()
        pendingZap?.cancel()
        this.profile = profile
        this.who = who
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

        val last = settings.lastChannel(profile.id, who.viewerId)
        val limited = who.filterId != 0L
        if (adoptRecording()) {
            // A recording is already downloading: that channel is what there is to watch,
            // unless this viewer may not. Then it carries on with nothing on screen.
            if (limited) scope.launch {
                val id = liveId
                if (id != null && repo.allowedChannel(profile.id, id) == null && this@Playback.who == who) {
                    engine.detach()
                    liveId = null
                    _shown.value = null
                    _nowPlaying.value = null
                }
            }
        } else if (last != null && !limited) {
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
        } else {
            // A limited viewer's channel is checked against what they may watch before a frame
            // of it is shown; a viewer with no last channel starts on the first one.
            engine.stop()
            restoring = true
            scope.launch {
                val channel = last?.let { repo.allowedChannel(profile.id, it.streamId) }
                restoring = false
                if (this@Playback.who != who || this@Playback.profile != profile || liveId != null) return@launch
                if (channel != null) tune(channel, Lineup.fromKey(last.lineupKey))
                else repo.channels(profile.id, Lineup.All).first().firstOrNull()?.let { tune(it, Lineup.All) }
            }
        }
        profileId.value = profile.id
        scope.launch { repo.account(profile.id).collect { _maxConnections.value = it?.maxConnections ?: 1 } }
    }

    val isLive: Boolean get() = _nowPlaying.value.let { it == null || it is NowPlaying.Live }

    /** [held] is true while the key auto-repeats: the banner follows at once, the stream after a pause. */
    fun zap(delta: Int, held: Boolean) = guarded {
        val list = channels.value
        if (list.isEmpty() || !isLive) return@guarded
        val from = list.indexOfFirst { it.streamId == (_shown.value?.streamId ?: liveId) }
        val next = list[if (from < 0) 0 else (from + delta).mod(list.size)]
        _shown.value = next
        pendingZap?.cancel()
        if (held) pendingZap = scope.launch {
            delay(HELD_ZAP_SETTLE_MS)
            commit(next)
        } else commit(next)
    }

    fun tune(channel: ChannelEntity, lineup: Lineup? = null) = guarded(channel.streamId) {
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
        scope.launch { repo.allowedChannel(id, target)?.let { tune(it) } }
        return true
    }

    fun playCatchup(channel: ChannelEntity, title: String, startUtc: Long, endUtc: Long) = guarded {
        val profile = profile ?: return@guarded
        val provider = provider ?: return@guarded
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

    fun playMovie(streamId: Long, extension: String, title: String) = guarded {
        playVideo(provider?.vodUrl(streamId, extension), title, null, WatchProgress.MOVIE, streamId)
    }

    fun playEpisode(episodeId: Long, extension: String, seriesName: String, episodeTitle: String) = guarded {
        playVideo(provider?.episodeUrl(episodeId, extension), seriesName, episodeTitle, WatchProgress.EPISODE, episodeId)
    }

    /** A recording is a file on this device, so it can play while another recording is being made. */
    fun playRecording(id: Long, file: File, title: String, channelName: String) =
        playVideo(Uri.fromFile(file).toString(), title, channelName, WatchProgress.RECORDING, id)

    /**
     * Runs [action] unless it would end a recording, in which case the viewer is asked first.
     * Tuning to the channel being recorded ([staysOn]) is always fine.
     */
    private fun guarded(staysOn: Long? = null, action: () -> Unit) {
        val recording = engine.recordingTag.value
        if (recording == null || recording == staysOn) action() else _pendingSwitch.value = action
    }

    /** The viewer chose to end the recording and carry on with what they asked for. */
    fun confirmSwitch() {
        val action = _pendingSwitch.value ?: return
        _pendingSwitch.value = null
        engine.stopRecording()
        action()
    }

    fun cancelSwitch() {
        _pendingSwitch.value = null
    }

    /**
     * Starts downloading [streamId] with nothing on screen, for a scheduled recording while
     * the app is not in use. Opening the app afterwards shows this channel.
     */
    fun capture(profile: Profile, streamId: Long) {
        val provider = if (this.profile == profile) provider else null
        if (this.profile == null || this.profile == profile) liveId = streamId
        engine.capture((provider ?: providers.create(profile)).liveUrl(streamId))
    }

    /** Frees the provider connection after a recording made with nothing on screen. */
    fun releaseIfHidden() {
        if (!visible) engine.stop()
    }

    /** Puts the channel being recorded on screen, using the download that is already running. */
    private fun adoptRecording(): Boolean {
        val profile = profile ?: return false
        val id = engine.recordingTag.value ?: return false
        if (!engine.attach()) return false
        liveId = id
        val known = _shown.value?.takeIf { it.streamId == id }
        _nowPlaying.value = known?.let { NowPlaying.Live(it) }
        scope.launch {
            val channel = repo.channel(profile.id, id)
            if (channel != null && liveId == id && engine.recordingTag.value == id) {
                _shown.value = channel
                _nowPlaying.value = NowPlaying.Live(channel)
            }
        }
        return true
    }

    private fun playVideo(url: String?, title: String, subtitle: String?, kind: String, itemId: Long) {
        val profile = profile ?: return
        url ?: return
        saveProgress()
        pendingZap?.cancel()
        scope.launch {
            val resumeAt = progress.resumePosition(profile.id, who.viewerId, kind, itemId)
            _nowPlaying.value = NowPlaying.Video(title, subtitle, kind, itemId)
            engine.play(url, live = false, positionMs = resumeAt)
        }
    }

    /** Leaves a movie or catch-up and goes back to the live channel. */
    fun returnToLive() {
        saveProgress()
        if (adoptRecording()) return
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
        visible = false
        stopped = true
        pendingZap?.cancel()
        saveProgress()
        _pendingSwitch.value = null
        // A recording carries on with the picture off; anything else frees the connection.
        if (engine.isRecording) engine.detach() else engine.stop()
    }

    fun onStart() {
        visible = true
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
        if (engine.recordingTag.value == channel.streamId) {
            // Coming back to the channel being recorded from one of its own saved files.
            _shown.value = channel
            adoptRecording()
            return
        }
        if (liveId != channel.streamId) previousId = liveId
        liveId = channel.streamId
        _nowPlaying.value = NowPlaying.Live(channel)
        engine.play(provider.liveUrl(channel.streamId))
        val viewerId = who.viewerId
        settings.saveLastChannel(profile.id, viewerId, channel.streamId, _lineup.value.key)
        watchedJob?.cancel()
        watchedJob = scope.launch {
            // Only channels actually watched, not ones zapped past, count as recent.
            delay(RECENT_AFTER_MS)
            repo.markWatched(profile.id, viewerId, channel.streamId)
        }
    }

    private fun saveProgress() {
        val profile = profile ?: return
        val video = _nowPlaying.value as? NowPlaying.Video ?: return
        val position = engine.positionMs()
        val duration = engine.durationMs()
        val viewerId = who.viewerId
        scope.launch { progress.save(profile.id, viewerId, video.kind, video.itemId, position, duration) }
    }

    private companion object {
        const val TAG = "BigClassic"
        const val HELD_ZAP_SETTLE_MS = 180L
        const val RECENT_AFTER_MS = 10_000L
    }
}
