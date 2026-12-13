package dev.iptiv.data.real

import dev.iptiv.data.ProviderFactory
import dev.iptiv.data.db.AccountEntity
import dev.iptiv.data.db.CatalogueDao
import dev.iptiv.data.db.CategoryEntity
import dev.iptiv.data.db.ChannelEntity
import dev.iptiv.data.db.EpgDao
import dev.iptiv.data.db.EpgMetaEntity
import dev.iptiv.data.db.EpgUnmatchedEntity
import dev.iptiv.data.db.ProgrammeEntity
import dev.iptiv.data.db.SeriesEntity
import dev.iptiv.data.db.SyncDao
import dev.iptiv.data.db.SyncKind
import dev.iptiv.data.db.SyncStateEntity
import dev.iptiv.data.db.VodEntity
import dev.iptiv.data.profile.Profile
import dev.iptiv.data.sync.CatalogueSynchronizer
import dev.iptiv.data.sync.EpgIngestor
import dev.iptiv.data.sync.SyncOutcome
import dev.iptiv.provider.ContentKind
import dev.iptiv.provider.xmltv.XmltvParser
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.kxml2.io.KXmlParser
import java.lang.reflect.Proxy

/**
 * A whole refresh, as the app does it, against samples of the real provider: the real
 * HTTP client and parsers on one side, in-memory tables on the other.
 */
class RealDataSyncTest {
    private val server = MockWebServer()
    private val catalogue = Tables()
    private val epg = Guide()
    private val sync = SyncStates()
    private val nowMs = RealData.capturedAt * 1000
    private lateinit var profile: Profile
    private lateinit var synchronizer: CatalogueSynchronizer
    private lateinit var ingestor: EpgIngestor

    @Before fun setUp() {
        server.dispatcher = RealData.dispatcher
        server.start()
        profile = Profile(1, "Test", server.url("/").toString(), "user", "pass")
        val providers = ProviderFactory { OkHttpClient() }
        synchronizer = CatalogueSynchronizer(providers::create, catalogue, sync) { nowMs }
        ingestor = EpgIngestor(
            providers::create, catalogue, epg, sync, pastHours = { PAST_HOURS }, futureHours = { FUTURE_HOURS },
            newParser = { KXmlParser() }, clock = { nowMs },
        )
    }

    @After fun tearDown() = server.close()

    @Test fun `the catalogue is stored whole and in provider order`() = runBlocking {
        assertEquals(SyncOutcome.SUCCESS, synchronizer.sync(profile))

        assertEquals(RealData.fact("get_live_streams.kept").toInt(), catalogue.channels.size)
        assertEquals(RealData.fact("get_vod_streams.kept").toInt(), catalogue.vod.size)
        assertEquals(RealData.fact("get_series.kept").toInt(), catalogue.series.size)
        assertEquals("numbered 1..n with no gaps", catalogue.channels.values.indices.toList(), catalogue.channels.values.map { it.sortIndex })
        for (kind in ContentKind.entries) assertTrue("$kind categories", catalogue.categories.keys.any { it.first == kind })
        assertEquals(1, sync.account?.maxConnections)
        assertEquals("Europe/London", sync.account?.serverTimezone)
        assertEquals(nowMs, sync.states[SyncKind.CATALOGUE]?.lastSuccessAt)
        assertNull(sync.states[SyncKind.CATALOGUE]?.lastError)
    }

    @Test fun `a second refresh changes nothing and loses nothing`() = runBlocking {
        synchronizer.sync(profile)
        val before = catalogue.channels.values.map { it.copy(syncStamp = 0) }
        assertEquals(SyncOutcome.SUCCESS, synchronizer.sync(profile))
        assertEquals(before, catalogue.channels.values.map { it.copy(syncStamp = 0) })
    }

    @Test fun `the guide is stored for the channels that have one`() = runBlocking {
        synchronizer.sync(profile)
        assertEquals(SyncOutcome.SUCCESS, ingestor.ingest(profile))

        // Worked out separately from the raw file: what should be on the guide.
        val wanted = catalogue.epgIds(1).toSet()
        val from = RealData.capturedAt - PAST_HOURS * 3600
        val to = RealData.capturedAt + FUTURE_HOURS * 3600
        val expected = HashSet<String>()
        val listed = HashSet<String>()
        XmltvParser { KXmlParser() }.parse(
            RealData.text("xmltv.xml").byteInputStream(),
            accept = { id, start, stop -> id.lowercase() in wanted && stop > from && start < to },
            onChannel = { id, _ -> listed += id.lowercase() },
            onProgramme = { expected += "${it.channelId.lowercase()}@${it.startUtc}" },
        )

        assertTrue("the sample has programmes in the window", expected.size > 100)
        assertEquals(expected, epg.rows.keys)
        assertTrue("ids are stored lower-cased", epg.rows.values.all { it.epgId == it.epgId.lowercase() && it.epgId in wanted })
        assertTrue(epg.rows.values.all { it.title.isNotBlank() && it.endUtc > it.startUtc })
        // The real guide lists a few programmes twice. The table's key (channel, start) keeps
        // one of each, so the count of programmes read can only be the same or higher.
        val read = epg.meta!!.programmeCount
        assertTrue("read $read, stored ${epg.rows.size}", read >= epg.rows.size && read - epg.rows.size < 50)
        assertEquals(listed.count { it in wanted }, epg.meta?.matchedChannels)
        assertTrue("guide channels nothing points at are reported", epg.unmatched.all { it.xmltvId.lowercase() !in wanted })
        assertEquals(RealData.GUIDE_ETAG, epg.meta?.etag)
    }

    @Test fun `an unchanged guide costs one request and no writes`() = runBlocking {
        synchronizer.sync(profile)
        ingestor.ingest(profile)
        val stored = epg.rows.size
        epg.writes = 0
        val requestsBefore = server.requestCount

        assertEquals(SyncOutcome.SUCCESS, ingestor.ingest(profile))
        assertEquals(1, server.requestCount - requestsBefore)
        assertEquals(0, epg.writes)
        assertEquals(stored, epg.rows.size)
    }

    // --- in-memory tables ---

    private class Tables(unused: CatalogueDao = unused()) : CatalogueDao by unused {
        val categories = LinkedHashMap<Pair<ContentKind, String>, CategoryEntity>()
        val channels = LinkedHashMap<Long, ChannelEntity>()
        val vod = LinkedHashMap<Long, VodEntity>()
        val series = LinkedHashMap<Long, SeriesEntity>()

        override suspend fun upsertCategories(rows: List<CategoryEntity>) = rows.forEach { categories[it.kind to it.categoryId] = it }
        override suspend fun upsertChannels(rows: List<ChannelEntity>) = rows.forEach { channels[it.streamId] = it }
        override suspend fun upsertVod(rows: List<VodEntity>) = rows.forEach { vod[it.streamId] = it }
        override suspend fun upsertSeries(rows: List<SeriesEntity>) = rows.forEach { series[it.seriesId] = it }
        override suspend fun pruneCategories(profileId: Long, kind: ContentKind, stamp: Long) {
            categories.values.removeAll { it.kind == kind && it.syncStamp != stamp }
        }
        override suspend fun pruneChannels(profileId: Long, stamp: Long) { channels.values.removeAll { it.syncStamp != stamp } }
        override suspend fun pruneVod(profileId: Long, stamp: Long) { vod.values.removeAll { it.syncStamp != stamp } }
        override suspend fun pruneSeries(profileId: Long, stamp: Long) { series.values.removeAll { it.syncStamp != stamp } }
        override suspend fun epgIds(profileId: Long): List<String> =
            channels.values.mapNotNull { it.epgChannelId?.lowercase() }.distinct()
    }

    private class Guide(unused: EpgDao = unused()) : EpgDao by unused {
        val rows = LinkedHashMap<String, ProgrammeEntity>()
        var unmatched = listOf<EpgUnmatchedEntity>()
        var meta: EpgMetaEntity? = null
        var writes = 0

        override fun upsertProgrammes(rows: List<ProgrammeEntity>) {
            writes++
            rows.forEach { this.rows["${it.epgId}@${it.startUtc}"] = it }
        }
        override suspend fun pruneProgrammes(profileId: Long, generation: Long, keepFrom: Long) {
            rows.values.removeAll { it.generation != generation || it.endUtc < keepFrom }
        }
        override suspend fun dropOld(profileId: Long, keepFrom: Long) { rows.values.removeAll { it.endUtc < keepFrom } }
        override suspend fun replaceUnmatched(profileId: Long, rows: List<EpgUnmatchedEntity>) { unmatched = rows }
        override suspend fun upsertMeta(row: EpgMetaEntity) { meta = row }
        override suspend fun metaNow(profileId: Long) = meta
    }

    private class SyncStates : SyncDao {
        var account: AccountEntity? = null
        val states = HashMap<SyncKind, SyncStateEntity>()

        override suspend fun upsertAccount(row: AccountEntity) { account = row }
        override fun account(profileId: Long) = flowOf(account)
        override suspend fun accountNow(profileId: Long) = account
        override suspend fun upsertState(row: SyncStateEntity) { states[row.kind] = row }
        override suspend fun stateNow(profileId: Long, kind: SyncKind) = states[kind]
        override fun state(profileId: Long, kind: SyncKind) = flowOf(states[kind])
    }

    private companion object {
        const val PAST_HOURS = 6
        const val FUTURE_HOURS = 48

        /** The rest of a DAO, which a refresh must never touch. */
        inline fun <reified T> unused(): T =
            Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
                error("unexpected call to ${method.name}")
            } as T
    }
}
