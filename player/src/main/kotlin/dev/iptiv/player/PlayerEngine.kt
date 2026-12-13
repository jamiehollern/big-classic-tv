package dev.iptiv.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import dagger.Lazy
import dev.iptiv.player.timeshift.LiveBuffer
import dev.iptiv.player.timeshift.RoutingDataSource
import dev.iptiv.player.timeshift.TimeshiftDataSource
import java.io.File
import java.io.InputStream
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one ExoPlayer for the whole app. Channels change by swapping the media
 * item; the player, its decoders' surface and its HTTP connection pool live on.
 * Main thread only.
 */
@Singleton
class PlayerEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val httpClient: Lazy<OkHttpClient>,
) {
    /** Read when the player is first built. */
    var config: PlayerConfig = PlayerConfig()
    private val retry = RetryPolicy()
    private val handler = Handler(Looper.getMainLooper())
    /** For things that must not be swept away with the playback timeouts on [handler]. */
    private val events = Handler(Looper.getMainLooper())

    private val _state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
    val state: StateFlow<PlaybackState> = _state
    private val _stats = MutableStateFlow(PlayerStats())
    val stats: StateFlow<PlayerStats> = _stats

    val player: ExoPlayer by lazy(LazyThreadSafetyMode.NONE) { build() }
    private var playerBuilt = false

    private val _recordingTag = MutableStateFlow<Long?>(null)
    /** The caller's own label for the recording in progress (the channel's stream id); null when there is none. */
    val recordingTag: StateFlow<Long?> = _recordingTag
    val isRecording: Boolean get() = _recordingTag.value != null
    private var recordingEnd: ((bytes: Long, problem: String?) -> Unit)? = null

    /**
     * Disk the live pause buffer may use, in bytes. 0 turns it off, and live TV then
     * plays straight from the network with no pause or rewind. Read on each channel change.
     */
    var timeshiftMaxBytes = 0L

    private var url: String? = null
    /** The live stream the buffer is downloading, kept while a saved file plays over a recording. */
    private var liveUrl: String? = null
    private var live = true
    private var buffer: LiveBuffer? = null
    private var buffers = 0
    private var items = 0
    /** Where the next start reads the buffer from; -1 means the live edge. */
    private var startOffset = -1L
    /** When the data at the start of the current item arrived. */
    private var startMarkMs = 0L
    /** True once the viewer has paused or rewound: playback is deliberately behind live. */
    private var shifted = false
    /** How far playback normally trails the download when watching live. */
    private var naturalLagMs = 0L
    private var resumeAtMs = 0L
    private var failures = 0
    private var startedAt = 0L

    private val _scanSpeed = MutableStateFlow(0)
    /**
     * Rewind or fast forward in progress: the picture is held while the position moves at
     * this many times real time, negative for rewind. 0 when not searching.
     */
    val scanSpeed: StateFlow<Int> = _scanSpeed
    /** Where the search was, and when, the last time its speed changed. */
    private var scanBaseMs = 0L
    private var scanBaseAt = 0L
    private var scanWasPaused = false
    private var scanWasShifted = false
    /** Where the picture was when the search began, to go back to if it is cancelled. */
    private var scanOriginMs = 0L
    /** True once the search has put a still on screen, so the picture is no longer where it was. */
    private var stillShown = false
    /** A still has been asked for and its frame has not been drawn yet. */
    private var stillPending = false
    private var stillAtMs = 0L
    private var stillRequestedAt = 0L
    private var stillsDrawn = 0
    private var scanStartedAt = 0L
    private var firstFrame = false

    /** Opens DNS, TCP and TLS to the provider ahead of the first request. [origin] has no credentials. */
    fun warmUp(origin: String) {
        val request = runCatching { Request.Builder().url(origin).head().build() }.getOrNull() ?: return
        httpClient.get().newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = Unit
            override fun onResponse(call: Call, response: Response) = response.close()
        })
    }

    /**
     * [live] streams never end and restart from the live edge on failure. Anything else
     * (movie, episode, catch-up) starts at [positionMs] and resumes where it failed.
     */
    fun play(url: String, live: Boolean = true, positionMs: Long = 0) {
        this.url = url
        this.live = live
        resumeAtMs = positionMs
        failures = 0
        _stats.update { it.copy(zapMs = null, droppedFrames = 0, failures = 0) }
        _state.value = PlaybackState.Loading
        // A saved file played while a recording runs leaves the recording's download alone.
        // The caller makes sure such a file is local: a second network stream is not allowed.
        if (live || !isRecording) closeBuffer()
        if (live) {
            liveUrl = url
            if (timeshiftMaxBytes > 0) openBuffer(url, timeshiftMaxBytes)
        }
        start()
    }

    private fun openBuffer(url: String, maxBytes: Long) {
        buffer = LiveBuffer(
            dir = File(timeshiftDir, (++buffers).toString()),
            maxBytes = maxBytes,
            source = HttpSource(streamClient, url),
        ).also { it.start() }
    }

    /** Closing the buffer also ends a recording being made from it. */
    private fun closeBuffer() {
        recordingEnd = null
        _recordingTag.value = null
        buffer?.close()
        buffer = null
        shifted = false
        startOffset = -1
        naturalLagMs = 0
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
        clearScan()
        url = null
        liveUrl = null
        closeBuffer()
        stopPlayer()
        _state.value = PlaybackState.Idle
    }

    private fun stopPlayer() {
        // Recording with nothing on screen never builds the player; don't build it just to stop it.
        if (!playerBuilt) return
        player.stop()
        player.clearMediaItems()
    }

    /**
     * Downloads a live stream with nothing on screen, so it can be recorded while the app
     * is not in use. [attach] puts it on screen later.
     */
    fun capture(url: String) {
        handler.removeCallbacksAndMessages(null)
        closeBuffer()
        stopPlayer()
        this.url = url
        liveUrl = url
        live = true
        _state.value = PlaybackState.Idle
        openBuffer(url, timeshiftMaxBytes.coerceAtLeast(MIN_CAPTURE_BYTES))
    }

    /** Takes the picture off the screen but keeps downloading, for a recording that must carry on. */
    fun detach() {
        handler.removeCallbacksAndMessages(null)
        clearScan()
        stopPlayer()
        _state.value = PlaybackState.Idle
    }

    /** Shows the live stream that is already downloading. False when there is none. */
    fun attach(): Boolean {
        val liveUrl = liveUrl
        if (buffer == null || liveUrl == null) return false
        url = liveUrl
        live = true
        shifted = false
        startOffset = -1
        failures = 0
        _stats.update { it.copy(zapMs = null, droppedFrames = 0, failures = 0) }
        _state.value = PlaybackState.Loading
        start()
        return true
    }

    /**
     * Copies the live stream into [file] from now until [stopRecording], a channel change,
     * [maxBytes], or the disk running low. [onEnd] is called on the main thread, once, however
     * it ends. Returns false when there is no live stream to record.
     */
    fun startRecording(tag: Long, file: File, maxBytes: Long, onEnd: (bytes: Long, problem: String?) -> Unit): Boolean {
        val liveUrl = liveUrl ?: return false
        if (buffer == null) {
            // Live pause is switched off: route the stream through a small buffer so there is
            // something to copy from. The picture restarts once.
            if (!live) return false
            // Let go of the player's own connection first: the account allows only one.
            stopPlayer()
            openBuffer(liveUrl, MIN_CAPTURE_BYTES)
            start()
        }
        val buffer = buffer ?: return false
        val started = buffer.copyTo(file, maxBytes, RECORDING_MIN_FREE_BYTES) { bytes, problem ->
            events.post {
                if (recordingEnd === onEnd) {
                    recordingEnd = null
                    _recordingTag.value = null
                }
                onEnd(bytes, problem)
            }
        }
        if (!started) return false
        recordingEnd = onEnd
        _recordingTag.value = tag
        return true
    }

    /** Ends the recording now. [isRecording] is false as soon as this returns. */
    fun stopRecording() {
        if (!isRecording) return
        recordingEnd = null
        _recordingTag.value = null
        buffer?.stopCopy()
    }

    /** Bytes of the recording in progress written so far. */
    fun recordedBytes(): Long = buffer?.copiedBytes ?: 0L

    /** Milliseconds of media buffered ahead of the playhead. */
    fun bufferedMs(): Long = player.totalBufferedDuration

    fun positionMs(): Long = player.currentPosition.coerceAtLeast(0)

    /** The position to show on screen: where a rewind or fast forward has got to, or else [positionMs]. */
    fun shownPositionMs(): Long = if (!live && _scanSpeed.value != 0) scanTargetMs() else positionMs()

    /** 0 when unknown. */
    fun durationMs(): Long = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0

    val isPaused: Boolean get() = !player.playWhenReady

    fun togglePause() {
        if (live && buffer == null) return
        if (live && player.playWhenReady) shifted = true
        player.playWhenReady = !player.playWhenReady
    }

    /** True when live TV can be paused and rewound. */
    val canTimeshift: Boolean get() = live && buffer != null

    /** True while live TV is paused or playing from behind the live edge. */
    val isTimeshifted: Boolean get() = live && buffer != null && shifted

    /** When what is on screen was broadcast, in wall-clock milliseconds. */
    private fun playheadMs(): Long = startMarkMs + player.currentPosition.coerceAtLeast(0)

    /** The paused or rewound live picture, for the on-screen bar. Null when live TV can't be rewound. */
    fun liveTimeline(): LiveTimeline? {
        val buffer = buffer ?: return null
        if (!live) return null
        val liveMs = buffer.liveMs()
        val raw = (if (_scanSpeed.value != 0) scanTargetMs() else playheadMs()).coerceAtMost(liveMs)
        if (!shifted && player.isPlaying) naturalLagMs = liveMs - raw
        // The provider sends a few seconds ahead, so even live playback trails the download.
        // That gap is not the viewer's doing and is left out of what they are shown.
        val playMs = (raw + naturalLagMs).coerceAtMost(liveMs)
        return LiveTimeline(
            startMs = buffer.oldestMs(),
            playMs = playMs,
            liveMs = liveMs,
            behindMs = if (shifted) liveMs - playMs else 0,
            paused = !player.playWhenReady,
        )
    }

    /** Back to the live edge after pausing or rewinding. */
    fun goLive() {
        if (buffer == null || !live) return
        shifted = false
        startOffset = -1
        start()
    }

    private fun seekLiveBy(deltaMs: Long) {
        val buffer = buffer ?: return
        if (deltaMs > 0 && !shifted) return
        val target = playheadMs() + deltaMs
        if (deltaMs > 0 && target >= buffer.liveMs() - naturalLagMs - LIVE_EDGE_SNAP_MS) return goLive()
        shifted = true
        startOffset = buffer.offsetAt(target.coerceAtLeast(buffer.oldestMs()))
        start()
    }

    fun seekBy(deltaMs: Long) {
        if (_scanSpeed.value != 0) {
            // Searching: move the search, not the picture.
            scanBaseMs = scanTargetMs() + deltaMs
            scanBaseAt = SystemClock.elapsedRealtime()
            return
        }
        if (live) return seekLiveBy(deltaMs)
        if (!player.isCurrentMediaItemSeekable) return
        val target = (player.currentPosition + deltaMs).coerceAtLeast(0)
        player.seekTo(if (durationMs() > 0) target.coerceAtMost(durationMs() - VIDEO_END_MARGIN_MS) else target)
    }

    /**
     * Rewind ([direction] -1) or fast forward (+1). The picture is held and the position moves
     * at 1x; each further call in the same direction is the next of [SCAN_SPEEDS], and a call
     * in the other direction turns round at 1x. [endScan] plays from wherever it has got to.
     * Nothing here can be played backwards or fast with hardware decoding, so the picture
     * follows as a run of stills.
     */
    fun scan(direction: Int) {
        val current = _scanSpeed.value
        if (current == 0) {
            if (scanBounds() == null) return
            // Watching live, there is nothing ahead to fast forward into.
            if (live && direction > 0 && !shifted) return
            scanBaseMs = if (live) playheadMs() else positionMs()
            scanOriginMs = scanBaseMs
            stillAtMs = scanBaseMs
            stillShown = false
            stillPending = false
            stillsDrawn = 0
            scanStartedAt = SystemClock.elapsedRealtime()
            scanWasPaused = !player.playWhenReady
            scanWasShifted = shifted
            if (live) shifted = true
            player.playWhenReady = false
        } else {
            scanBaseMs = scanTargetMs()
        }
        scanBaseAt = SystemClock.elapsedRealtime()
        val faster = SCAN_SPEEDS.firstOrNull { it > kotlin.math.abs(current) } ?: SCAN_SPEEDS.last()
        _scanSpeed.value = direction * if (current == 0 || (current > 0) != (direction > 0)) SCAN_SPEEDS.first() else faster
        events.removeCallbacks(scanTick)
        events.postDelayed(scanTick, SCAN_TICK_MS)
    }

    /** Ends a rewind or fast forward: [play] from where it got to, or carry on from where the picture was. */
    fun endScan(play: Boolean) {
        if (_scanSpeed.value == 0) return
        val bounds = scanBounds()
        val target = scanTargetMs()
        val moved = stillShown
        if (moved) Log.i("BigClassic", "search: $stillsDrawn stills in ${SystemClock.elapsedRealtime() - scanStartedAt}ms")
        clearScan()
        val buffer = if (live) buffer else null
        if (!play || bounds == null) {
            // Stills moved the picture: put it back where it was.
            if (moved) when {
                !live -> player.seekTo(scanOriginMs)
                buffer == null -> Unit
                !scanWasShifted -> goLive()
                else -> {
                    startOffset = buffer.offsetAt(scanOriginMs.coerceAtLeast(buffer.oldestMs()))
                    start()
                }
            }
            player.playWhenReady = !scanWasPaused
            return
        }
        when {
            !live -> {
                player.seekTo(target)
                player.playWhenReady = true
            }
            buffer == null -> Unit
            target >= bounds.last -> goLive()
            else -> {
                startOffset = buffer.offsetAt(target)
                start()
            }
        }
    }

    /** The earliest and latest positions a search may reach; null when what is playing can't be searched. */
    private fun scanBounds(): LongRange? {
        if (live) {
            val buffer = buffer ?: return null
            val newest = buffer.liveMs() - naturalLagMs - LIVE_EDGE_SNAP_MS
            val oldest = buffer.oldestMs()
            return oldest..newest.coerceAtLeast(oldest)
        }
        val duration = durationMs()
        if (duration <= VIDEO_END_MARGIN_MS || !player.isCurrentMediaItemSeekable) return null
        return 0L..duration - VIDEO_END_MARGIN_MS
    }

    private fun scanTargetMs(): Long {
        val moved = (SystemClock.elapsedRealtime() - scanBaseAt) * _scanSpeed.value
        val bounds = scanBounds() ?: return scanBaseMs
        return (scanBaseMs + moved).coerceIn(bounds.first, bounds.last)
    }

    private fun clearScan() {
        events.removeCallbacks(scanTick)
        _scanSpeed.value = 0
        if (stillShown) player.setSeekParameters(SeekParameters.DEFAULT)
        stillShown = false
        stillPending = false
    }

    /** Live TV played straight from the network can't be searched at all, so it has no stills either. */
    private val stillsAllowed: Boolean get() = !live || buffer != null

    /**
     * A still from the provider is a new request, made after the last one was closed, so the
     * account's one stream is never exceeded; they are paced so the provider is not hammered.
     */
    private val stillEveryMs: Long
        get() = if (live || url?.startsWith("file:") == true) STILL_EVERY_MS else STILL_EVERY_NETWORK_MS

    /**
     * Puts the frame at [target] on screen without playing. One at a time: the next is asked
     * for only once the last has been drawn, so a slow decoder just means fewer stills.
     */
    private fun showStill(target: Long) {
        if (!stillsAllowed) return
        val now = SystemClock.elapsedRealtime()
        if (stillPending && now - stillRequestedAt < STILL_TIMEOUT_MS) return
        if (now - stillRequestedAt < stillEveryMs) return
        if (kotlin.math.abs(target - stillAtMs) < STILL_MIN_MOVE_MS) return
        stillPending = true
        stillShown = true
        stillAtMs = target
        stillRequestedAt = now
        val buffer = if (live) buffer else null
        if (buffer != null) {
            val offset = buffer.offsetAt(target)
            startMarkMs = buffer.timeAt(offset)
            player.setMediaItem(MediaItem.fromUri("${TimeshiftDataSource.SCHEME}://live/${++items}.ts?offset=$offset"))
            player.prepare()
        } else {
            // The nearest keyframe is close enough for a still and much quicker to reach.
            player.setSeekParameters(SeekParameters.CLOSEST_SYNC)
            player.seekTo(target)
        }
    }

    /** A search that reaches either end plays from there. */
    private val scanTick = object : Runnable {
        override fun run() {
            val speed = _scanSpeed.value
            if (speed == 0) return
            val bounds = scanBounds() ?: return endScan(play = false)
            val target = scanTargetMs()
            if ((speed < 0 && target <= bounds.first) || (speed > 0 && target >= bounds.last)) endScan(play = true)
            else {
                showStill(target)
                events.postDelayed(this, SCAN_TICK_MS)
            }
        }
    }

    var volume: Float
        get() = player.volume
        set(v) { player.volume = v }

    private fun start() {
        val url = url ?: return
        handler.removeCallbacksAndMessages(null)
        clearScan()
        startedAt = SystemClock.elapsedRealtime()
        firstFrame = false
        val buffer = if (live) buffer else null
        if (buffer != null) {
            // The live edge is a moment back from the newest byte, so there is data to start on at once.
            val offset = when {
                startOffset >= 0 -> startOffset
                !buffer.hasData -> 0L
                else -> buffer.offsetAt(buffer.liveMs() - LIVE_EDGE_BACKOFF_MS)
            }
            startOffset = -1
            startMarkMs = buffer.timeAt(offset)
            player.setMediaItem(MediaItem.fromUri("${TimeshiftDataSource.SCHEME}://live/${++items}.ts?offset=$offset"))
        } else if (live || resumeAtMs <= 0) player.setMediaItem(MediaItem.fromUri(url))
        else player.setMediaItem(MediaItem.fromUri(url), resumeAtMs)
        player.prepare()
        player.playWhenReady = true
        val timeout = if (failures == 0) config.startTimeoutMs else config.retryStartTimeoutMs
        handler.postDelayed({ fail("The channel isn't responding") }, timeout)
    }

    private fun fail(why: String) {
        if (url == null) return
        var reason = why
        handler.removeCallbacksAndMessages(null)
        if (!live) resumeAtMs = player.currentPosition.coerceAtLeast(resumeAtMs)
        (if (live) buffer else null)?.let { buffer ->
            // Paused or rewound: carry on from the same moment, or the oldest still kept.
            if (shifted) startOffset = buffer.offsetAt(playheadMs())
            // Nothing arriving means the connection is the problem, not the player.
            if (buffer.stalledMs() > BUFFER_STALL_MS) {
                buffer.lastError?.let { reason = it }
                buffer.reconnect()
            }
        }
        player.stop()
        _state.value =
            if (retry.isFast(failures)) PlaybackState.Retrying(failures + 1, reason) else PlaybackState.Failed(reason)
        val delay = retry.delayMs(failures)
        failures++
        _stats.update { it.copy(failures = failures) }
        handler.postDelayed(::start, delay)
    }

    private fun onPlaying() {
        handler.removeCallbacksAndMessages(null)
        failures = 0
        _state.value = PlaybackState.Playing
    }

    private fun build(): ExoPlayer {
        playerBuilt = true
        val network = OkHttpDataSource.Factory(streamClient)
        val sources = DataSource.Factory { RoutingDataSource(network.createDataSource(), TimeshiftDataSource { buffer }, FileDataSource()) }
        val extractors = DefaultExtractorsFactory().setTsExtractorFlags(
            // Start on the first decodable frame instead of waiting for a full keyframe.
            DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS,
        )
        // Platform (MediaCodec) decoders only: no bundled software decoders.
        val renderers = DefaultRenderersFactory(context)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
            .setEnableDecoderFallback(true)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(config.minBufferMs, config.maxBufferMs, config.startBufferMs, config.rebufferMs)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        val audio = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        return ExoPlayer.Builder(context, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(sources, extractors))
            .setLoadControl(loadControl)
            .setAudioAttributes(audio, true)
            .build()
            .also {
                it.addListener(listener)
                it.addAnalyticsListener(analytics)
            }
    }

    private val streamClient: OkHttpClient by lazy(LazyThreadSafetyMode.NONE) {
        httpClient.get().newBuilder().readTimeout(config.readTimeoutMs, TimeUnit.MILLISECONDS).build()
    }

    /** Buffers left behind by a crash are removed the first time the directory is used. */
    private val timeshiftDir: File by lazy(LazyThreadSafetyMode.NONE) {
        File(context.cacheDir, "timeshift").also { dir ->
            val stale = File(context.cacheDir, "timeshift-stale-${System.nanoTime()}")
            if (dir.exists() && dir.renameTo(stale)) Thread { stale.deleteRecursively() }.start()
        }
    }

    /** The provider's stream for the live buffer. Its errors never carry the URL. */
    private class HttpSource(private val client: OkHttpClient, private val url: String) : LiveBuffer.Source {
        @Volatile private var call: Call? = null

        override fun open(): InputStream {
            val call = client.newCall(Request.Builder().url(url).build()).also { this.call = it }
            val response = call.execute()
            if (!response.isSuccessful) {
                val code = response.code
                response.close()
                throw LiveBuffer.SourceException("The provider refused the stream (HTTP $code)")
            }
            return response.body.byteStream()
        }

        override fun cancel() {
            call?.cancel()
        }
    }

    private val listener = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            if (_scanSpeed.value != 0) {
                stillPending = false
                stillsDrawn++
                return
            }
            if (firstFrame) return
            firstFrame = true
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            _stats.update { if (it.zapMs == null) it.copy(zapMs = elapsed) else it }
            if (player.playbackState == Player.STATE_READY) onPlaying()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            // Stills during a search load and stop over and over; none of that is news for the screen.
            if (_scanSpeed.value != 0) return
            when (playbackState) {
                Player.STATE_READY -> {
                    val hasVideo = player.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO)
                    if (firstFrame || !hasVideo) onPlaying()
                }
                Player.STATE_BUFFERING -> if (_state.value == PlaybackState.Playing) {
                    _state.value = PlaybackState.Buffering
                    handler.postDelayed({ fail("The stream stalled") }, config.stallTimeoutMs)
                }
                // A live stream should never end; if it does the provider dropped it.
                Player.STATE_ENDED -> if (live) fail("The stream stopped") else {
                    handler.removeCallbacksAndMessages(null)
                    _state.value = PlaybackState.Ended
                }
                else -> Unit
            }
        }

        override fun onPlayerError(error: PlaybackException) = fail(describe(error))

        override fun onVideoSizeChanged(size: VideoSize) {
            if (size.width == 0 || size.height == 0) return
            val aspect = size.width * size.pixelWidthHeightRatio / size.height
            _stats.update { it.copy(width = size.width, height = size.height, aspect = aspect) }
        }
    }

    private val analytics = object : AnalyticsListener {
        override fun onVideoDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) = _stats.update { it.copy(videoDecoder = decoderName) }

        override fun onVideoInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) = _stats.update {
            it.copy(videoCodec = format.sampleMimeType, frameRate = format.frameRate.coerceAtLeast(0f))
        }

        override fun onAudioInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) = _stats.update { it.copy(audioCodec = format.sampleMimeType) }

        override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) =
            _stats.update { it.copy(droppedFrames = it.droppedFrames + droppedFrames) }
    }

    private companion object {
        const val LIVE_EDGE_BACKOFF_MS = 600L
        /** Fast-forwarding to within this of live just goes live. */
        const val LIVE_EDGE_SNAP_MS = 5_000L
        const val BUFFER_STALL_MS = 2_000L
        /** Rewind and fast forward speeds, in times real time; each press is the next one. */
        val SCAN_SPEEDS = listOf(1, 2, 4, 10)
        const val SCAN_TICK_MS = 50L
        /** Stills during a search: no more often than this, and only once the position has moved this far. */
        const val STILL_EVERY_MS = 150L
        const val STILL_EVERY_NETWORK_MS = 500L
        const val STILL_MIN_MOVE_MS = 1_000L
        /** A still that has not been drawn by now is given up on and the next one asked for. */
        const val STILL_TIMEOUT_MS = 1_500L
        /** Seeking never lands closer to the end of a video than this. */
        const val VIDEO_END_MARGIN_MS = 2_000L
        /** The buffer used for recording when live pause is off or nothing is on screen: two segments. */
        const val MIN_CAPTURE_BYTES = 2 * LiveBuffer.SEGMENT_BYTES
        /** A recording stops rather than fill the last of the device's storage. */
        const val RECORDING_MIN_FREE_BYTES = 500L * 1024 * 1024
    }

    /** A message for the screen. Built from error codes only, so it can never contain a URL. */
    private fun describe(error: PlaybackException): String {
        val http = generateSequence<Throwable>(error) { it.cause }
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
            .firstOrNull()
        return when {
            http != null -> "The provider refused the stream (HTTP ${http.responseCode})"
            error.errorCode in 2000..2999 -> "Can't reach the provider"
            error.errorCode in 3000..3999 -> "The stream isn't in a playable format"
            error.errorCode in 4000..4999 -> "This device can't decode this channel"
            else -> "Playback failed (${error.errorCodeName})"
        }
    }
}
