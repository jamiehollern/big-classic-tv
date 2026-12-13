package dev.iptiv.provider.xmltv

import org.xmlpull.v1.XmlPullParser
import java.io.InputStream
import java.io.PushbackInputStream
import java.util.zip.GZIPInputStream

data class XmltvProgramme(
    val channelId: String,
    /** Epoch seconds, UTC. */
    val startUtc: Long,
    val endUtc: Long,
    val title: String,
    val description: String?,
)

/**
 * Streaming XMLTV reader. It pulls events straight off the input, so memory use
 * does not depend on the size of the file. Programmes rejected by [accept] are
 * skipped without reading their text.
 */
class XmltvParser(private val newParser: () -> XmlPullParser) {

    class Counts(var channels: Int = 0, var programmes: Int = 0, var accepted: Int = 0)

    /**
     * @param accept called with the channel id and times before the programme body is read.
     * @param onChannel called for each `<channel>` with its id and first display name.
     */
    fun parse(
        input: InputStream,
        accept: (channelId: String, startUtc: Long, endUtc: Long) -> Boolean,
        onChannel: (id: String, displayName: String?) -> Unit,
        onProgramme: (XmltvProgramme) -> Unit,
    ): Counts {
        val counts = Counts()
        val parser = newParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(ungzip(input), null)

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "channel" -> {
                        val id = parser.getAttributeValue(null, "id")
                        val name = readChildText(parser, "channel", "display-name")
                        if (!id.isNullOrBlank()) {
                            counts.channels++
                            onChannel(id.trim(), name)
                        }
                    }
                    "programme" -> {
                        counts.programmes++
                        val channel = parser.getAttributeValue(null, "channel")?.trim()
                        val start = parseTime(parser.getAttributeValue(null, "start"))
                        val stop = parseTime(parser.getAttributeValue(null, "stop"))
                        if (channel.isNullOrEmpty() || start == null || stop == null || stop <= start ||
                            !accept(channel, start, stop)
                        ) {
                            skip(parser)
                        } else {
                            readProgramme(parser, channel, start, stop)?.let {
                                counts.accepted++
                                onProgramme(it)
                            }
                        }
                    }
                }
            }
            event = parser.next()
        }
        return counts
    }

    private fun readProgramme(parser: XmlPullParser, channel: String, start: Long, stop: Long): XmltvProgramme? {
        var title: String? = null
        var description: String? = null
        while (true) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "title" -> readText(parser).let { if (title == null && it.isNotEmpty()) title = it }
                    "desc" -> readText(parser).let { if (description == null && it.isNotEmpty()) description = it }
                    else -> skip(parser)
                }
                XmlPullParser.END_TAG -> if (parser.name == "programme") break
                XmlPullParser.END_DOCUMENT -> return null
            }
        }
        return XmltvProgramme(channel, start, stop, title ?: return null, description)
    }

    /** Text of the first [child] inside the current [parent] element; consumes the whole element. */
    private fun readChildText(parser: XmlPullParser, parent: String, child: String): String? {
        var text: String? = null
        while (true) {
            when (parser.next()) {
                XmlPullParser.START_TAG ->
                    if (parser.name == child && text == null) text = readText(parser).ifEmpty { null } else skip(parser)
                XmlPullParser.END_TAG -> if (parser.name == parent) return text
                XmlPullParser.END_DOCUMENT -> return text
            }
        }
    }

    /** Concatenated text of the current element, ignoring any nested markup. */
    private fun readText(parser: XmlPullParser): String {
        val out = StringBuilder()
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.TEXT -> out.append(parser.text)
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> depth = 0
            }
        }
        return out.trim().toString()
    }

    private fun skip(parser: XmlPullParser) {
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> return
            }
        }
    }

    companion object {
        /** Wraps [input] in a gzip decoder when it starts with the gzip magic bytes. */
        fun ungzip(input: InputStream): InputStream {
            val pushback = PushbackInputStream(input, 2)
            val a = pushback.read()
            val b = pushback.read()
            if (b != -1) pushback.unread(b)
            if (a != -1) pushback.unread(a)
            return if (a == 0x1f && b == 0x8b) GZIPInputStream(pushback, 64 * 1024) else pushback
        }

        /**
         * XMLTV time: `YYYYMMDDhhmmss ±HHMM`. Seconds, minutes and the offset are optional;
         * a missing offset means UTC. Returns epoch seconds, or null when unreadable.
         */
        fun parseTime(value: String?): Long? {
            if (value == null) return null
            val text = value.trim()
            var digits = 0
            while (digits < text.length && text[digits] in '0'..'9') digits++
            if (digits < 8) return null
            fun num(from: Int, len: Int): Int =
                if (from + len <= digits) text.substring(from, from + len).toInt() else 0
            val year = num(0, 4)
            val month = num(4, 2)
            val day = num(6, 2)
            val hour = num(8, 2)
            val minute = num(10, 2)
            val second = num(12, 2)
            if (month !in 1..12 || day !in 1..31 || hour > 23 || minute > 59 || second > 60) return null

            var offsetSec = 0
            val rest = text.substring(digits).trim()
            if (rest.isNotEmpty()) {
                val sign = when (rest[0]) {
                    '+' -> 1
                    '-' -> -1
                    else -> 0
                }
                val body = rest.drop(if (sign == 0) 0 else 1).replace(":", "")
                if (sign != 0 && body.length >= 4 && body.take(4).all { it in '0'..'9' }) {
                    offsetSec = sign * (body.substring(0, 2).toInt() * 3600 + body.substring(2, 4).toInt() * 60)
                }
                // "Z", "UTC" or anything unrecognised is treated as UTC.
            }
            return daysFromCivil(year, month, day) * 86_400L + hour * 3600L + minute * 60L + second - offsetSec
        }

        /** Days since 1970-01-01 for a proleptic Gregorian date. */
        private fun daysFromCivil(year: Int, month: Int, day: Int): Long {
            val y = if (month <= 2) year - 1 else year
            val era = Math.floorDiv(y, 400)
            val yoe = y - era * 400
            val doy = (153 * (month + (if (month > 2) -3 else 9)) + 2) / 5 + day - 1
            val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
            return era * 146_097L + doe - 719_468L
        }
    }
}
