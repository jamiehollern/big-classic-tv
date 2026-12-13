package dev.iptiv.provider.real

import dev.iptiv.provider.ContentKind
import dev.iptiv.provider.xmltv.XmltvParser
import dev.iptiv.provider.xmltv.XmltvProgramme
import dev.iptiv.provider.xtream.XtreamCredentials
import dev.iptiv.provider.xtream.XtreamProvider
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.kxml2.io.KXmlParser

/**
 * The parsers against what the provider really sends. The hand-written fixtures cover
 * the odd shapes we thought of; these cover the ones the provider actually uses.
 */
class RealDataTest {
    private val server = MockWebServer()
    private lateinit var provider: XtreamProvider

    @Before fun setUp() {
        server.dispatcher = RealData.dispatcher
        server.start()
        provider = XtreamProvider(XtreamCredentials(server.url("/"), "user", "pass"), OkHttpClient())
    }

    @After fun tearDown() = server.close()

    @Test fun `account details`() = runBlocking {
        val account = provider.account()
        assertTrue(account.isActive)
        assertEquals(1, account.maxConnections)
        assertEquals(0, account.activeConnections)
        assertEquals(1893456000L, account.expiresAt)
        assertEquals(listOf("ts"), account.allowedFormats)
        assertEquals("Europe/London", account.serverTimezone)
    }

    @Test fun `every category has an id and a name, and ids are unique`() = runBlocking {
        for (kind in ContentKind.entries) {
            val categories = provider.categories(kind)
            assertTrue("$kind has categories", categories.isNotEmpty())
            assertTrue(categories.all { it.id.isNotBlank() && it.name.isNotBlank() })
            assertEquals(categories.size, categories.map { it.id }.toSet().size)
        }
    }

    @Test fun `no live channel is lost in mapping`() = runBlocking {
        val channels = provider.liveChannels().toList().flatten()
        assertEquals(RealData.fact("get_live_streams.kept").toInt(), channels.size)
        assertEquals("ids are unique", channels.size, channels.map { it.streamId }.toSet().size)
        assertTrue(channels.all { it.streamId > 0 && it.name.isNotBlank() })
        assertTrue("empty strings become null", channels.none { it.epgChannelId?.isBlank() == true || it.logo?.isBlank() == true })
        assertTrue("most channels have guide ids", channels.count { it.epgChannelId != null } > channels.size / 2)
        val categories = provider.categories(ContentKind.LIVE).map { it.id }.toSet()
        assertTrue("channels sit in known categories", channels.all { it.categoryId == null || it.categoryId in categories })
        assertTrue(channels.all { it.archiveDays >= 0 && (it.hasArchive || it.archiveDays == 0) })
    }

    @Test fun `no movie is lost in mapping`() = runBlocking {
        val movies = provider.vodItems().toList().flatten()
        assertEquals(RealData.fact("get_vod_streams.kept").toInt(), movies.size)
        assertTrue(movies.all { it.streamId > 0 && it.name.isNotBlank() && it.extension.isNotBlank() })
        assertTrue(movies.all { it.rating == null || it.rating!! in 0.0..10.0 })
        assertTrue(movies.all { it.addedAt == null || it.addedAt!! > 1_000_000_000L })
    }

    @Test fun `no series is lost in mapping`() = runBlocking {
        val series = provider.seriesItems().toList().flatten()
        assertEquals(RealData.fact("get_series.kept").toInt(), series.size)
        assertTrue(series.all { it.seriesId > 0 && it.name.isNotBlank() })
        assertTrue(series.all { it.plot?.isBlank() != true && it.cover?.isBlank() != true })
    }

    @Test fun `movie details and episodes`() = runBlocking {
        val details = assertNotNullValue(provider.vodDetails(1))
        assertTrue(details.plot!!.isNotBlank())

        val episodes = provider.episodes(1)
        assertTrue(episodes.isNotEmpty())
        assertTrue(episodes.all { it.id > 0 && it.season >= 0 && it.number >= 0 && it.extension.isNotBlank() })
        assertEquals("episode ids are unique", episodes.size, episodes.map { it.id }.toSet().size)
        assertTrue("more than one season", episodes.map { it.season }.toSet().size > 1)
    }

    @Test fun `the guide parses completely`() {
        val channels = ArrayList<String>()
        val programmes = ArrayList<XmltvProgramme>()
        val counts = XmltvParser { KXmlParser() }.parse(
            RealData.text("xmltv.xml").byteInputStream(),
            accept = { _, _, _ -> true },
            onChannel = { id, _ -> channels += id },
            onProgramme = { programmes += it },
        )
        assertEquals(RealData.fact("xmltv.programmes_kept").toInt(), counts.programmes)
        assertEquals("nothing rejected", counts.programmes, counts.accepted)
        assertTrue(programmes.all { it.endUtc > it.startUtc && it.title.isNotBlank() })
        // The provider lists channels with an empty id; those can never be matched and are skipped.
        assertTrue(channels.none { it.isBlank() })
        assertTrue(programmes.map { it.channelId }.toSet().all { it in channels })
        val day = 24 * 3600
        assertTrue("times are near the capture", programmes.all { it.startUtc in (RealData.capturedAt - 14 * day)..(RealData.capturedAt + 14 * day) })
    }

    @Test fun `an unchanged guide is not downloaded twice`() = runBlocking {
        val first = provider.epg(null) { it.validators }
        assertEquals(RealData.GUIDE_ETAG, first?.etag)
        assertNull(provider.epg(first) { error("must not be read") })
    }

    private fun <T : Any> assertNotNullValue(value: T?): T {
        assertNotNull(value)
        return value!!
    }
}
