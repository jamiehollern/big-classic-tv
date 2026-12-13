package dev.iptiv.data.sync

import dev.iptiv.data.db.AccountEntity
import dev.iptiv.data.db.CatalogueDao
import dev.iptiv.data.db.CategoryEntity
import dev.iptiv.data.db.ChannelEntity
import dev.iptiv.data.db.SeriesEntity
import dev.iptiv.data.db.SyncDao
import dev.iptiv.data.db.SyncKind
import dev.iptiv.data.db.SyncStateEntity
import dev.iptiv.data.db.VodEntity
import dev.iptiv.data.profile.Profile
import dev.iptiv.provider.AccountInfo
import dev.iptiv.provider.Category
import dev.iptiv.provider.ContentKind
import dev.iptiv.provider.LiveChannel
import dev.iptiv.provider.Provider
import dev.iptiv.provider.ProviderException
import dev.iptiv.provider.SeriesItem
import dev.iptiv.provider.VodItem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneId

class CatalogueSynchronizerTest {
    private val profile = Profile(1, "Test", "tv.example.test", "u", "p")
    private val catalogue = FakeCatalogueDao()
    private val sync = FakeSyncDao()
    private var now = 1000L
    private val provider = FakeProvider()
    private val synchronizer = CatalogueSynchronizer({ provider }, catalogue, sync) { now }

    @Test fun `first sync stores everything in provider order`() = runBlocking {
        provider.channels = listOf(listOf(channel(30), channel(10)), listOf(channel(20)))
        assertEquals(SyncOutcome.SUCCESS, synchronizer.sync(profile))
        assertEquals(listOf(30L, 10L, 20L), catalogue.channels.values.sortedBy { it.sortIndex }.map { it.streamId })
        assertEquals(listOf("A", "B"), catalogue.categories.values.filter { it.kind == ContentKind.LIVE }.map { it.categoryId })
        assertEquals(2, sync.account?.maxConnections)
        assertEquals(1000L, sync.states[SyncKind.CATALOGUE]?.lastSuccessAt)
        assertNull(sync.states[SyncKind.CATALOGUE]?.lastError)
    }

    @Test fun `channels the provider dropped are pruned, kept ones are updated`() = runBlocking {
        provider.channels = listOf(listOf(channel(1), channel(2), channel(3)))
        synchronizer.sync(profile)
        now = 2000L
        provider.channels = listOf(listOf(channel(3, "Renamed"), channel(1)))
        synchronizer.sync(profile)
        assertEquals(setOf(1L, 3L), catalogue.channels.keys)
        assertEquals("Renamed", catalogue.channels[3L]?.name)
        assertEquals(0, catalogue.channels[3L]?.sortIndex)
    }

    @Test fun `an empty answer never wipes the cache`() = runBlocking {
        provider.channels = listOf(listOf(channel(1), channel(2)))
        synchronizer.sync(profile)
        now = 2000L
        provider.channels = emptyList()
        provider.liveCategories = emptyList()
        assertEquals(SyncOutcome.SUCCESS, synchronizer.sync(profile))
        assertEquals(setOf(1L, 2L), catalogue.channels.keys)
        assertEquals(2, catalogue.categories.size)
    }

    @Test fun `a failure midway keeps old rows and records the error`() = runBlocking {
        provider.channels = listOf(listOf(channel(1), channel(2)))
        synchronizer.sync(profile)
        now = 2000L
        provider.channels = listOf(listOf(channel(9)))
        provider.failChannelsWith = ProviderException.Http(502)
        assertEquals(SyncOutcome.RETRY, synchronizer.sync(profile))
        assertEquals("nothing pruned, and no half-downloaded list written", setOf(1L, 2L), catalogue.channels.keys)
        val state = sync.states.getValue(SyncKind.CATALOGUE)
        assertEquals(1000L, state.lastSuccessAt)
        assertEquals(2000L, state.lastAttemptAt)
        assertNotNull(state.lastError)
    }

    @Test fun `rejected credentials are not retried`() = runBlocking {
        provider.failAccountWith = ProviderException.Auth()
        assertEquals(SyncOutcome.FAILED, synchronizer.sync(profile))
    }

    private fun channel(id: Long, name: String = "C$id") =
        LiveChannel(id, id.toInt(), name, null, null, "A", hasArchive = false, archiveDays = 0, isAdult = false)

    private class FakeProvider : Provider {
        var channels: List<List<LiveChannel>> = emptyList()
        var liveCategories = listOf(Category("A", "Alpha"), Category("B", "Beta"))
        var failChannelsWith: ProviderException? = null
        var failAccountWith: ProviderException? = null

        override suspend fun account(): AccountInfo {
            failAccountWith?.let { throw it }
            return AccountInfo("Active", null, 2, 0, false, listOf("ts"), "UTC")
        }
        override suspend fun categories(kind: ContentKind) = if (kind == ContentKind.LIVE) liveCategories else emptyList()
        override fun liveChannels(): Flow<List<LiveChannel>> = flow {
            channels.forEach { emit(it) }
            failChannelsWith?.let { throw it }
        }
        override fun vodItems(): Flow<List<VodItem>> = emptyFlow()
        override fun seriesItems(): Flow<List<SeriesItem>> = emptyFlow()
        override suspend fun episodes(seriesId: Long) = emptyList<dev.iptiv.provider.Episode>()
        override suspend fun vodDetails(streamId: Long): dev.iptiv.provider.VodDetails? = null
        override suspend fun <T> epg(previous: dev.iptiv.provider.EpgValidators?, consume: (dev.iptiv.provider.EpgDownload) -> T): T? = null
        override fun liveUrl(streamId: Long) = ""
        override fun vodUrl(streamId: Long, extension: String) = ""
        override fun episodeUrl(episodeId: Long, extension: String) = ""
        override fun catchupUrl(streamId: Long, startEpochSec: Long, durationMin: Int, serverZone: ZoneId) = ""
        override val origin = "http://tv.example.test"
    }

    /** Only the calls the synchronizer makes are real; the rest of the DAO is not under test. */
    private class FakeCatalogueDao(
        private val unused: CatalogueDao = java.lang.reflect.Proxy.newProxyInstance(
            CatalogueDao::class.java.classLoader, arrayOf(CatalogueDao::class.java),
        ) { _, method, _ -> error("unexpected call to ${method.name}") } as CatalogueDao,
    ) : CatalogueDao by unused {
        val categories = LinkedHashMap<Pair<ContentKind, String>, CategoryEntity>()
        val channels = LinkedHashMap<Long, ChannelEntity>()

        override suspend fun upsertCategories(rows: List<CategoryEntity>) = rows.forEach { categories[it.kind to it.categoryId] = it }
        override suspend fun upsertChannels(rows: List<ChannelEntity>) = rows.forEach { channels[it.streamId] = it }
        override suspend fun upsertVod(rows: List<VodEntity>) = Unit
        override suspend fun upsertSeries(rows: List<SeriesEntity>) = Unit
        override suspend fun pruneCategories(profileId: Long, kind: ContentKind, stamp: Long) {
            categories.values.removeAll { it.kind == kind && it.syncStamp != stamp }
        }
        override suspend fun pruneChannels(profileId: Long, stamp: Long) { channels.values.removeAll { it.syncStamp != stamp } }
        override suspend fun pruneVod(profileId: Long, stamp: Long) = Unit
        override suspend fun pruneSeries(profileId: Long, stamp: Long) = Unit
    }

    private class FakeSyncDao : SyncDao {
        var account: AccountEntity? = null
        val states = HashMap<SyncKind, SyncStateEntity>()

        override suspend fun upsertAccount(row: AccountEntity) { account = row }
        override fun account(profileId: Long) = flowOf(account)
        override suspend fun accountNow(profileId: Long) = account
        override suspend fun upsertState(row: SyncStateEntity) { states[row.kind] = row }
        override suspend fun stateNow(profileId: Long, kind: SyncKind) = states[kind]
        override fun state(profileId: Long, kind: SyncKind) = flowOf(states[kind])
    }
}
