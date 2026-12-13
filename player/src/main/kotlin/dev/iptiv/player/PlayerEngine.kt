package dev.iptiv.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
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

    private val _state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
    val state: StateFlow<PlaybackState> = _state
    private val _stats = MutableStateFlow(PlayerStats())
    val stats: StateFlow<PlayerStats> = _stats

    val player: ExoPlayer by lazy(LazyThreadSafetyMode.NONE) { build() }

    /**
     * Disk the live pause buffer may use, in bytes. 0 turns it off, and live TV then
     * plays straight from the network with no pause or rewind. Read on each channel change.
     */
    var timeshiftMaxBytes = 0L

    private var url: String? = null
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
        closeBuffer()
        if (live && timeshiftMaxBytes > 0) {
            buffer = LiveBuffer(
                dir = File(timeshiftDir, (++buffers).toString()),
                maxBytes = timeshiftMaxBytes,
                source = HttpSource(streamClient, url),
            ).also { it.start() }
        }
        start()
    }

    private fun closeBuffer() {
        buffer?.close()
        buffer = null
        shifted = false
        startOffset = -1
        naturalLagMs = 0
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
        url = null
        closeBuffer()
        player.stop()
        player.clearMediaItems()
        _state.value = PlaybackState.Idle
    }

    /** Milliseconds of media buffered ahead of the playhead. */
    fun bufferedMs(): Long = player.totalBufferedDuration

    fun positionMs(): Long = player.currentPosition.coerceAtLeast(0)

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
        val raw = playheadMs().coerceAtMost(liveMs)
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
        if (live) return seekLiveBy(deltaMs)
        if (!player.isCurrentMediaItemSeekable) return
        val target = (player.currentPosition + deltaMs).coerceAtLeast(0)
        player.seekTo(if (durationMs() > 0) target.coerceAtMost(durationMs() - 2_000) else target)
    }

    var volume: Float
        get() = player.volume
        set(v) { player.volume = v }

    private fun start() {
        val url = url ?: return
        handler.removeCallbacksAndMessages(null)
        startedAt = SystemClock.elapsedRealtime()
        firstFrame = false
        val buffer = buffer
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
        buffer?.let { buffer ->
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
        val network = OkHttpDataSource.Factory(streamClient)
        val sources = DataSource.Factory { RoutingDataSource(network.createDataSource(), TimeshiftDataSource { buffer }) }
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
            if (firstFrame) return
            firstFrame = true
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            _stats.update { if (it.zapMs == null) it.copy(zapMs = elapsed) else it }
            if (player.playbackState == Player.STATE_READY) onPlaying()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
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
