package dev.iptiv.provider.xmltv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kxml2.io.KXmlParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.time.OffsetDateTime
import java.util.zip.GZIPOutputStream

class XmltvParserTest {
    private val parser = XmltvParser { KXmlParser() }

    private fun epoch(iso: String) = OffsetDateTime.parse(iso).toEpochSecond()

    private class Result(
        val channels: MutableList<Pair<String, String?>> = mutableListOf(),
        val programmes: MutableList<XmltvProgramme> = mutableListOf(),
        var counts: XmltvParser.Counts? = null,
    )

    private fun parse(
        input: InputStream,
        accept: (String, Long, Long) -> Boolean = { _, _, _ -> true },
    ) = Result().also { r ->
        r.counts = parser.parse(input, accept, { id, name -> r.channels += id to name }, { r.programmes += it })
    }

    private fun parse(xml: String, accept: (String, Long, Long) -> Boolean = { _, _, _ -> true }) =
        parse(ByteArrayInputStream(xml.toByteArray()), accept)

    // --- times ---

    @Test fun `time with offsets`() {
        assertEquals(epoch("2026-12-13T01:00:00Z"), XmltvParser.parseTime("20261213010000 +0000"))
        assertEquals(epoch("2026-12-13T01:00:00+01:00"), XmltvParser.parseTime("20261213010000 +0100"))
        assertEquals(epoch("2026-12-13T01:00:00-05:00"), XmltvParser.parseTime("20261213010000 -0500"))
        assertEquals(epoch("2026-12-13T01:00:00+05:30"), XmltvParser.parseTime("20261213010000 +0530"))
        assertEquals(epoch("2026-12-13T01:00:00+01:00"), XmltvParser.parseTime("20261213010000+01:00"))
    }

    @Test fun `offset crossing midnight and a year boundary`() {
        assertEquals(epoch("2026-12-31T23:30:00Z"), XmltvParser.parseTime("20270101003000 +0100"))
        assertEquals(epoch("2028-03-01T00:15:00Z"), XmltvParser.parseTime("20280229191500 -0500"))
    }

    @Test fun `missing offset or seconds means UTC and zero`() {
        assertEquals(epoch("2026-12-13T01:00:00Z"), XmltvParser.parseTime("20261213010000"))
        assertEquals(epoch("2026-12-13T01:07:00Z"), XmltvParser.parseTime("202612130107"))
        assertEquals(epoch("2026-12-13T00:00:00Z"), XmltvParser.parseTime("20261213"))
        assertEquals(epoch("2026-12-13T01:00:00Z"), XmltvParser.parseTime("  20261213010000 UTC "))
        assertEquals(epoch("2026-12-13T01:00:00Z"), XmltvParser.parseTime("20261213010000 Z"))
    }

    @Test fun `unreadable times are null`() {
        assertNull(XmltvParser.parseTime(null))
        assertNull(XmltvParser.parseTime(""))
        assertNull(XmltvParser.parseTime("tomorrow"))
        assertNull(XmltvParser.parseTime("2026"))
        assertNull(XmltvParser.parseTime("20261340010000 +0000"))
        assertNull(XmltvParser.parseTime("20261213250000 +0000"))
    }

    // --- documents ---

    private val sample = """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE tv SYSTEM "xmltv.dtd">
<tv generator-info-name="test">
  <channel id="BBCOne.uk">
    <display-name lang="en">BBC One</display-name>
    <display-name>BBC 1</display-name>
    <icon src="http://logos.example.test/bbc1.png"/>
  </channel>
  <channel id="itv1.uk"><display-name>ITV1</display-name></channel>
  <channel id="empty.uk"/>
  <programme start="20261213180000 +0000" stop="20261213183000 +0000" channel="BBCOne.uk">
    <title lang="en">News &amp; Weather</title>
    <sub-title>Evening</sub-title>
    <desc lang="en">The day's   headlines.
      Second line.</desc>
    <category>News</category>
    <icon src="http://img.example.test/n.jpg"/>
    <rating system="UK"><value>PG</value></rating>
  </programme>
  <programme start="20261213193000 +0100" stop="20261213203000 +0100" channel="BBCOne.uk">
    <title>Quiz <b>Night</b></title>
  </programme>
  <programme start="20261213180000 +0000" stop="20261213190000 +0000" channel="itv1.uk">
    <title>Drama</title><desc></desc>
  </programme>
  <programme start="20261213190000 +0000" stop="20261213180000 +0000" channel="itv1.uk"><title>Ends before it starts</title></programme>
  <programme start="garbage" stop="20261213180000 +0000" channel="itv1.uk"><title>Bad start</title></programme>
  <programme start="20261213200000 +0000" stop="20261213210000 +0000"><title>No channel</title></programme>
  <programme start="20261213200000 +0000" stop="20261213210000 +0000" channel="itv1.uk"><desc>No title</desc></programme>
</tv>"""

    @Test fun `channels and programmes are read, bad entries dropped`() {
        val r = parse(sample)
        assertEquals(listOf("BBCOne.uk" to "BBC One", "itv1.uk" to "ITV1", "empty.uk" to null), r.channels)
        assertEquals(listOf("News & Weather", "Quiz Night", "Drama"), r.programmes.map { it.title })

        val news = r.programmes[0]
        assertEquals("BBCOne.uk", news.channelId)
        assertEquals(epoch("2026-12-13T18:00:00Z"), news.startUtc)
        assertEquals(epoch("2026-12-13T18:30:00Z"), news.endUtc)
        assertTrue(news.description!!.startsWith("The day's"))

        assertEquals("offset applied", epoch("2026-12-13T18:30:00Z"), r.programmes[1].startUtc)
        assertNull("empty desc is null", r.programmes[2].description)
        assertEquals(7, r.counts!!.programmes)
        assertEquals(3, r.counts!!.accepted)
    }

    @Test fun `rejected programmes are skipped without being delivered`() {
        val r = parse(sample) { channel, _, _ -> channel == "itv1.uk" }
        assertEquals(listOf("Drama"), r.programmes.map { it.title })
        assertEquals(3, r.channels.size)
    }

    @Test fun `window filter sees UTC times`() {
        val from = epoch("2026-12-13T18:15:00Z")
        val r = parse(sample) { _, start, _ -> start >= from }
        assertEquals(listOf("Quiz Night"), r.programmes.map { it.title })
    }

    @Test fun `gzipped input is detected`() {
        val zipped = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(sample.toByteArray()) } }
        val r = parse(ByteArrayInputStream(zipped.toByteArray()))
        assertEquals(3, r.programmes.size)
    }

    @Test fun `empty and tiny documents do not throw`() {
        assertEquals(0, parse("<tv></tv>").programmes.size)
        assertEquals(0, parse("<tv/>").programmes.size)
    }

    @Test fun `a huge document is read as a stream`() {
        // ~60 MB of XML generated on the fly; the parser must never need it all at once.
        val total = 400_000
        val stream = object : InputStream() {
            private var index = -1
            private var chunk = "<tv><channel id=\"c\"><display-name>C</display-name></channel>".toByteArray()
            private var pos = 0
            override fun read(): Int {
                if (pos == chunk.size) {
                    index++
                    chunk = when {
                        index < total -> {
                            val h = 10 + index % 10
                            ("<programme start=\"202612131${h % 10}0000 +0000\" stop=\"202612131${h % 10}3000 +0000\" " +
                                "channel=\"c\"><title>Show $index</title><desc>${"x".repeat(60)}</desc></programme>\n")
                                .toByteArray()
                        }
                        index == total -> "</tv>".toByteArray()
                        else -> return -1
                    }
                    pos = 0
                }
                return chunk[pos++].toInt() and 0xff
            }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                var n = 0
                while (n < len) {
                    val c = read()
                    if (c == -1) return if (n == 0) -1 else n
                    b[off + n++] = c.toByte()
                }
                return n
            }
        }
        var seen = 0
        val counts = parser.parse(stream, { _, _, _ -> true }, { _, _ -> }, { seen++ })
        assertEquals(total, seen)
        assertEquals(total, counts.programmes)
    }
}
