package dev.iptiv.ui.common

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** All times are stored in UTC and shown in the device's zone. */
object Formats {
    private val zone: ZoneId get() = ZoneId.systemDefault()
    private val clock = DateTimeFormatter.ofPattern("HH:mm")
    private val clockSeconds = DateTimeFormatter.ofPattern("HH:mm:ss")
    private val day = DateTimeFormatter.ofPattern("EEE d MMM")
    private val date = DateTimeFormatter.ofPattern("d MMM yyyy")
    private val dateTime = DateTimeFormatter.ofPattern("d MMM HH:mm")

    fun time(epochSec: Long): String = clock.format(Instant.ofEpochSecond(epochSec).atZone(zone))
    /** To the second, for a position in live TV. */
    fun timeMs(epochMs: Long): String = clockSeconds.format(Instant.ofEpochMilli(epochMs).atZone(zone))
    fun day(epochSec: Long): String = day.format(Instant.ofEpochSecond(epochSec).atZone(zone))
    fun date(epochSec: Long): String = date.format(Instant.ofEpochSecond(epochSec).atZone(zone))
    fun dateTimeMs(epochMs: Long): String = dateTime.format(Instant.ofEpochMilli(epochMs).atZone(zone))
    fun range(startSec: Long, endSec: Long): String = "${time(startSec)} – ${time(endSec)}"

    fun duration(ms: Long): String {
        val total = ms / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }
}
