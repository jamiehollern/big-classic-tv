package dev.iptiv.data.sync

import dev.iptiv.data.db.CatalogueDao
import dev.iptiv.data.db.EpgDao
import dev.iptiv.data.db.EpgMetaEntity
import dev.iptiv.data.db.EpgUnmatchedEntity
import dev.iptiv.data.db.ProgrammeEntity
import dev.iptiv.data.db.SyncDao
import dev.iptiv.data.db.SyncKind
import dev.iptiv.data.db.SyncStateEntity
import dev.iptiv.data.profile.Profile
import dev.iptiv.provider.EpgDownload
import dev.iptiv.provider.EpgValidators
import dev.iptiv.provider.Provider
import dev.iptiv.provider.ProviderException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kxml2.io.KXmlParser
import java.lang.reflect.Proxy
import java.time.OffsetDateTime

class EpgIngestorTest {
    private val profile = Profile(1, "Test", "tv.example.test", "u", "p")
    private val now = OffsetDateTime.parse("2026-12-13T18:10:00Z").toInstant().toEpochMilli()
    private val epg = FakeEpgDao()
    private val sync = FakeSyncState()
    private var body: String? = xml(
        programme("BBCOne.uk", "20261213180000 +0000", "20261213190000 +0000", "On now"),
        programme("BBCOne.uk", "20261213200000 +0100", "20261213210000 +0100", "Next, with offset"),
        programme("BBCOne.uk", "20261213090000 +0000", "20261213100000 +0000", "Before the window"),
        programme("BBCOne.uk", "20261216180000 +0000", "20261216190000 +0000", "After the window"),
        programme("other.fr", "20261213180000 +0000", "20261213190000 +0000", "Unwanted channel"),
    )
    private var validators = EpgValidators("\"v1\"", null)
    private var failWith: ProviderException? = null
    private var requestedWith: EpgValidators? = null

    // A real class, not a proxy: a proxy would wrap the checked ProviderException.
    private inner class FakeProvider(
        unused: Provider = fake { method, _ -> error("unexpected call to $method") },
    ) : Provider by unused {
        override suspend fun <T> epg(previous: EpgValidators?, consume: (EpgDownload) -> T): T? {
            failWith?.let { throw it }
            requestedWith = previous
            val text = body
            return if (text == null || (previous != null && previous.etag == validators.etag)) null
            else consume(EpgDownload(text.byteInputStream(), validators))
        }
    }

    private val provider: Provider = FakeProvider()
    private val catalogue = fake<CatalogueDao> { method, _ ->
        check(method == "epgIds") { "unexpected $method" }
        listOf("bbcone.uk", "itv1.uk")
    }
    private val ingestor = EpgIngestor(
        { provider }, catalogue, epg, sync.dao, pastHours = { 6 }, futureHours = { 48 },
        newParser = { KXmlParser() }, clock = { now },
    )

    @Test fun `stores wanted programmes inside the window in UTC`() = runBlocking {
        assertEquals(SyncOutcome.SUCCESS, ingestor.ingest(profile))
        assertEquals(listOf("On now", "Next, with offset"), epg.rows.values.map { it.title })
        val next = epg.rows.values.last()
        assertEquals("lower-cased id", "bbcone.uk", next.epgId)
        assertEquals(OffsetDateTime.parse("2026-12-13T19:00:00Z").toEpochSecond(), next.startUtc)
        assertEquals(now, sync.states[SyncKind.EPG]?.lastSuccessAt)
        assertEquals(2, epg.meta?.programmeCount)
        assertEquals(1, epg.meta?.matchedChannels)
        assertEquals(listOf("other.fr"), epg.unmatched.map { it.xmltvId })
        assertTrue(epg.meta!!.bytesRead > 0)
    }

    @Test fun `stale programmes are removed after a good ingest`() = runBlocking {
        epg.rows["old"] = ProgrammeEntity(1, "bbcone.uk", 5, 6, "Gone from the guide", null, generation = 1)
        ingestor.ingest(profile)
        assertNull(epg.rows["old"])
        assertEquals(2, epg.rows.size)
    }

    @Test fun `unchanged file is not parsed again`() = runBlocking {
        ingestor.ingest(profile)
        epg.upserts = 0
        assertEquals(SyncOutcome.SUCCESS, ingestor.ingest(profile))
        assertEquals("\"v1\"", requestedWith?.etag)
        assertEquals(0, epg.upserts)
        assertEquals(2, epg.rows.size)
    }

    @Test fun `an empty or broken guide never wipes the stored one`() = runBlocking {
        ingestor.ingest(profile)
        validators = EpgValidators("\"v2\"", null)
        body = "<tv></tv>"
        assertEquals(SyncOutcome.SUCCESS, ingestor.ingest(profile))
        assertEquals(2, epg.rows.size)

        validators = EpgValidators("\"v3\"", null)
        body = "<tv><programme start=\"20261213180000 +0000\" stop=\"2026121319"
        assertEquals(SyncOutcome.RETRY, ingestor.ingest(profile))
        assertEquals(2, epg.rows.size)
        assertNotNull(sync.states[SyncKind.EPG]?.lastError)
    }

    @Test fun `provider failure is recorded and retried`() = runBlocking {
        failWith = ProviderException.Http(503)
        assertEquals(SyncOutcome.RETRY, ingestor.ingest(profile))
        assertTrue(sync.states[SyncKind.EPG]!!.lastError!!.contains("503"))
    }

    private fun programme(channel: String, start: String, stop: String, title: String) =
        "<programme start=\"$start\" stop=\"$stop\" channel=\"$channel\"><title>$title</title></programme>"

    private fun xml(vararg programmes: String) =
        "<tv><channel id=\"BBCOne.uk\"><display-name>BBC One</display-name></channel>" +
            "<channel id=\"other.fr\"><display-name>Autre</display-name></channel>${programmes.joinToString("")}</tv>"

    private class FakeEpgDao(
        private val unused: EpgDao = fake { method, _ -> error("unexpected call to $method") },
    ) : EpgDao by unused {
        val rows = LinkedHashMap<String, ProgrammeEntity>()
        var unmatched = listOf<EpgUnmatchedEntity>()
        var meta: EpgMetaEntity? = null
        var upserts = 0

        override fun upsertProgrammes(rows: List<ProgrammeEntity>) {
            upserts++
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

    private class FakeSyncState {
        val states = HashMap<SyncKind, SyncStateEntity>()
        val dao: SyncDao = fake { method, args ->
            when (method) {
                "upsertState" -> (args[0] as SyncStateEntity).let { states[it.kind] = it }
                "stateNow" -> states[args[1] as SyncKind]
                "markAttempt" -> edit(args) { it.copy(lastAttemptAt = args[2] as Long) }
                "markSuccess" -> edit(args) { it.copy(lastSuccessAt = args[2] as Long, lastError = null) }
                "markFailure" -> edit(args) { it.copy(lastError = args[2] as String) }
                else -> error("unexpected $method")
            }
        }
        private fun edit(args: Array<Any?>, change: (SyncStateEntity) -> SyncStateEntity) {
            val kind = args[1] as SyncKind
            states[kind] = change(states[kind] ?: SyncStateEntity(args[0] as Long, kind))
        }
    }
}

/** A dynamic stand-in for an interface: [handler] gets the method name and its arguments. */
private inline fun <reified T> fake(crossinline handler: (String, Array<Any?>) -> Any?): T =
    Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
        // Suspend functions carry a trailing Continuation; these fakes answer synchronously.
        val real = (args ?: emptyArray()).filterNot { it is kotlin.coroutines.Continuation<*> }.toTypedArray()
        val result = handler(method.name, real)
        if (result == Unit) Unit else result
    } as T
