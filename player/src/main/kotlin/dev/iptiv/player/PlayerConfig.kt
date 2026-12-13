package dev.iptiv.player

/**
 * Every playback tunable in one place. Defaults favour a fast first frame;
 * phase 4 exposes them in settings.
 */
data class PlayerConfig(
    /** Media buffered before the first frame is shown. Lower is a faster zap, higher is safer. */
    val startBufferMs: Int = 400,
    /** Media buffered before resuming after a stall. Higher avoids stutter loops. */
    val rebufferMs: Int = 2_000,
    val minBufferMs: Int = 10_000,
    val maxBufferMs: Int = 30_000,
    /**
     * No first frame within this long counts as a failed attempt. The first attempt is
     * impatient because a stream that has not started by then almost always starts at
     * once when reopened; retries wait longer so a slow channel is not restarted forever.
     */
    val startTimeoutMs: Long = 3_500,
    val retryStartTimeoutMs: Long = 8_000,
    /** A stall longer than this counts as a failed attempt. */
    val stallTimeoutMs: Long = 8_000,
    val readTimeoutMs: Long = 8_000,
)

/** Fast retries first, then a slow background retry for as long as the channel stays selected. */
class RetryPolicy(
    private val fastDelaysMs: List<Long> = listOf(250, 750, 1_500, 3_000),
    private val slowDelayMs: Long = 15_000,
) {
    /** [attempt] is the number of failures so far, starting at 0. */
    fun delayMs(attempt: Int): Long = fastDelaysMs.getOrElse(attempt) { slowDelayMs }

    /** While true the UI says "retrying"; after that it shows the error and keeps trying slowly. */
    fun isFast(attempt: Int): Boolean = attempt < fastDelaysMs.size
}
