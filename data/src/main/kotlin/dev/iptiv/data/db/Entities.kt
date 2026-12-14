package dev.iptiv.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import dev.iptiv.provider.ContentKind

/*
 * Two families of tables:
 *  - Synced (category, channel, vod, series, account): owned by the sync layer and
 *    replaced from the provider. Every row carries the sync_stamp of the run that
 *    last saw it; rows with an older stamp are pruned when a run finishes.
 *  - User state (favourite, recent, hidden_category, channel_number): never touched
 *    by sync, so a refresh can not lose what the user set. Favourites, recents and
 *    watch progress belong to one viewer (`viewer_id`); viewer 1 is the one that always exists.
 */

@Entity(tableName = "category", primaryKeys = ["profile_id", "kind", "category_id"])
data class CategoryEntity(
    @ColumnInfo(name = "profile_id") val profileId: Long,
    val kind: ContentKind,
    @ColumnInfo(name = "category_id") val categoryId: String,
    val name: String,
    @ColumnInfo(name = "sort_index") val sortIndex: Int,
    @ColumnInfo(name = "sync_stamp") val syncStamp: Long,
)

@Entity(
    tableName = "channel",
    primaryKeys = ["profile_id", "stream_id"],
    indices = [
        Index("profile_id", "category_id", "sort_index"),
        Index("profile_id", "sort_index"),
        Index("profile_id", "epg_channel_id"),
    ],
)
data class ChannelEntity(
    @ColumnInfo(name = "profile_id") val profileId: Long,
    @ColumnInfo(name = "stream_id") val streamId: Long,
    /** Position in the provider's list: the default channel order. */
    @ColumnInfo(name = "sort_index") val sortIndex: Int,
    @ColumnInfo(name = "provider_num") val providerNum: Int,
    val name: String,
    val logo: String?,
    @ColumnInfo(name = "epg_channel_id") val epgChannelId: String?,
    @ColumnInfo(name = "category_id") val categoryId: String?,
    @ColumnInfo(name = "has_archive") val hasArchive: Boolean,
    @ColumnInfo(name = "archive_days") val archiveDays: Int,
    @ColumnInfo(name = "is_adult") val isAdult: Boolean,
    @ColumnInfo(name = "sync_stamp") val syncStamp: Long,
)

@Entity(
    tableName = "vod",
    primaryKeys = ["profile_id", "stream_id"],
    indices = [Index("profile_id", "category_id", "sort_index")],
)
data class VodEntity(
    @ColumnInfo(name = "profile_id") val profileId: Long,
    @ColumnInfo(name = "stream_id") val streamId: Long,
    @ColumnInfo(name = "sort_index") val sortIndex: Int,
    val name: String,
    val poster: String?,
    @ColumnInfo(name = "category_id") val categoryId: String?,
    val extension: String,
    val rating: Double?,
    @ColumnInfo(name = "added_at") val addedAt: Long?,
    @ColumnInfo(name = "sync_stamp") val syncStamp: Long,
    val year: Int? = null,
)

@Entity(
    tableName = "series",
    primaryKeys = ["profile_id", "series_id"],
    indices = [Index("profile_id", "category_id", "sort_index")],
)
data class SeriesEntity(
    @ColumnInfo(name = "profile_id") val profileId: Long,
    @ColumnInfo(name = "series_id") val seriesId: Long,
    @ColumnInfo(name = "sort_index") val sortIndex: Int,
    val name: String,
    val cover: String?,
    @ColumnInfo(name = "category_id") val categoryId: String?,
    val plot: String?,
    val rating: Double?,
    @ColumnInfo(name = "last_modified") val lastModified: Long?,
    @ColumnInfo(name = "sync_stamp") val syncStamp: Long,
    val year: Int? = null,
)

@Entity(tableName = "account", primaryKeys = ["profile_id"])
data class AccountEntity(
    @ColumnInfo(name = "profile_id") val profileId: Long,
    val status: String,
    /** Epoch seconds; null means no expiry. */
    @ColumnInfo(name = "expires_at") val expiresAt: Long?,
    @ColumnInfo(name = "max_connections") val maxConnections: Int,
    @ColumnInfo(name = "active_connections") val activeConnections: Int,
    @ColumnInfo(name = "is_trial") val isTrial: Boolean,
    @ColumnInfo(name = "server_timezone") val serverTimezone: String?,
    /** Epoch millis. */
    @ColumnInfo(name = "fetched_at") val fetchedAt: Long,
)

enum class SyncKind { CATALOGUE, EPG }

@Entity(tableName = "sync_state", primaryKeys = ["profile_id", "kind"])
data class SyncStateEntity(
    @ColumnInfo(name = "profile_id") val profileId: Long,
    val kind: SyncKind,
    /** Epoch millis. */
    @ColumnInfo(name = "last_attempt_at") val lastAttemptAt: Long? = null,
    @ColumnInfo(name = "last_success_at") val lastSuccessAt: Long? = null,
    /** Credential-free message from the last failed run; null after a success. */
    @ColumnInfo(name = "last_error") val lastError: String? = null,
)

// --- user state ---

@Entity(tableName = "favourite", primaryKeys = ["profile_id", "viewer_id", "stream_id"])
data class FavouriteEntity(
    @ColumnInfo(name = "profile_id") val profileId: Long,
    @ColumnInfo(name = "viewer_id") val viewerId: Long,
    @ColumnInfo(name = "stream_id") val streamId: Long,
    @ColumnInfo(name = "added_at") val addedAt: Long,
)

@Entity(
    tableName = "recent",
    primaryKeys = ["profile_id", "viewer_id", "stream_id"],
    indices = [Index("profile_id", "watched_at")],
)
data class RecentEntity(
    @ColumnInfo(name = "profile_id") val profileId: Long,
    @ColumnInfo(name = "viewer_id") val viewerId: Long,
    @ColumnInfo(name = "stream_id") val streamId: Long,
    @ColumnInfo(name = "watched_at") val watchedAt: Long,
)

@Entity(tableName = "hidden_category", primaryKeys = ["profile_id", "kind", "category_id"])
data class HiddenCategoryEntity(
    @ColumnInfo(name = "profile_id") val profileId: Long,
    val kind: ContentKind,
    @ColumnInfo(name = "category_id") val categoryId: String,
)

/**
 * A category a limited viewer may watch. A limited viewer sees only what is listed here,
 * so a category the provider adds later stays out of sight until it is allowed. User state.
 */
@Entity(tableName = "viewer_allowed", primaryKeys = ["profile_id", "viewer_id", "kind", "category_id"])
data class ViewerAllowedEntity(
    @ColumnInfo(name = "profile_id") val profileId: Long,
    @ColumnInfo(name = "viewer_id") val viewerId: Long,
    val kind: ContentKind,
    @ColumnInfo(name = "category_id") val categoryId: String,
)

/** User override of a channel's number; absent means provider order. */
@Entity(tableName = "channel_number", primaryKeys = ["profile_id", "stream_id"])
data class ChannelNumberEntity(
    @ColumnInfo(name = "profile_id") val profileId: Long,
    @ColumnInfo(name = "stream_id") val streamId: Long,
    val number: Int,
)

// --- EPG (synced) ---

/**
 * One programme. [epgId] is the XMLTV channel id, lower-cased; channels point at it
 * through `channel.epg_channel_id`. Times are epoch seconds, UTC. The primary key
 * doubles as the (channel, start) index the guide reads through.
 */
@Entity(
    tableName = "programme",
    primaryKeys = ["profile_id", "epg_id", "start_utc"],
    indices = [Index("profile_id", "generation")],
)
data class ProgrammeEntity(
    @ColumnInfo(name = "profile_id") val profileId: Long,
    @ColumnInfo(name = "epg_id") val epgId: String,
    @ColumnInfo(name = "start_utc") val startUtc: Long,
    @ColumnInfo(name = "end_utc") val endUtc: Long,
    val title: String,
    val description: String?,
    /** Stamp of the ingest run that last saw this row. */
    val generation: Long,
)

/** XMLTV channels that no channel in the catalogue points at. Diagnostics only. */
@Entity(tableName = "epg_unmatched", primaryKeys = ["profile_id", "xmltv_id"])
data class EpgUnmatchedEntity(
    @ColumnInfo(name = "profile_id") val profileId: Long,
    @ColumnInfo(name = "xmltv_id") val xmltvId: String,
    @ColumnInfo(name = "display_name") val displayName: String?,
)

/** HTTP validators and counters from the last EPG ingest. */
@Entity(tableName = "epg_meta", primaryKeys = ["profile_id"])
data class EpgMetaEntity(
    @ColumnInfo(name = "profile_id") val profileId: Long,
    val etag: String? = null,
    @ColumnInfo(name = "last_modified") val lastModified: String? = null,
    @ColumnInfo(name = "programme_count") val programmeCount: Int = 0,
    @ColumnInfo(name = "matched_channels") val matchedChannels: Int = 0,
    @ColumnInfo(name = "unmatched_channels") val unmatchedChannels: Int = 0,
    @ColumnInfo(name = "bytes_read") val bytesRead: Long = 0,
    @ColumnInfo(name = "duration_ms") val durationMs: Long = 0,
)

// --- series episodes and VOD details (fetched on demand, cached) ---

@Entity(
    tableName = "episode",
    primaryKeys = ["profile_id", "episode_id"],
    indices = [Index("profile_id", "series_id", "season", "episode_num")],
)
data class EpisodeEntity(
    @ColumnInfo(name = "profile_id") val profileId: Long,
    @ColumnInfo(name = "episode_id") val episodeId: Long,
    @ColumnInfo(name = "series_id") val seriesId: Long,
    val season: Int,
    @ColumnInfo(name = "episode_num") val episodeNum: Int,
    val title: String,
    val extension: String,
    val plot: String?,
    val image: String?,
    @ColumnInfo(name = "duration_secs") val durationSecs: Int,
)

/** Plot and other details for a movie, cached after the first look. */
@Entity(tableName = "vod_detail", primaryKeys = ["profile_id", "stream_id"])
data class VodDetailEntity(
    @ColumnInfo(name = "profile_id") val profileId: Long,
    @ColumnInfo(name = "stream_id") val streamId: Long,
    val plot: String?,
    val genre: String?,
    val year: String?,
    @ColumnInfo(name = "duration_secs") val durationSecs: Int,
    val backdrop: String?,
)

/** Where the user got to in a movie or episode. User state. */
@Entity(tableName = "watch_progress", primaryKeys = ["profile_id", "viewer_id", "kind", "item_id"])
data class WatchProgressEntity(
    @ColumnInfo(name = "profile_id") val profileId: Long,
    @ColumnInfo(name = "viewer_id") val viewerId: Long,
    /** "movie" or "episode". */
    val kind: String,
    @ColumnInfo(name = "item_id") val itemId: Long,
    @ColumnInfo(name = "position_ms") val positionMs: Long,
    @ColumnInfo(name = "duration_ms") val durationMs: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/**
 * A programme saved to this device, or one that will be. User state: sync never touches it.
 * Times ending in `utc` are epoch seconds; `at` are epoch milliseconds.
 */
@Entity(tableName = "recording")
data class RecordingEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "profile_id") val profileId: Long,
    @ColumnInfo(name = "stream_id") val streamId: Long,
    @ColumnInfo(name = "channel_name") val channelName: String,
    val title: String,
    /** When the programme starts, or when a recording started by hand began. */
    @ColumnInfo(name = "start_utc") val startUtc: Long,
    /** When recording should stop. */
    @ColumnInfo(name = "end_utc") val endUtc: Long,
    /** One of the constants in [RecordingStatus]. */
    val status: String,
    /** File name inside the recordings folder; null until recording has started. */
    val file: String? = null,
    @ColumnInfo(name = "size_bytes") val sizeBytes: Long = 0,
    @ColumnInfo(name = "started_at") val startedAt: Long? = null,
    @ColumnInfo(name = "ended_at") val endedAt: Long? = null,
    /** Why it stopped early, failed or was missed. Fit for the screen. */
    val note: String? = null,
)

object RecordingStatus {
    const val SCHEDULED = "scheduled"
    const val RECORDING = "recording"
    const val DONE = "done"
    const val FAILED = "failed"
    const val MISSED = "missed"
}
