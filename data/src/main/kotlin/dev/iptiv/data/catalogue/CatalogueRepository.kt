package dev.iptiv.data.catalogue

import dev.iptiv.data.db.AccountEntity
import dev.iptiv.data.db.CatalogueCounts
import dev.iptiv.data.db.CatalogueDao
import dev.iptiv.data.db.CategoryEntity
import dev.iptiv.data.db.ChannelEntity
import dev.iptiv.data.db.FavouriteEntity
import dev.iptiv.data.db.HiddenCategoryEntity
import dev.iptiv.data.db.RecentEntity
import dev.iptiv.data.db.SyncDao
import dev.iptiv.data.db.SyncKind
import dev.iptiv.data.db.SyncStateEntity
import dev.iptiv.data.db.UserDao
import dev.iptiv.provider.ContentKind
import kotlinx.coroutines.flow.Flow
import dev.iptiv.data.profile.ViewerRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import javax.inject.Inject
import javax.inject.Singleton

/** Which list of channels the guide shows and the remote zaps through. */
sealed interface Lineup {
    val key: String

    data object All : Lineup { override val key = "all" }
    data object Favourites : Lineup { override val key = "fav" }
    data object Recent : Lineup { override val key = "recent" }
    data class Category(val id: String) : Lineup { override val key get() = "cat:$id" }

    companion object {
        fun fromKey(key: String?): Lineup = when {
            key == null || key == "all" -> All
            key == "fav" -> Favourites
            key == "recent" -> Recent
            key.startsWith("cat:") -> Category(key.removePrefix("cat:"))
            else -> All
        }
    }
}

/**
 * Everything the UI shows about live channels comes from here, and so from Room. Lists are
 * narrowed to what the viewer in use may watch, and follow a change of viewer by themselves.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class CatalogueRepository @Inject constructor(
    private val catalogue: CatalogueDao,
    private val sync: SyncDao,
    private val user: UserDao,
    viewers: ViewerRepository,
) {
    private val who = viewers.who

    /** Categories the user has not hidden. */
    fun categories(profileId: Long, kind: ContentKind): Flow<List<CategoryEntity>> =
        who.flatMapLatest { catalogue.visibleCategories(profileId, kind, it.filterId) }

    fun allCategories(profileId: Long, kind: ContentKind): Flow<List<CategoryEntity>> =
        catalogue.categories(profileId, kind)

    /** Emits only when something the screens show has changed, so a sync that changes nothing is silent. */
    fun channels(profileId: Long, lineup: Lineup): Flow<List<ChannelEntity>> = who.flatMapLatest { w ->
        when (lineup) {
            Lineup.All -> catalogue.allChannels(profileId, w.filterId)
            Lineup.Favourites -> catalogue.favouriteChannels(profileId, w.viewerId, w.filterId)
            Lineup.Recent -> catalogue.recentChannels(profileId, w.viewerId, w.filterId)
            is Lineup.Category -> catalogue.channelsInCategory(profileId, lineup.id, w.filterId)
        }
    }.distinctUntilChanged(::sameChannels)

    /** The channel whoever is watching. For recording and other work that is not a viewer's doing. */
    suspend fun channel(profileId: Long, streamId: Long): ChannelEntity? = catalogue.channel(profileId, streamId)

    /** The channel, or null when the viewer in use may not watch it. */
    suspend fun allowedChannel(profileId: Long, streamId: Long): ChannelEntity? =
        catalogue.allowedChannel(profileId, streamId, who.value.filterId)

    /** [number] is the 1-based channel number, which is provider order. */
    suspend fun channelByNumber(profileId: Long, number: Int): ChannelEntity? =
        if (number < 1) null else catalogue.channelAt(profileId, number - 1, who.value.filterId)

    suspend fun searchChannels(profileId: Long, query: String, limit: Int = 30): List<ChannelEntity> =
        catalogue.searchChannels(profileId, query, limit, who.value.filterId)

    // --- user state ---

    fun favouriteIds(profileId: Long): Flow<List<Long>> = who.flatMapLatest { user.favouriteIds(profileId, it.viewerId) }

    suspend fun toggleFavourite(profileId: Long, streamId: Long): Boolean =
        user.toggleFavourite(profileId, who.value.viewerId, streamId, System.currentTimeMillis())

    suspend fun markWatched(profileId: Long, viewerId: Long, streamId: Long) {
        user.upsertRecent(RecentEntity(profileId, viewerId, streamId, System.currentTimeMillis()))
        user.trimRecents(profileId, viewerId, RECENTS_KEPT)
    }

    fun hiddenCategoryIds(profileId: Long, kind: ContentKind): Flow<List<String>> =
        user.hiddenCategoryIds(profileId, kind)

    suspend fun setCategoryHidden(profileId: Long, kind: ContentKind, categoryId: String, hidden: Boolean) {
        if (hidden) user.hideCategory(HiddenCategoryEntity(profileId, kind, categoryId))
        else user.showCategory(profileId, kind, categoryId)
    }

    fun unmatchedEpgCount(profileId: Long): Flow<Int> = user.unmatchedEpgCount(profileId)

    // --- status ---

    fun counts(profileId: Long): Flow<CatalogueCounts> = catalogue.counts(profileId)
    fun account(profileId: Long): Flow<AccountEntity?> = sync.account(profileId)
    suspend fun accountNow(profileId: Long): AccountEntity? = sync.accountNow(profileId)
    fun syncState(profileId: Long, kind: SyncKind): Flow<SyncStateEntity?> = sync.state(profileId, kind)

    private companion object {
        const val RECENTS_KEPT = 30
    }
}

/** Equal apart from the sync stamp, which changes on every refresh. */
internal fun sameChannels(a: List<ChannelEntity>, b: List<ChannelEntity>): Boolean {
    if (a.size != b.size) return false
    for (i in a.indices) {
        val x = a[i]
        val y = b[i]
        if (x.streamId != y.streamId || x.sortIndex != y.sortIndex || x.name != y.name || x.logo != y.logo ||
            x.epgChannelId != y.epgChannelId || x.categoryId != y.categoryId || x.hasArchive != y.hasArchive ||
            x.archiveDays != y.archiveDays || x.providerNum != y.providerNum || x.isAdult != y.isAdult
        ) return false
    }
    return true
}
