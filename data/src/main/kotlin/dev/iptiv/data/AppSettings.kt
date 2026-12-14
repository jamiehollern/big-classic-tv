package dev.iptiv.data

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * User-tunable settings and the last-watched channel. SharedPreferences on purpose:
 * it is read synchronously during cold start, before anything else is ready.
 * Nothing secret is stored here.
 */
@Singleton
class AppSettings @Inject constructor(@ApplicationContext context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    inner class IntSetting(private val key: String, val default: Int, val choices: List<Int>) {
        private val state = MutableStateFlow(prefs.getInt(key, default))
        val flow: StateFlow<Int> = state
        var value: Int
            get() = state.value
            set(v) {
                state.value = v
                prefs.edit().putInt(key, v).apply()
            }

        /** Moves to the next allowed value, wrapping round. */
        fun cycle() {
            value = choices[(choices.indexOf(value) + 1).mod(choices.size)]
        }
    }

    inner class BoolSetting(private val key: String, default: Boolean) {
        private val state = MutableStateFlow(prefs.getBoolean(key, default))
        val flow: StateFlow<Boolean> = state
        var value: Boolean
            get() = state.value
            set(v) {
                state.value = v
                prefs.edit().putBoolean(key, v).apply()
            }

        fun toggle() {
            value = !value
        }
    }

    /** How often the channel list and guide refresh while the app is on screen. */
    val refreshMinutes = IntSetting("refresh_min", 10, listOf(5, 10, 15, 30, 60, 180, 720))
    /** How often the full programme guide is downloaded again. */
    val epgRefreshMinutes = IntSetting("epg_refresh_min", 10, listOf(10, 30, 60, 180, 360, 720))
    val epgPastHours = IntSetting("epg_past_h", 6, listOf(2, 6, 12, 24, 72))
    val epgFutureHours = IntSetting("epg_future_h", 48, listOf(12, 24, 48, 72, 168))
    /** Media buffered before the first frame. Lower zaps faster; higher is steadier. */
    val startBufferMs = IntSetting("start_buffer_ms", 400, listOf(200, 300, 400, 500, 750, 1000, 2000))
    val rebufferMs = IntSetting("rebuffer_ms", 2000, listOf(1000, 2000, 3000, 5000))
    /**
     * Megabytes of storage live TV may use so it can be paused and rewound; 0 is off.
     * HD is very roughly 40 MB a minute, so 2048 is around 50 minutes.
     */
    val timeshiftMb = IntSetting("timeshift_mb", 2048, listOf(0, 512, 1024, 2048, 4096))
    /**
     * Megabytes of storage recordings may use. A recording stops when this is reached;
     * nothing is deleted to make room. 4096 is roughly 100 minutes of HD.
     */
    val recordingsMb = IntSetting("recordings_mb", 4096, listOf(1024, 2048, 4096))
    val debugOverlay = BoolSetting("debug_overlay", false)

    /** How the Movies and Series lists are ordered and the lowest rating they show (0 is any). */
    val movieSort = IntSetting("movie_sort", 0, listOf(0, 1, 2, 3))
    val movieMinRating = IntSetting("movie_min_rating", 0, listOf(0, 5, 6, 7, 8))
    val seriesSort = IntSetting("series_sort", 0, listOf(0, 1, 2, 3))
    val seriesMinRating = IntSetting("series_min_rating", 0, listOf(0, 5, 6, 7, 8))

    /** True once a profile's channel list has been downloaded for the first time. */
    fun isSetUp(profileId: Long): Boolean = prefs.getBoolean("set_up_$profileId", false)

    fun markSetUp(profileId: Long) = prefs.edit().putBoolean("set_up_$profileId", true).apply()

    data class LastChannel(val streamId: Long, val lineupKey: String?)

    /** Each viewer comes back to their own channel. The first viewer keeps the keys used before viewers existed. */
    private fun whose(profileId: Long, viewerId: Long) = if (viewerId == 1L) "$profileId" else "${profileId}_v$viewerId"

    fun lastChannel(profileId: Long, viewerId: Long = 1): LastChannel? {
        val key = whose(profileId, viewerId)
        val id = prefs.getLong("last_stream_$key", -1)
        return if (id < 0) null else LastChannel(id, prefs.getString("last_lineup_$key", null))
    }

    fun saveLastChannel(profileId: Long, viewerId: Long, streamId: Long, lineupKey: String) {
        val key = whose(profileId, viewerId)
        prefs.edit().putLong("last_stream_$key", streamId).putString("last_lineup_$key", lineupKey).apply()
    }
}
