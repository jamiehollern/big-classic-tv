package dev.iptiv.data.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStoreFile
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import androidx.work.WorkManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.iptiv.data.db.CatalogueDao
import dev.iptiv.data.db.IptivDatabase
import dev.iptiv.data.db.SyncDao
import dev.iptiv.data.profile.KeystoreCipher
import dev.iptiv.data.profile.ProfileState
import dev.iptiv.data.profile.ProfileStateSerializer
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
internal object DataModule {

    /** The one OkHttpClient: API calls, EPG download, logos and playback share its pool. */
    @Provides @Singleton
    fun okHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    @Provides @Singleton
    fun database(@ApplicationContext context: Context): IptivDatabase =
        Room.databaseBuilder(context, IptivDatabase::class.java, "iptiv.db")
            // Until the first real release the schema is still moving; after that, migrations only.
            .fallbackToDestructiveMigration(dropAllTables = true)
            .addMigrations(IptivDatabase.MIGRATION_2_3, IptivDatabase.MIGRATION_3_4)
            // SQLite shipped with the app, not the system one. The system path reads big results
            // through 2MB cursor windows and crashes ("Couldn't read row N") when a sync writes
            // while the 11k-channel list is being read; the bundled driver steps rows directly.
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()

    @Provides fun catalogueDao(db: IptivDatabase): CatalogueDao = db.catalogueDao()
    @Provides fun syncDao(db: IptivDatabase): SyncDao = db.syncDao()
    @Provides fun epgDao(db: IptivDatabase): dev.iptiv.data.db.EpgDao = db.epgDao()
    @Provides fun userDao(db: IptivDatabase): dev.iptiv.data.db.UserDao = db.userDao()
    @Provides fun recordingDao(db: IptivDatabase): dev.iptiv.data.db.RecordingDao = db.recordingDao()

    @Provides @Singleton
    fun profileStore(@ApplicationContext context: Context): DataStore<ProfileState> =
        DataStoreFactory.create(
            serializer = ProfileStateSerializer(KeystoreCipher()),
            corruptionHandler = ReplaceFileCorruptionHandler { ProfileState() },
            produceFile = { context.dataStoreFile("profiles.bin") },
        )

    @Provides
    fun workManager(@ApplicationContext context: Context): WorkManager = WorkManager.getInstance(context)
}
