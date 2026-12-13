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

    private var url: String? = null
    private var live = true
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
        start()
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
        url = null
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
        if (!live) player.playWhenReady = !player.playWhenReady
    }

    fun seekBy(deltaMs: Long) {
        if (live || !player.isCurrentMediaItemSeekable) return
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
        if (live || resumeAtMs <= 0) player.setMediaItem(MediaItem.fromUri(url))
        else player.setMediaItem(MediaItem.fromUri(url), resumeAtMs)
        player.prepare()
        player.playWhenReady = true
        val timeout = if (failures == 0) config.startTimeoutMs else config.retryStartTimeoutMs
        handler.postDelayed({ fail("The channel isn't responding") }, timeout)
    }

    private fun fail(reason: String) {
        if (url == null) return
        handler.removeCallbacksAndMessages(null)
        if (!live) resumeAtMs = player.currentPosition.coerceAtLeast(resumeAtMs)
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
        val http = httpClient.get().newBuilder()
            .readTimeout(config.readTimeoutMs, TimeUnit.MILLISECONDS)
            .build()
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
            .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(http), extractors))
            .setLoadControl(loadControl)
            .setAudioAttributes(audio, true)
            .build()
            .also {
                it.addListener(listener)
                it.addAnalyticsListener(analytics)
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
