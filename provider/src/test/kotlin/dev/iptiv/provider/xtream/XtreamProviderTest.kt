package dev.iptiv.provider.xtream

import dev.iptiv.provider.ContentKind
import dev.iptiv.provider.ProviderException
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.ZoneId

class XtreamProviderTest {
    private val server = MockWebServer()
    private val client = OkHttpClient()
    private lateinit var provider: XtreamProvider
    private lateinit var credentials: XtreamCredentials

    @Before fun setUp() {
        server.start()
        credentials = XtreamCredentials(server.url("/"), USER, PASS)
        provider = XtreamProvider(credentials, client)
    }

    @After fun tearDown() = server.close()

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResourceAsStream("/fixtures/$name")) { "missing fixture $name" }
            .bufferedReader().use { it.readText() }

    private fun enqueue(body: String, code: Int = 200) = server.enqueue(MockResponse(code = code, body = body))

    // --- account ---

    @Test fun `account with string-typed numbers`() = runBlocking {
        enqueue(fixture("account_active.json"))
        val account = provider.account()
        assertEquals("Active", account.status)
        assertTrue(account.isActive)
        assertEquals(1798761600L, account.expiresAt)
        assertEquals(2, account.maxConnections)
        assertEquals(1, account.activeConnections)
        assertFalse(account.isTrial)
        assertEquals(listOf("m3u8", "ts", "rtmp"), account.allowedFormats)
        assertEquals("Europe/Amsterdam", account.serverTimezone)

        val request = server.takeRequest()
        assertEquals("/player_api.php", request.url.encodedPath)
        assertEquals(USER, request.url.queryParameter("username"))
        assertEquals(PASS, request.url.queryParameter("password"))
        assertNull(request.url.queryParameter("action"))
    }

    @Test fun `account with numbers, nulls and a non-object server_info`() = runBlocking {
        enqueue(fixture("account_numeric_nulls.json"))
        val account = provider.account()
        assertNull("null exp_date means no expiry", account.expiresAt)
        assertEquals(1, account.maxConnections)
        assertEquals(0, account.activeConnections)
        assertEquals(listOf("ts"), account.allowedFormats)
        assertNull(account.serverTimezone)
    }

    @Test fun `rejected credentials in a 200 body`() {
        enqueue(fixture("account_rejected.json"))
        assertThrows(ProviderException.Auth::class.java) { runBlocking { provider.account() } }
    }

    @Test fun `rejected credentials as HTTP 401 or 403`() {
        for (code in listOf(401, 403)) {
            enqueue("", code)
            assertThrows(ProviderException.Auth::class.java) { runBlocking { provider.account() } }
        }
    }

    @Test fun `empty account body is malformed, not a crash`() {
        enqueue("")
        assertThrows(ProviderException.Malformed::class.java) { runBlocking { provider.account() } }
    }

    // --- lists ---

    @Test fun `categories tolerate mixed id types, duplicates and junk entries`() = runBlocking {
        enqueue(fixture("live_categories.json"))
        val categories = provider.categories(ContentKind.LIVE)
        assertEquals(listOf("12", "7", "31"), categories.map { it.id })
        assertEquals("UK | Entertainment", categories[0].name)
        assertEquals("Category 31", categories[2].name)
        assertEquals("get_live_categories", server.takeRequest().url.queryParameter("action"))
    }

    @Test fun `each kind asks for its own categories`() = runBlocking {
        val expected = mapOf(
            ContentKind.LIVE to "get_live_categories",
            ContentKind.VOD to "get_vod_categories",
            ContentKind.SERIES to "get_series_categories",
        )
        for ((kind, action) in expected) {
            enqueue("[]")
            assertTrue(provider.categories(kind).isEmpty())
            assertEquals(action, server.takeRequest().url.queryParameter("action"))
        }
    }

    @Test fun `live streams tolerate every field shape`() = runBlocking {
        enqueue(fixture("live_streams.json"))
        val channels = provider.liveChannels().toList().flatten()
        assertEquals(listOf(101L, 102L, 103L, 105L, 107L), channels.map { it.streamId })

        val bbc = channels[0]
        assertEquals(1, bbc.num)
        assertEquals("BBC One HD", bbc.name)
        assertEquals("http://logos.example.test/bbc1.png", bbc.logo)
        assertEquals("bbcone.uk", bbc.epgChannelId)
        assertEquals("12", bbc.categoryId)
        assertTrue(bbc.hasArchive)
        assertEquals(7, bbc.archiveDays)
        assertFalse(bbc.isAdult)

        val itv = channels[1]
        assertEquals(2, itv.num)
        assertEquals("ITV 1", itv.name)
        assertNull("empty icon becomes null", itv.logo)
        assertNull(itv.epgChannelId)
        assertEquals("12", itv.categoryId)
        assertFalse(itv.hasArchive)

        val sparse = channels[2]
        assertEquals(0, sparse.num)
        assertEquals("Channel 103", sparse.name)
        assertNull("empty epg id becomes null", sparse.epgChannelId)
        assertEquals("falls back to category_ids", "7", sparse.categoryId)
        assertTrue(sparse.hasArchive)
        assertEquals(3, sparse.archiveDays)
        assertTrue(sparse.isAdult)

        assertEquals("float-typed id", 105L, channels[3].streamId)
        assertNull(channels[3].categoryId)

        val odd = channels[4]
        assertEquals(7, odd.num)
        assertTrue(odd.hasArchive)
        assertEquals("negative duration clamps to 0", 0, odd.archiveDays)
        assertNull("the literal string null is not an id", odd.epgChannelId)

        assertEquals("get_live_streams", server.takeRequest().url.queryParameter("action"))
    }

    @Test fun `vod streams`() = runBlocking {
        enqueue(fixture("vod_streams.json"))
        val items = provider.vodItems().toList().flatten()
        assertEquals(4, items.size)
        assertEquals("mkv", items[0].extension)
        assertEquals(7.4, items[0].rating!!, 0.001)
        assertEquals(1700000100L, items[0].addedAt)
        assertEquals("44", items[1].categoryId)
        assertEquals("leading dot stripped", "mp4", items[1].extension)
        assertEquals(8.0, items[1].rating!!, 0.001)
        assertEquals("missing extension defaults", "mp4", items[2].extension)
        assertNull(items[2].rating)
        assertNull(items[2].addedAt)
        assertNull(items[2].categoryId)
        assertNull("non-numeric rating", items[3].rating)
        assertEquals("get_vod_streams", server.takeRequest().url.queryParameter("action"))
    }

    @Test fun `series returned as an object keyed by index`() = runBlocking {
        enqueue(fixture("series.json"))
        val items = provider.seriesItems().toList().flatten()
        assertEquals(listOf(501L, 502L), items.map { it.seriesId })
        assertEquals("Things happen.", items[0].plot)
        assertEquals(1700000300L, items[0].lastModified)
        assertNull(items[1].cover)
        assertNull(items[1].plot)
        assertEquals("61", items[1].categoryId)
        assertEquals("get_series", server.takeRequest().url.queryParameter("action"))
    }

    @Test fun `empty-ish bodies mean an empty list`() = runBlocking {
        for (body in listOf("[]", "", "null", "false", "{}", "  \n[]", "﻿[]")) {
            enqueue(body)
            assertTrue("body '$body'", provider.liveChannels().toList().flatten().isEmpty())
        }
    }

    @Test fun `large list arrives in batches`() = runBlocking {
        val body = (1..1234).joinToString(",", "[", "]") { """{"stream_id":$it,"name":"C$it"}""" }
        enqueue(body)
        val batches = provider.liveChannels().toList()
        assertEquals(listOf(500, 500, 234), batches.map { it.size })
        assertEquals((1L..1234L).toList(), batches.flatten().map { it.streamId })
    }

    @Test fun `auth rejection on a list endpoint`() {
        enqueue(fixture("account_rejected.json"))
        assertThrows(ProviderException.Auth::class.java) {
            runBlocking { provider.liveChannels().toList() }
        }
    }

    // --- details ---

    @Test fun `series episodes across seasons with messy fields`() = runBlocking {
        enqueue(fixture("series_info.json"))
        val episodes = provider.episodes(501)
        assertEquals(listOf(7001L, 7002L, 7010L), episodes.map { it.id })
        assertEquals(listOf(1, 1, 2), episodes.map { it.season })
        assertEquals("mkv", episodes[0].extension)
        assertEquals(2700, episodes[0].durationSecs)
        assertEquals("It begins.", episodes[0].plot)
        assertEquals("Episode 2", episodes[1].title)
        assertEquals("mp4", episodes[1].extension)
        assertEquals("season taken from the key", 2, episodes[2].season)
        assertEquals(3000, episodes[2].durationSecs)
        val request = server.takeRequest()
        assertEquals("get_series_info", request.url.queryParameter("action"))
        assertEquals("501", request.url.queryParameter("series_id"))
    }

    @Test fun `series with no episodes or a non-object body`() = runBlocking {
        for (body in listOf("""{"info":{},"episodes":[]}""", "[]", "", "null")) {
            enqueue(body)
            assertTrue(body, provider.episodes(1).isEmpty())
        }
    }

    @Test fun `vod details`() = runBlocking {
        enqueue(fixture("vod_info.json"))
        val details = provider.vodDetails(9001)!!
        assertEquals("A plot.", details.plot)
        assertEquals("2024", details.year)
        assertEquals(6120, details.durationSecs)
        assertEquals("http://img.example.test/bd.jpg", details.backdrop)
        enqueue("""{"info":[],"movie_data":{}}""")
        assertNull(provider.vodDetails(9002))
    }

    // --- epg ---

    @Test fun `epg stream is handed over with its validators`() = runBlocking {
        server.enqueue(
            MockResponse.Builder().body("<tv></tv>").addHeader("ETag", "\"v1\"")
                .addHeader("Last-Modified", "Sat, 12 Dec 2026 10:00:00 GMT").build(),
        )
        val result = provider.epg(null) { download ->
            download.stream.bufferedReader().readText() to download.validators
        }!!
        assertEquals("<tv></tv>", result.first)
        assertEquals("\"v1\"", result.second.etag)
        val request = server.takeRequest()
        assertEquals("/xmltv.php", request.url.encodedPath)
        assertEquals(USER, request.url.queryParameter("username"))
        assertNull(request.headers["If-None-Match"])
    }

    @Test fun `epg not modified returns null without consuming`() = runBlocking {
        enqueue("", 304)
        val previous = dev.iptiv.provider.EpgValidators("\"v1\"", "Sat, 12 Dec 2026 10:00:00 GMT")
        assertNull(provider.epg(previous) { error("must not be called") })
        val request = server.takeRequest()
        assertEquals("\"v1\"", request.headers["If-None-Match"])
        assertEquals("Sat, 12 Dec 2026 10:00:00 GMT", request.headers["If-Modified-Since"])
    }

    @Test fun `epg with unchanged validators is skipped even when the server sends 200`() = runBlocking {
        server.enqueue(MockResponse.Builder().body("<tv></tv>").addHeader("Last-Modified", "same").build())
        assertNull(provider.epg(dev.iptiv.provider.EpgValidators(null, "same")) { error("must not be called") })
        server.enqueue(MockResponse.Builder().body("<tv></tv>").addHeader("Last-Modified", "newer").build())
        assertEquals("ok", provider.epg(dev.iptiv.provider.EpgValidators(null, "same")) { "ok" })
    }

    @Test fun `epg server error`() {
        enqueue("", 500)
        assertThrows(ProviderException.Http::class.java) { runBlocking { provider.epg(null) { } } }
    }

    // --- failures ---

    @Test fun `html error page is malformed`() {
        enqueue("<html><body>502 Bad Gateway</body></html>")
        assertThrows(ProviderException.Malformed::class.java) {
            runBlocking { provider.liveChannels().toList() }
        }
    }

    @Test fun `truncated json is malformed`() {
        enqueue("""[{"stream_id":1,"name":"A"},{"stream_id":2,"na""")
        assertThrows(ProviderException.Malformed::class.java) {
            runBlocking { provider.liveChannels().toList() }
        }
    }

    @Test fun `server error carries the status code`() {
        enqueue("oops", 503)
        val error = assertThrows(ProviderException.Http::class.java) {
            runBlocking { provider.liveChannels().toList() }
        }
        assertEquals(503, error.code)
    }

    @Test fun `network failure never exposes credentials`() {
        server.enqueue(MockResponse.Builder().onRequestStart(SocketEffect.CloseSocket()).build())
        val error = assertThrows(ProviderException.Network::class.java) {
            runBlocking { XtreamProvider(credentials, OkHttpClient.Builder().retryOnConnectionFailure(false).build()).account() }
        }
        val text = error.toString() + error.cause
        assertFalse(text, USER in text)
        assertFalse(text, PASS in text)
        assertFalse(text, "p%40ss" in text)
    }

    // --- urls ---

    @Test fun `playback urls`() {
        val base = server.url("/").toString().trimEnd('/')
        assertEquals("$base/live/user%20name/p@ss%2Fw%3Frd&1/101.ts", provider.liveUrl(101))
        assertEquals("$base/movie/user%20name/p@ss%2Fw%3Frd&1/9001.mkv", provider.vodUrl(9001, "mkv"))
        assertEquals("$base/series/user%20name/p@ss%2Fw%3Frd&1/77.mp4", provider.episodeUrl(77, ".mp4"))
    }

    @Test fun `catch-up url uses server-local time`() {
        val base = server.url("/").toString().trimEnd('/')
        // 2026-07-01 18:30 UTC is 20:30 in Amsterdam (summer time).
        val start = 1782930600L
        assertEquals(
            "$base/timeshift/user%20name/p@ss%2Fw%3Frd&1/90/2026-07-01:20-30/101.ts",
            provider.catchupUrl(101, start, 90, ZoneId.of("Europe/Amsterdam")),
        )
        assertEquals(
            "$base/timeshift/user%20name/p@ss%2Fw%3Frd&1/1/2026-07-01:18-30/101.ts",
            provider.catchupUrl(101, start, 0, ZoneId.of("UTC")),
        )
    }

    @Test fun `origin has no path or credentials`() {
        val nested = XtreamProvider(XtreamCredentials(server.url("/panel/"), USER, PASS), client)
        assertEquals("http://${server.hostName}:${server.port}", nested.origin)
    }

    private companion object {
        const val USER = "user name"
        const val PASS = "p@ss/w?rd&1"
    }
}
