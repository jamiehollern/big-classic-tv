package dev.iptiv.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import dev.iptiv.provider.ContentKind
import kotlinx.coroutines.flow.Flow

data class CatalogueCounts(val channels: Int, val movies: Int, val series: Int)

private const val NOT_HIDDEN =
    "(c.category_id IS NULL OR c.category_id NOT IN " +
        "(SELECT h.category_id FROM hidden_category h WHERE h.profile_id = :profileId AND h.kind = 'LIVE'))"

@Dao
interface CatalogueDao {
    // --- writes (sync layer only) ---

    @Upsert suspend fun upsertCategories(rows: List<CategoryEntity>)
    @Upsert suspend fun upsertChannels(rows: List<ChannelEntity>)
    @Upsert suspend fun upsertVod(rows: List<VodEntity>)
    @Upsert suspend fun upsertSeries(rows: List<SeriesEntity>)

    @Query("DELETE FROM category WHERE profile_id = :profileId AND kind = :kind AND sync_stamp != :stamp")
    suspend fun pruneCategories(profileId: Long, kind: ContentKind, stamp: Long)

    @Query("DELETE FROM channel WHERE profile_id = :profileId AND sync_stamp != :stamp")
    suspend fun pruneChannels(profileId: Long, stamp: Long)

    @Query("DELETE FROM vod WHERE profile_id = :profileId AND sync_stamp != :stamp")
    suspend fun pruneVod(profileId: Long, stamp: Long)

    @Query("DELETE FROM series WHERE profile_id = :profileId AND sync_stamp != :stamp")
    suspend fun pruneSeries(profileId: Long, stamp: Long)

    // --- categories ---

    /** Every category, hidden or not (for settings). */
    @Query("SELECT * FROM category WHERE profile_id = :profileId AND kind = :kind ORDER BY sort_index")
    fun categories(profileId: Long, kind: ContentKind): Flow<List<CategoryEntity>>

    @Query(
        "SELECT * FROM category WHERE profile_id = :profileId AND kind = :kind AND category_id NOT IN " +
            "(SELECT h.category_id FROM hidden_category h WHERE h.profile_id = :profileId AND h.kind = :kind) " +
            "ORDER BY sort_index",
    )
    fun visibleCategories(profileId: Long, kind: ContentKind): Flow<List<CategoryEntity>>

    // --- channel lineups ---

    @Query("SELECT c.* FROM channel c WHERE c.profile_id = :profileId AND $NOT_HIDDEN ORDER BY c.sort_index")
    fun allChannels(profileId: Long): Flow<List<ChannelEntity>>

    @Query("SELECT * FROM channel WHERE profile_id = :profileId AND category_id = :categoryId ORDER BY sort_index")
    fun channelsInCategory(profileId: Long, categoryId: String): Flow<List<ChannelEntity>>

    @Query(
        "SELECT c.* FROM channel c JOIN favourite f ON f.profile_id = c.profile_id AND f.stream_id = c.stream_id " +
            "WHERE c.profile_id = :profileId ORDER BY f.added_at",
    )
    fun favouriteChannels(profileId: Long): Flow<List<ChannelEntity>>

    @Query(
        "SELECT c.* FROM channel c JOIN recent r ON r.profile_id = c.profile_id AND r.stream_id = c.stream_id " +
            "WHERE c.profile_id = :profileId ORDER BY r.watched_at DESC",
    )
    fun recentChannels(profileId: Long): Flow<List<ChannelEntity>>

    @Query("SELECT * FROM channel WHERE profile_id = :profileId AND stream_id = :streamId")
    suspend fun channel(profileId: Long, streamId: Long): ChannelEntity?

    /** [position] is the zero-based place in provider order: the channel number minus one. */
    @Query("SELECT * FROM channel WHERE profile_id = :profileId AND sort_index = :position LIMIT 1")
    suspend fun channelAt(profileId: Long, position: Int): ChannelEntity?

    @Query(
        "SELECT c.* FROM channel c WHERE c.profile_id = :profileId AND c.name LIKE '%' || :query || '%' " +
            "AND $NOT_HIDDEN ORDER BY (c.name LIKE :query || '%') DESC, c.sort_index LIMIT :limit",
    )
    suspend fun searchChannels(profileId: Long, query: String, limit: Int): List<ChannelEntity>

    /** Lower-cased EPG ids that at least one channel points at. */
    @Query(
        "SELECT DISTINCT LOWER(epg_channel_id) FROM channel " +
            "WHERE profile_id = :profileId AND epg_channel_id IS NOT NULL",
    )
    suspend fun epgIds(profileId: Long): List<String>

    // --- movies and series ---

    @Query("SELECT * FROM vod WHERE profile_id = :profileId AND category_id = :categoryId ORDER BY sort_index")
    fun vodInCategory(profileId: Long, categoryId: String): Flow<List<VodEntity>>

    @Query("SELECT * FROM vod WHERE profile_id = :profileId ORDER BY added_at DESC LIMIT :limit")
    fun recentVod(profileId: Long, limit: Int): Flow<List<VodEntity>>

    @Query("SELECT * FROM vod WHERE profile_id = :profileId AND stream_id = :streamId")
    suspend fun vod(profileId: Long, streamId: Long): VodEntity?

    @Query(
        "SELECT * FROM vod WHERE profile_id = :profileId AND name LIKE '%' || :query || '%' " +
            "ORDER BY (name LIKE :query || '%') DESC, name LIMIT :limit",
    )
    suspend fun searchVod(profileId: Long, query: String, limit: Int): List<VodEntity>

    @Query("SELECT * FROM series WHERE profile_id = :profileId AND category_id = :categoryId ORDER BY sort_index")
    fun seriesInCategory(profileId: Long, categoryId: String): Flow<List<SeriesEntity>>

    @Query("SELECT * FROM series WHERE profile_id = :profileId ORDER BY last_modified DESC LIMIT :limit")
    fun recentSeries(profileId: Long, limit: Int): Flow<List<SeriesEntity>>

    @Query("SELECT * FROM series WHERE profile_id = :profileId AND series_id = :seriesId")
    suspend fun series(profileId: Long, seriesId: Long): SeriesEntity?

    @Query(
        "SELECT * FROM series WHERE profile_id = :profileId AND name LIKE '%' || :query || '%' " +
            "ORDER BY (name LIKE :query || '%') DESC, name LIMIT :limit",
    )
    suspend fun searchSeries(profileId: Long, query: String, limit: Int): List<SeriesEntity>

    @Upsert suspend fun upsertEpisodes(rows: List<EpisodeEntity>)

    @Query("DELETE FROM episode WHERE profile_id = :profileId AND series_id = :seriesId")
    suspend fun clearEpisodes(profileId: Long, seriesId: Long)

    @Transaction
    suspend fun replaceEpisodes(profileId: Long, seriesId: Long, rows: List<EpisodeEntity>) {
        clearEpisodes(profileId, seriesId)
        upsertEpisodes(rows)
    }

    @Query(
        "SELECT * FROM episode WHERE profile_id = :profileId AND series_id = :seriesId " +
            "ORDER BY season, episode_num",
    )
    fun episodes(profileId: Long, seriesId: Long): Flow<List<EpisodeEntity>>

    @Upsert suspend fun upsertVodDetail(row: VodDetailEntity)

    @Query("SELECT * FROM vod_detail WHERE profile_id = :profileId AND stream_id = :streamId")
    fun vodDetail(profileId: Long, streamId: Long): Flow<VodDetailEntity?>

    @Query(
        "SELECT (SELECT COUNT(*) FROM channel WHERE profile_id = :profileId) AS channels, " +
            "(SELECT COUNT(*) FROM vod WHERE profile_id = :profileId) AS movies, " +
            "(SELECT COUNT(*) FROM series WHERE profile_id = :profileId) AS series",
    )
    fun counts(profileId: Long): Flow<CatalogueCounts>
}

/** A programme as the guide and search show it. */
data class ProgrammeRow(
    @androidx.room.ColumnInfo(name = "epg_id") val epgId: String,
    @androidx.room.ColumnInfo(name = "start_utc") val startUtc: Long,
    @androidx.room.ColumnInfo(name = "end_utc") val endUtc: Long,
    val title: String,
    val description: String?,
)

/** A search hit: a programme together with a channel that shows it. */
data class ProgrammeHit(
    @androidx.room.ColumnInfo(name = "stream_id") val streamId: Long,
    @androidx.room.ColumnInfo(name = "channel_name") val channelName: String,
    @androidx.room.ColumnInfo(name = "start_utc") val startUtc: Long,
    @androidx.room.ColumnInfo(name = "end_utc") val endUtc: Long,
    val title: String,
)

@Dao
interface EpgDao {
    /** Blocking on purpose: called from the XML parser's callback on the ingest thread. */
    @Upsert fun upsertProgrammes(rows: List<ProgrammeEntity>)

    /** Removes rows the latest ingest did not see, and anything that has left the window. */
    @Query("DELETE FROM programme WHERE profile_id = :profileId AND (generation != :generation OR end_utc < :keepFrom)")
    suspend fun pruneProgrammes(profileId: Long, generation: Long, keepFrom: Long)

    @Query("DELETE FROM programme WHERE profile_id = :profileId AND end_utc < :keepFrom")
    suspend fun dropOld(profileId: Long, keepFrom: Long)

    @Query("DELETE FROM epg_unmatched WHERE profile_id = :profileId")
    suspend fun clearUnmatched(profileId: Long)

    @Upsert suspend fun upsertUnmatched(rows: List<EpgUnmatchedEntity>)

    @Transaction
    suspend fun replaceUnmatched(profileId: Long, rows: List<EpgUnmatchedEntity>) {
        clearUnmatched(profileId)
        rows.chunked(500).forEach { upsertUnmatched(it) }
    }

    @Upsert suspend fun upsertMeta(row: EpgMetaEntity)

    @Query("SELECT * FROM epg_meta WHERE profile_id = :profileId")
    suspend fun metaNow(profileId: Long): EpgMetaEntity?

    @Query("SELECT * FROM epg_meta WHERE profile_id = :profileId")
    fun meta(profileId: Long): Flow<EpgMetaEntity?>

    /** Programmes for a set of channels overlapping [from, to), ordered for one pass. */
    @Query(
        "SELECT epg_id, start_utc, end_utc, title, description FROM programme " +
            "WHERE profile_id = :profileId AND epg_id IN (:epgIds) AND end_utc > :from AND start_utc < :to " +
            "ORDER BY epg_id, start_utc",
    )
    suspend fun programmes(profileId: Long, epgIds: List<String>, from: Long, to: Long): List<ProgrammeRow>

    /** What is on [epgId] at [at], and what follows. */
    @Query(
        "SELECT epg_id, start_utc, end_utc, title, description FROM programme " +
            "WHERE profile_id = :profileId AND epg_id = :epgId AND end_utc > :at ORDER BY start_utc LIMIT :limit",
    )
    suspend fun nowAndNext(profileId: Long, epgId: String, at: Long, limit: Int): List<ProgrammeRow>

    /** Current programme for each of a set of channels. */
    @Query(
        "SELECT epg_id, start_utc, end_utc, title, description FROM programme " +
            "WHERE profile_id = :profileId AND epg_id IN (:epgIds) AND start_utc <= :at AND end_utc > :at",
    )
    suspend fun onNow(profileId: Long, epgIds: List<String>, at: Long): List<ProgrammeRow>

    // The inner query finds the few matching programmes first; only those are joined to
    // channels. Joining first is over a second on 70k programmes, because the join can't use an index.
    @Query(
        "SELECT c.stream_id AS stream_id, c.name AS channel_name, p.start_utc AS start_utc, " +
            "p.end_utc AS end_utc, p.title AS title FROM " +
            "(SELECT epg_id, start_utc, end_utc, title FROM programme " +
            "WHERE profile_id = :profileId AND end_utc > :from AND title LIKE '%' || :query || '%' " +
            "GROUP BY title, start_utc ORDER BY start_utc LIMIT :limit) p " +
            "JOIN channel c ON c.profile_id = :profileId AND LOWER(c.epg_channel_id) = p.epg_id " +
            "GROUP BY p.title, p.start_utc ORDER BY p.start_utc",
    )
    suspend fun searchProgrammes(profileId: Long, query: String, from: Long, limit: Int): List<ProgrammeHit>

    @Query("SELECT COUNT(*) FROM programme WHERE profile_id = :profileId")
    fun programmeCount(profileId: Long): Flow<Int>
}

@Dao
interface UserDao {
    @Upsert suspend fun addFavourite(row: FavouriteEntity)

    @Query("DELETE FROM favourite WHERE profile_id = :profileId AND stream_id = :streamId")
    suspend fun removeFavourite(profileId: Long, streamId: Long)

    @Query("SELECT COUNT(*) FROM favourite WHERE profile_id = :profileId AND stream_id = :streamId")
    suspend fun isFavourite(profileId: Long, streamId: Long): Int

    @Query("SELECT stream_id FROM favourite WHERE profile_id = :profileId")
    fun favouriteIds(profileId: Long): Flow<List<Long>>

    /** Returns true when the channel is a favourite afterwards. */
    @Transaction
    suspend fun toggleFavourite(profileId: Long, streamId: Long, now: Long): Boolean {
        if (isFavourite(profileId, streamId) > 0) {
            removeFavourite(profileId, streamId)
            return false
        }
        addFavourite(FavouriteEntity(profileId, streamId, now))
        return true
    }

    @Upsert suspend fun upsertRecent(row: RecentEntity)

    @Query(
        "DELETE FROM recent WHERE profile_id = :profileId AND stream_id NOT IN " +
            "(SELECT stream_id FROM recent WHERE profile_id = :profileId ORDER BY watched_at DESC LIMIT :keep)",
    )
    suspend fun trimRecents(profileId: Long, keep: Int)

    @Upsert suspend fun hideCategory(row: HiddenCategoryEntity)

    @Query("DELETE FROM hidden_category WHERE profile_id = :profileId AND kind = :kind AND category_id = :categoryId")
    suspend fun showCategory(profileId: Long, kind: ContentKind, categoryId: String)

    @Query("SELECT category_id FROM hidden_category WHERE profile_id = :profileId AND kind = :kind")
    fun hiddenCategoryIds(profileId: Long, kind: ContentKind): Flow<List<String>>

    @Query("SELECT COUNT(*) FROM epg_unmatched WHERE profile_id = :profileId")
    fun unmatchedEpgCount(profileId: Long): Flow<Int>

    @Upsert suspend fun upsertProgress(row: WatchProgressEntity)

    @Query("SELECT * FROM watch_progress WHERE profile_id = :profileId AND kind = :kind AND item_id = :itemId")
    suspend fun progress(profileId: Long, kind: String, itemId: Long): WatchProgressEntity?

    @Query("DELETE FROM watch_progress WHERE profile_id = :profileId AND kind = :kind AND item_id = :itemId")
    suspend fun clearProgress(profileId: Long, kind: String, itemId: Long)
}

@Dao
interface SyncDao {
    @Upsert suspend fun upsertAccount(row: AccountEntity)

    @Query("SELECT * FROM account WHERE profile_id = :profileId")
    fun account(profileId: Long): Flow<AccountEntity?>

    @Query("SELECT * FROM account WHERE profile_id = :profileId")
    suspend fun accountNow(profileId: Long): AccountEntity?

    @Upsert suspend fun upsertState(row: SyncStateEntity)

    @Query("SELECT * FROM sync_state WHERE profile_id = :profileId AND kind = :kind")
    suspend fun stateNow(profileId: Long, kind: SyncKind): SyncStateEntity?

    @Query("SELECT * FROM sync_state WHERE profile_id = :profileId AND kind = :kind")
    fun state(profileId: Long, kind: SyncKind): Flow<SyncStateEntity?>

    @Transaction
    suspend fun markAttempt(profileId: Long, kind: SyncKind, now: Long) {
        val current = stateNow(profileId, kind) ?: SyncStateEntity(profileId, kind)
        upsertState(current.copy(lastAttemptAt = now))
    }

    @Transaction
    suspend fun markSuccess(profileId: Long, kind: SyncKind, now: Long) {
        val current = stateNow(profileId, kind) ?: SyncStateEntity(profileId, kind)
        upsertState(current.copy(lastSuccessAt = now, lastError = null))
    }

    @Transaction
    suspend fun markFailure(profileId: Long, kind: SyncKind, error: String) {
        val current = stateNow(profileId, kind) ?: SyncStateEntity(profileId, kind)
        upsertState(current.copy(lastError = error))
    }
}

@Dao
interface RecordingDao {
    @Insert suspend fun insert(row: RecordingEntity): Long

    @Update suspend fun update(row: RecordingEntity)

    @Query("DELETE FROM recording WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM recording WHERE id = :id")
    suspend fun byId(id: Long): RecordingEntity?

    @Query("SELECT * FROM recording WHERE profile_id = :profileId ORDER BY start_utc DESC")
    fun all(profileId: Long): Flow<List<RecordingEntity>>

    /** Every profile's rows in one state, soonest first. */
    @Query("SELECT * FROM recording WHERE status = :status ORDER BY start_utc")
    suspend fun inStatus(status: String): List<RecordingEntity>

    /** Planned or running recordings that share any time with [from, to). */
    @Query(
        "SELECT * FROM recording WHERE status IN ('scheduled', 'recording') " +
            "AND start_utc < :to AND end_utc > :from ORDER BY start_utc",
    )
    suspend fun overlapping(from: Long, to: Long): List<RecordingEntity>
}
