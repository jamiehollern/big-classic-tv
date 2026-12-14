package dev.iptiv.ui.guide

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.iptiv.data.db.ChannelEntity
import dev.iptiv.data.db.ProgrammeRow

/** One channel's programmes as parallel arrays, in start order. Immutable once built. */
class RowData(
    val starts: LongArray,
    val ends: LongArray,
    val titles: Array<String>,
    val descriptions: Array<String?>,
) {
    val size: Int get() = starts.size

    /** Index of the programme on at [time]; if [time] falls in a gap, the next one; -1 if none. */
    fun indexAt(time: Long): Int {
        var lo = 0
        var hi = size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (starts[mid] <= time) {
                found = mid
                lo = mid + 1
            } else hi = mid - 1
        }
        if (found >= 0 && ends[found] > time) return found
        val next = found + 1
        return if (next < size) next else found
    }

    companion object {
        val EMPTY = RowData(LongArray(0), LongArray(0), emptyArray(), emptyArray())

        fun of(rows: List<ProgrammeRow>): RowData = if (rows.isEmpty()) EMPTY else RowData(
            LongArray(rows.size) { rows[it].startUtc },
            LongArray(rows.size) { rows[it].endUtc },
            Array(rows.size) { rows[it].title },
            Array(rows.size) { rows[it].description },
        )
    }
}

/** What the focused cell is, for the details pane. */
class FocusedCell(
    val channel: ChannelEntity,
    val title: String?,
    val description: String?,
    val startUtc: Long,
    val endUtc: Long,
) {
    val hasProgramme: Boolean get() = title != null
}

/**
 * All state of the guide grid. The grid is one Canvas that reads these values while
 * drawing, so moving focus or scrolling redraws without recomposing anything.
 * Sizes are pixels; times are epoch seconds.
 */
class GuideState(nowSec: Long) {
    var channels by mutableStateOf<List<ChannelEntity>>(emptyList())
        private set
    /** False until the first lineup has been read, so "nothing here" is not shown while it loads. */
    var loaded by mutableStateOf(false)
        private set

    /** Programme data by lower-cased EPG id. Mutated on the main thread only; bump [dataVersion] after. */
    val rows = HashMap<String, RowData>()
    var dataVersion by mutableIntStateOf(0)

    var focusRow by mutableIntStateOf(0)
        private set
    /** The moment in time focus is on; the focused programme is the one covering it. */
    var anchor by mutableLongStateOf(nowSec)
        private set
    var now by mutableLongStateOf(nowSec)
    var hasFocus by mutableStateOf(false)
    var playingId by mutableLongStateOf(-1L)
    var favourites by mutableStateOf<Set<Long>>(emptySet())
    /** Programmes being recorded or planned, as sorted [recordingKey]s: a plain array so drawing allocates nothing. */
    var recordings by mutableStateOf(LongArray(0))

    fun isRecording(streamId: Long, startUtc: Long): Boolean =
        recordings.isNotEmpty() && java.util.Arrays.binarySearch(recordings, recordingKey(streamId, startUtc)) >= 0

    // Scroll positions: current values are animated towards the targets by the grid.
    var scrollY by mutableFloatStateOf(0f)
    var targetScrollY = 0f
        private set
    /** Seconds from [timeBase] at the left edge of the timeline. */
    var leftOffset by mutableFloatStateOf(0f)
    var targetLeftOffset = 0f
        private set
    val timeBase: Long = floorTo(nowSec, SLOT)

    var viewportHeight = 0f
    var rowHeight = 1f
    /** Seconds of timeline visible across the grid. */
    var visibleSeconds = 2 * 3600f

    /** Earliest and latest time the guide can scroll to. */
    var windowStart = nowSec - 6 * 3600
    var windowEnd = nowSec + 48 * 3600

    fun rowOf(channel: ChannelEntity): RowData? = channel.epgChannelId?.let { rows[it.lowercase()] }

    val focusedChannel: ChannelEntity? get() = channels.getOrNull(focusRow)

    fun focusedCell(): FocusedCell? {
        val channel = focusedChannel ?: return null
        val row = rowOf(channel)
        val index = row?.indexAt(anchor) ?: -1
        return if (row == null || index < 0) FocusedCell(channel, null, null, 0, 0)
        else FocusedCell(channel, row.titles[index], row.descriptions[index], row.starts[index], row.ends[index])
    }

    /** Replaces the lineup, keeping focus on [keepStreamId] when it is still there. */
    fun setChannels(list: List<ChannelEntity>, keepStreamId: Long?) {
        channels = list
        loaded = true
        val index = if (keepStreamId == null) -1 else list.indexOfFirst { it.streamId == keepStreamId }
        focusRow = index.coerceAtLeast(0).coerceAtMost((list.size - 1).coerceAtLeast(0))
        settleScroll(snap = true)
    }

    fun focusOn(streamId: Long) {
        val index = channels.indexOfFirst { it.streamId == streamId }
        if (index >= 0) {
            focusRow = index
            settleScroll(snap = true)
        }
    }

    /** Puts focus back on what is on now. */
    fun resetToNow() {
        anchor = now
        settleScroll(snap = true)
    }

    /** Returns false when focus can not move that way, so the caller lets focus leave the grid. */
    fun moveRow(delta: Int): Boolean {
        val target = focusRow + delta
        if (target < 0 || target >= channels.size) return false
        focusRow = target
        settleScroll(snap = false)
        return true
    }

    /** Next or previous programme on the focused row. */
    fun moveTime(direction: Int): Boolean {
        val channel = focusedChannel ?: return false
        val row = rowOf(channel) ?: return false
        val index = row.indexAt(anchor)
        if (index < 0) return false
        val target = index + direction
        if (target < 0 || target >= row.size) return false
        // Leaving the on-now programme backwards only makes sense when it can be watched.
        if (direction < 0 && row.ends[target] <= now && !channel.hasArchive) return false
        if (row.ends[target] <= windowStart) return false
        // Anchor inside the programme, and at "now" when it is the one on air.
        anchor = if (row.starts[target] <= now && row.ends[target] > now) now else row.starts[target]
        settleScroll(snap = false)
        return true
    }

    /** Recomputes scroll targets so the focused cell is on screen. */
    fun settleScroll(snap: Boolean) {
        // Vertical: keep one row of context above and below focus where possible.
        val visibleRows = (viewportHeight / rowHeight).toInt().coerceAtLeast(1)
        val maxFirst = (channels.size - visibleRows).coerceAtLeast(0)
        var first = (targetScrollY / rowHeight).toInt()
        if (focusRow < first + 1) first = focusRow - 1
        if (focusRow > first + visibleRows - 2) first = focusRow - visibleRows + 2
        targetScrollY = first.coerceIn(0, maxFirst) * rowHeight

        // Horizontal: "now" sits at the left edge until focus moves away from it.
        val focusStart = focusedCell()?.takeIf { it.hasProgramme }?.startUtc ?: anchor
        val onNow = anchor in (now - 60)..(now + 60)
        val left = timeBase + targetLeftOffset.toLong()
        val newLeft = when {
            onNow -> floorTo(now, SLOT)
            focusStart < left -> floorTo(focusStart, SLOT)
            focusStart >= left + visibleSeconds.toLong() - SLOT -> floorTo(focusStart, SLOT) - SLOT
            else -> left
        }
        targetLeftOffset = (newLeft.coerceIn(floorTo(windowStart, SLOT), windowEnd) - timeBase).toFloat()
        if (snap) {
            scrollY = targetScrollY
            leftOffset = targetLeftOffset
        }
    }

    /** Steps the animated scroll towards its targets. Returns true while still moving. */
    fun animate(deltaSeconds: Float): Boolean {
        val blend = 1f - kotlin.math.exp(-deltaSeconds / SMOOTHING_SECONDS)
        var moving = false
        val dy = targetScrollY - scrollY
        if (kotlin.math.abs(dy) > 0.5f) {
            scrollY += dy * blend
            moving = true
        } else if (dy != 0f) scrollY = targetScrollY
        val dx = targetLeftOffset - leftOffset
        if (kotlin.math.abs(dx) > 5f) {
            leftOffset += dx * blend
            moving = true
        } else if (dx != 0f) leftOffset = targetLeftOffset
        return moving
    }

    val isSettled: Boolean get() = scrollY == targetScrollY && leftOffset == targetLeftOffset

    companion object {
        /** Start times fit in 32 bits until 2106, which leaves the rest for the channel. */
        fun recordingKey(streamId: Long, startUtc: Long): Long = (streamId shl 32) or (startUtc and 0xFFFFFFFFL)

        /** The ruler's step and the unit horizontal scrolling snaps to: 30 minutes. */
        const val SLOT = 1800L
        private const val SMOOTHING_SECONDS = 0.075f

        fun floorTo(value: Long, step: Long): Long = Math.floorDiv(value, step) * step
    }
}
