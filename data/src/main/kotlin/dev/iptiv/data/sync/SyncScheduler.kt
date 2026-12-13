package dev.iptiv.data.sync

import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import dagger.Lazy
import dev.iptiv.data.AppSettings
import dev.iptiv.data.db.SyncDao
import dev.iptiv.data.db.SyncKind
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Refresh policy:
 *  - While the app is on screen, [runForegroundLoop] starts a refresh whenever the
 *    catalogue or the guide is older than its interval in settings (10 minutes by default).
 *  - While it is not, WorkManager refreshes every 15 minutes, the shortest period
 *    Android allows for background work.
 * All runs go through one unique work name, so two never overlap.
 */
@Singleton
class SyncScheduler @Inject constructor(
    private val workManager: Lazy<WorkManager>,
    private val syncDao: SyncDao,
    private val settings: AppSettings,
) {
    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** [force] refreshes both the catalogue and the guide whether or not they are due. */
    fun syncNow(force: Boolean = false) {
        val request = OneTimeWorkRequestBuilder<CatalogueSyncWorker>()
            .setConstraints(online)
            .setInputData(workDataOf(CatalogueSyncWorker.KEY_FORCE to force))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
            .build()
        // A forced run replaces a queued one; a routine run never interrupts one in progress.
        val policy = if (force) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
        workManager.get().enqueueUniqueWork(WORK_NOW, policy, request)
    }

    fun ensureBackgroundRefresh() {
        val request = PeriodicWorkRequestBuilder<CatalogueSyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(online)
            .setInitialDelay(15, TimeUnit.MINUTES)
            .build()
        workManager.get().enqueueUniquePeriodicWork(WORK_PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** Suspends forever; cancel it when the app leaves the screen. */
    suspend fun runForegroundLoop(profileId: Long) {
        while (true) {
            val due = CatalogueSyncWorker.isDue(syncDao, profileId, SyncKind.CATALOGUE, settings.refreshMinutes.value) ||
                CatalogueSyncWorker.isDue(syncDao, profileId, SyncKind.EPG, settings.epgRefreshMinutes.value)
            if (due) syncNow()
            delay(CHECK_EVERY_MS)
        }
    }

    private companion object {
        const val CHECK_EVERY_MS = 30_000L
        const val WORK_NOW = "sync-now"
        const val WORK_PERIODIC = "sync-periodic"
    }
}
