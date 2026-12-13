package dev.iptiv.data.sync

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dev.iptiv.data.AppSettings
import dev.iptiv.data.db.SyncDao
import dev.iptiv.data.db.SyncKind
import dev.iptiv.data.profile.ProfileRepository
import java.util.concurrent.TimeUnit

/**
 * One background refresh: the channel catalogue, then the programme guide. Each
 * part runs only when it is due, unless the run was forced.
 */
@HiltWorker
class CatalogueSyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val profiles: ProfileRepository,
    private val catalogue: CatalogueSynchronizer,
    private val epg: EpgIngestor,
    private val syncDao: SyncDao,
    private val settings: AppSettings,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val profile = profiles.activeNow() ?: return Result.success()
        val force = inputData.getBoolean(KEY_FORCE, false)

        var outcome = SyncOutcome.SUCCESS
        if (force || isDue(syncDao, profile.id, SyncKind.CATALOGUE, settings.refreshMinutes.value)) {
            outcome = catalogue.sync(profile)
        }
        // The guide is matched against the catalogue, so it only runs on a good catalogue.
        if (outcome == SyncOutcome.SUCCESS &&
            (force || isDue(syncDao, profile.id, SyncKind.EPG, settings.epgRefreshMinutes.value))
        ) {
            outcome = epg.ingest(profile)
        }
        return when (outcome) {
            SyncOutcome.SUCCESS -> Result.success()
            SyncOutcome.RETRY -> if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
            SyncOutcome.FAILED -> Result.failure()
        }
    }

    companion object {
        const val KEY_FORCE = "force"
        private const val MAX_ATTEMPTS = 3
        private val FAILURE_COOLDOWN_MS = TimeUnit.MINUTES.toMillis(2)

        /** Due when the last success is older than the interval and the last attempt was not just now. */
        suspend fun isDue(dao: SyncDao, profileId: Long, kind: SyncKind, intervalMinutes: Int): Boolean {
            val state = dao.stateNow(profileId, kind) ?: return true
            val now = System.currentTimeMillis()
            val interval = TimeUnit.MINUTES.toMillis(intervalMinutes.toLong())
            val sinceSuccess = now - (state.lastSuccessAt ?: 0L)
            val sinceAttempt = now - (state.lastAttemptAt ?: 0L)
            return sinceSuccess >= interval && sinceAttempt >= minOf(interval, FAILURE_COOLDOWN_MS)
        }
    }
}
