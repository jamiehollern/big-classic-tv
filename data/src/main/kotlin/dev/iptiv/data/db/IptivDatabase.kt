package dev.iptiv.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import dev.iptiv.provider.ContentKind

@Database(
    entities = [
        CategoryEntity::class,
        ChannelEntity::class,
        VodEntity::class,
        SeriesEntity::class,
        AccountEntity::class,
        SyncStateEntity::class,
        FavouriteEntity::class,
        RecentEntity::class,
        HiddenCategoryEntity::class,
        ChannelNumberEntity::class,
        ProgrammeEntity::class,
        EpgUnmatchedEntity::class,
        EpgMetaEntity::class,
        EpisodeEntity::class,
        VodDetailEntity::class,
        WatchProgressEntity::class,
        RecordingEntity::class,
    ],
    version = 3,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class IptivDatabase : RoomDatabase() {
    abstract fun catalogueDao(): CatalogueDao
    abstract fun syncDao(): SyncDao
    abstract fun epgDao(): EpgDao
    abstract fun userDao(): UserDao
    abstract fun recordingDao(): RecordingDao

    companion object {
        /** Adds recordings without touching anything else, so favourites and the guide survive the update. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `recording` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`profile_id` INTEGER NOT NULL, `stream_id` INTEGER NOT NULL, `channel_name` TEXT NOT NULL, " +
                        "`title` TEXT NOT NULL, `start_utc` INTEGER NOT NULL, `end_utc` INTEGER NOT NULL, " +
                        "`status` TEXT NOT NULL, `file` TEXT, `size_bytes` INTEGER NOT NULL, " +
                        "`started_at` INTEGER, `ended_at` INTEGER, `note` TEXT)",
                )
            }
        }
    }
}

class Converters {
    @TypeConverter fun contentKindToString(kind: ContentKind): String = kind.name
    @TypeConverter fun stringToContentKind(value: String): ContentKind = ContentKind.valueOf(value)
    @TypeConverter fun syncKindToString(kind: SyncKind): String = kind.name
    @TypeConverter fun stringToSyncKind(value: String): SyncKind = SyncKind.valueOf(value)
}
