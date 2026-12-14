package dev.iptiv.data.sync

import dev.iptiv.data.ProviderFactory
import dev.iptiv.data.db.CatalogueDao
import dev.iptiv.data.db.CategoryEntity
import dev.iptiv.data.db.ChannelEntity
import dev.iptiv.data.db.SeriesEntity
import dev.iptiv.data.db.SyncDao
import dev.iptiv.data.db.SyncKind
import dev.iptiv.data.db.VodEntity
import dev.iptiv.data.profile.Profile
import dev.iptiv.data.profile.toEntity
import dev.iptiv.provider.ContentKind
import dev.iptiv.provider.Provider
import dev.iptiv.provider.ProviderException
import javax.inject.Inject

enum class SyncOutcome { SUCCESS, RETRY, FAILED }

/**
 * Copies the provider's catalogue into Room. Live TV goes first so the guide is
 * usable as early as possible. Each list is decoded as it downloads and then written in
 * one go: one write means every screen watching that table re-reads it once, not once
 * per batch. Rows the provider no longer lists are pruned at the end of each section.
 */
class CatalogueSynchronizer internal constructor(
    private val providerFor: (Profile) -> Provider,
    private val catalogue: CatalogueDao,
    private val sync: SyncDao,
    private val clock: () -> Long,
) {
    @Inject constructor(providers: ProviderFactory, catalogue: CatalogueDao, sync: SyncDao) :
        this(providers::create, catalogue, sync, System::currentTimeMillis)

    suspend fun sync(profile: Profile): SyncOutcome {
        val id = profile.id
        val stamp = clock()
        sync.markAttempt(id, SyncKind.CATALOGUE, stamp)
        return try {
            val provider = providerFor(profile)
            sync.upsertAccount(provider.account().toEntity(id, stamp))

            syncCategories(provider, id, ContentKind.LIVE, stamp)
            syncChannels(provider, id, stamp)
            syncCategories(provider, id, ContentKind.VOD, stamp)
            syncVod(provider, id, stamp)
            syncCategories(provider, id, ContentKind.SERIES, stamp)
            syncSeries(provider, id, stamp)

            sync.markSuccess(id, SyncKind.CATALOGUE, clock())
            SyncOutcome.SUCCESS
        } catch (e: ProviderException) {
            // ProviderException messages are credential-free by construction.
            sync.markFailure(id, SyncKind.CATALOGUE, e.message.orEmpty())
            if (e is ProviderException.Auth) SyncOutcome.FAILED else SyncOutcome.RETRY
        }
    }

    private suspend fun syncCategories(provider: Provider, id: Long, kind: ContentKind, stamp: Long) {
        val rows = provider.categories(kind).mapIndexed { index, c ->
            CategoryEntity(id, kind, c.id, c.name, index, stamp)
        }
        // An empty answer is far more likely a provider glitch than a real empty
        // catalogue, so it never wipes what we have.
        if (rows.isEmpty()) return
        catalogue.upsertCategories(rows)
        catalogue.pruneCategories(id, kind, stamp)
    }

    private suspend fun syncChannels(provider: Provider, id: Long, stamp: Long) {
        var index = 0
        val rows = ArrayList<ChannelEntity>()
        provider.liveChannels().collect { batch ->
            rows.addAll(batch.map { c ->
                ChannelEntity(
                    profileId = id, streamId = c.streamId, sortIndex = index++, providerNum = c.num,
                    name = c.name, logo = c.logo, epgChannelId = c.epgChannelId, categoryId = c.categoryId,
                    hasArchive = c.hasArchive, archiveDays = c.archiveDays, isAdult = c.isAdult, syncStamp = stamp,
                )
            })
        }
        if (rows.isEmpty()) return
        catalogue.upsertChannels(rows)
        catalogue.pruneChannels(id, stamp)
    }

    private suspend fun syncVod(provider: Provider, id: Long, stamp: Long) {
        var index = 0
        val rows = ArrayList<VodEntity>()
        provider.vodItems().collect { batch ->
            rows.addAll(batch.map { v ->
                VodEntity(
                    profileId = id, streamId = v.streamId, sortIndex = index++, name = v.name, poster = v.poster,
                    categoryId = v.categoryId, extension = v.extension, rating = v.rating, addedAt = v.addedAt,
                    syncStamp = stamp, year = v.year,
                )
            })
        }
        if (rows.isEmpty()) return
        catalogue.upsertVod(rows)
        catalogue.pruneVod(id, stamp)
    }

    private suspend fun syncSeries(provider: Provider, id: Long, stamp: Long) {
        var index = 0
        val rows = ArrayList<SeriesEntity>()
        provider.seriesItems().collect { batch ->
            rows.addAll(batch.map { s ->
                SeriesEntity(
                    profileId = id, seriesId = s.seriesId, sortIndex = index++, name = s.name, cover = s.cover,
                    categoryId = s.categoryId, plot = s.plot, rating = s.rating, lastModified = s.lastModified,
                    syncStamp = stamp, year = s.year,
                )
            })
        }
        if (rows.isEmpty()) return
        catalogue.upsertSeries(rows)
        catalogue.pruneSeries(id, stamp)
    }
}
