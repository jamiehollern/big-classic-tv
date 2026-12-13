package dev.iptiv.data.sync

import android.os.Process
import android.util.Log
import android.util.Xml
import dev.iptiv.data.AppSettings
import dev.iptiv.data.ProviderFactory
import dev.iptiv.data.db.CatalogueDao
import dev.iptiv.data.db.EpgDao
import dev.iptiv.data.db.EpgMetaEntity
import dev.iptiv.data.db.EpgUnmatchedEntity
import dev.iptiv.data.db.ProgrammeEntity
import dev.iptiv.data.db.SyncDao
import dev.iptiv.data.db.SyncKind
import dev.iptiv.data.profile.Profile
import dev.iptiv.provider.EpgValidators
import dev.iptiv.provider.Provider
import dev.iptiv.provider.ProviderException
import dev.iptiv.provider.xmltv.XmltvParser
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.FilterInputStream
import java.io.InputStream
import javax.inject.Inject

/**
 * Streams the provider's XMLTV guide into Room. The file is parsed while it
 * downloads and written in batches, so memory stays flat whatever its size.
 * Rows are upserted in place under a new generation and stale rows removed at the
 * end, so the guide on screen is never empty or half-written.
 */
class EpgIngestor internal constructor(
    private val providerFor: (Profile) -> Provider,
    private val catalogue: CatalogueDao,
    private val epg: EpgDao,
    private val sync: SyncDao,
    private val pastHours: () -> Int,
    private val futureHours: () -> Int,
    private val newParser: () -> XmlPullParser,
    private val clock: () -> Long,
    private val onIngestThread: () -> Unit = {},
) {
    @Inject constructor(
        providers: ProviderFactory, catalogue: CatalogueDao, epg: EpgDao, sync: SyncDao, settings: AppSettings,
    ) : this(
        providers::create, catalogue, epg, sync,
        { settings.epgPastHours.value }, { settings.epgFutureHours.value },
        { Xml.newPullParser() }, System::currentTimeMillis,
        // Ingest must never compete with the UI or the player for CPU.
        { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) },
    )

    private class Result(
        val stored: Int, val seen: Map<String, String?>, val validators: EpgValidators, val bytes: Long,
    )

    suspend fun ingest(profile: Profile): SyncOutcome {
        val id = profile.id
        val startedAt = clock()
        sync.markAttempt(id, SyncKind.EPG, startedAt)
        return try {
            val wanted = catalogue.epgIds(id).toHashSet()
            val from = startedAt / 1000 - pastHours() * 3600L
            val to = startedAt / 1000 + futureHours() * 3600L
            val meta = epg.metaNow(id)
            // With nothing stored yet, always download, whatever the validators say.
            val previous = meta?.takeIf { it.programmeCount > 0 }?.let { EpgValidators(it.etag, it.lastModified) }

            val result = if (wanted.isEmpty()) null else providerFor(profile).epg(previous) { download ->
                onIngestThread()
                val counting = CountingStream(download.stream)
                val stored = parseInto(counting, id, wanted, from, to, generation = startedAt)
                Result(stored.first, stored.second, download.validators, counting.count)
            }

            if (result == null) {
                // Unchanged since last time: only age out what has left the window.
                epg.dropOld(id, from)
            } else {
                // Never prune on an empty parse: that is a broken file, not an empty guide.
                if (result.stored > 0) epg.pruneProgrammes(id, startedAt, from)
                val unmatched = result.seen.filterKeys { it.lowercase() !in wanted }
                epg.replaceUnmatched(id, unmatched.map { (xmltvId, name) -> EpgUnmatchedEntity(id, xmltvId, name) })
                val duration = clock() - startedAt
                epg.upsertMeta(
                    EpgMetaEntity(
                        profileId = id,
                        etag = result.validators.etag,
                        lastModified = result.validators.lastModified,
                        programmeCount = result.stored,
                        matchedChannels = result.seen.size - unmatched.size,
                        unmatchedChannels = unmatched.size,
                        bytesRead = result.bytes,
                        durationMs = duration,
                    ),
                )
                Log.i(TAG, "epg: ${result.stored} programmes, ${result.bytes / 1024} KB, ${duration} ms")
            }
            sync.markSuccess(id, SyncKind.EPG, clock())
            SyncOutcome.SUCCESS
        } catch (e: ProviderException) {
            sync.markFailure(id, SyncKind.EPG, e.message.orEmpty())
            if (e is ProviderException.Auth) SyncOutcome.FAILED else SyncOutcome.RETRY
        } catch (e: XmlPullParserException) {
            sync.markFailure(id, SyncKind.EPG, "The guide file was not valid XML")
            SyncOutcome.RETRY
        }
    }

    /** Returns the number of programmes stored and every channel id seen with its display name. */
    private fun parseInto(
        input: InputStream, profileId: Long, wanted: Set<String>, from: Long, to: Long, generation: Long,
    ): Pair<Int, Map<String, String?>> {
        val seen = HashMap<String, String?>()
        // XMLTV ids as written -> lower-cased id if a channel wants it, "" if not. Avoids
        // lower-casing the same few thousand ids a million times.
        val keys = HashMap<String, String>()
        val batch = ArrayList<ProgrammeEntity>(BATCH)
        var stored = 0
        fun flush() {
            if (batch.isEmpty()) return
            epg.upsertProgrammes(ArrayList(batch))
            stored += batch.size
            batch.clear()
        }
        XmltvParser(newParser).parse(
            input,
            accept = { channel, start, stop ->
                stop > from && start < to &&
                    keys.getOrPut(channel) { channel.lowercase().takeIf { it in wanted }.orEmpty() }.isNotEmpty()
            },
            onChannel = { id, name -> seen[id] = name },
            onProgramme = { p ->
                batch += ProgrammeEntity(
                    profileId = profileId,
                    epgId = keys.getValue(p.channelId),
                    startUtc = p.startUtc,
                    endUtc = p.endUtc,
                    title = p.title.take(MAX_TITLE),
                    description = p.description?.take(MAX_DESCRIPTION),
                    generation = generation,
                )
                if (batch.size >= BATCH) flush()
            },
        )
        flush()
        return stored to seen
    }

    private class CountingStream(input: InputStream) : FilterInputStream(input) {
        var count = 0L
        override fun read(): Int = super.read().also { if (it >= 0) count++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also { if (it > 0) count += it }
    }

    private companion object {
        const val TAG = "BigClassic"
        const val BATCH = 2_000
        const val MAX_TITLE = 200
        const val MAX_DESCRIPTION = 600
    }
}
