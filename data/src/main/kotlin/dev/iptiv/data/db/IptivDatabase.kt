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
        ViewerAllowedEntity::class,
        ChannelNumberEntity::class,
        ProgrammeEntity::class,
        EpgUnmatchedEntity::class,
        EpgMetaEntity::class,
        EpisodeEntity::class,
        VodDetailEntity::class,
        WatchProgressEntity::class,
        RecordingEntity::class,
    ],
    version = 4,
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
        /**
         * Release years for sorting, favourites, recents and watch progress per viewer, and the
         * list of categories a limited viewer may watch. What was there before goes to viewer 1.
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `vod` ADD COLUMN `year` INTEGER")
                connection.execSQL("ALTER TABLE `series` ADD COLUMN `year` INTEGER")

                connection.execSQL(
                    "CREATE TABLE `favourite_new` (`profile_id` INTEGER NOT NULL, `viewer_id` INTEGER NOT NULL, " +
                        "`stream_id` INTEGER NOT NULL, `added_at` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`profile_id`, `viewer_id`, `stream_id`))",
                )
                connection.execSQL("INSERT INTO `favourite_new` SELECT `profile_id`, 1, `stream_id`, `added_at` FROM `favourite`")
                connection.execSQL("DROP TABLE `favourite`")
                connection.execSQL("ALTER TABLE `favourite_new` RENAME TO `favourite`")

                connection.execSQL(
                    "CREATE TABLE `recent_new` (`profile_id` INTEGER NOT NULL, `viewer_id` INTEGER NOT NULL, " +
                        "`stream_id` INTEGER NOT NULL, `watched_at` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`profile_id`, `viewer_id`, `stream_id`))",
                )
                connection.execSQL("INSERT INTO `recent_new` SELECT `profile_id`, 1, `stream_id`, `watched_at` FROM `recent`")
                connection.execSQL("DROP TABLE `recent`")
                connection.execSQL("ALTER TABLE `recent_new` RENAME TO `recent`")
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_recent_profile_id_watched_at` ON `recent` (`profile_id`, `watched_at`)",
                )

                connection.execSQL(
                    "CREATE TABLE `watch_progress_new` (`profile_id` INTEGER NOT NULL, `viewer_id` INTEGER NOT NULL, " +
                        "`kind` TEXT NOT NULL, `item_id` INTEGER NOT NULL, `position_ms` INTEGER NOT NULL, " +
                        "`duration_ms` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`profile_id`, `viewer_id`, `kind`, `item_id`))",
                )
                connection.execSQL(
                    "INSERT INTO `watch_progress_new` SELECT `profile_id`, 1, `kind`, `item_id`, `position_ms`, " +
                        "`duration_ms`, `updated_at` FROM `watch_progress`",
                )
                connection.execSQL("DROP TABLE `watch_progress`")
                connection.execSQL("ALTER TABLE `watch_progress_new` RENAME TO `watch_progress`")

                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `viewer_allowed` (`profile_id` INTEGER NOT NULL, " +
                        "`viewer_id` INTEGER NOT NULL, `kind` TEXT NOT NULL, `category_id` TEXT NOT NULL, " +
                        "PRIMARY KEY(`profile_id`, `viewer_id`, `kind`, `category_id`))",
                )
            }
        }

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
