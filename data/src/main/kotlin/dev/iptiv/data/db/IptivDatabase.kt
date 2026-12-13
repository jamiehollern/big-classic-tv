package dev.iptiv.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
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
    ],
    version = 2,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class IptivDatabase : RoomDatabase() {
    abstract fun catalogueDao(): CatalogueDao
    abstract fun syncDao(): SyncDao
    abstract fun epgDao(): EpgDao
    abstract fun userDao(): UserDao
}

class Converters {
    @TypeConverter fun contentKindToString(kind: ContentKind): String = kind.name
    @TypeConverter fun stringToContentKind(value: String): ContentKind = ContentKind.valueOf(value)
    @TypeConverter fun syncKindToString(kind: SyncKind): String = kind.name
    @TypeConverter fun stringToSyncKind(value: String): SyncKind = SyncKind.valueOf(value)
}
