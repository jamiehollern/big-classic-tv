package dev.iptiv.player

sealed interface PlaybackState {
    data object Idle : PlaybackState
    /** A channel was just selected; nothing on screen yet. */
    data object Loading : PlaybackState
    data object Playing : PlaybackState
    /** Was playing, ran out of data. */
    data object Buffering : PlaybackState
    /** A movie, episode or catch-up programme played to its end. */
    data object Ended : PlaybackState
    /** A fast retry is in flight. [attempt] starts at 1. */
    data class Retrying(val attempt: Int, val reason: String) : PlaybackState
    /** Fast retries are used up. The error is on screen and a slow retry continues. */
    data class Failed(val reason: String) : PlaybackState
}

/** For the debug overlay. Never holds a URL. */
data class PlayerStats(
    /** Milliseconds from selecting the channel to its first video frame. */
    val zapMs: Long? = null,
    val width: Int = 0,
    val height: Int = 0,
    /** Display aspect ratio, 0 when unknown. */
    val aspect: Float = 0f,
    val frameRate: Float = 0f,
    val videoCodec: String? = null,
    val audioCodec: String? = null,
    val videoDecoder: String? = null,
    val droppedFrames: Int = 0,
    val failures: Int = 0,
)

/**
 * Live TV that can be paused and rewound. Times are wall-clock milliseconds.
 *
 * @param startMs the oldest moment that can be rewound to.
 * @param playMs the moment on screen.
 * @param behindMs how far behind live the viewer has put themselves; 0 when watching live.
 */
data class LiveTimeline(
    val startMs: Long,
    val playMs: Long,
    val liveMs: Long,
    val behindMs: Long,
    val paused: Boolean,
)
