package dev.iptiv.data.recording

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.iptiv.data.AppSettings
import dev.iptiv.data.db.RecordingDao
import dev.iptiv.data.db.RecordingEntity
import kotlinx.coroutines.Dispatchers
import dev.iptiv.data.profile.ViewerRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The list of recordings and the files behind them. Files live in the app's own
 * storage (not the cache, which the system may empty) and are only ever deleted
 * when the user deletes the recording.
 */
@Singleton
class RecordingRepository @Inject constructor(
    @ApplicationContext context: Context,
    private val dao: RecordingDao,
    private val settings: AppSettings,
    private val viewers: ViewerRepository,
) {
    private val dir = File(context.filesDir, "recordings")

    /** What the viewer in use may see: a limited viewer gets only recordings from channels it may watch. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun all(profileId: Long): Flow<List<RecordingEntity>> = viewers.who.flatMapLatest { dao.all(profileId, it.filterId) }

    suspend fun byId(id: Long): RecordingEntity? = dao.byId(id)

    suspend fun inStatus(status: String): List<RecordingEntity> = dao.inStatus(status)

    suspend fun overlapping(from: Long, to: Long): List<RecordingEntity> = dao.overlapping(from, to)

    suspend fun insert(row: RecordingEntity): RecordingEntity = row.copy(id = dao.insert(row))

    suspend fun update(row: RecordingEntity) = dao.update(row)

    /** Removes the row and its file. */
    suspend fun delete(row: RecordingEntity) {
        dao.delete(row.id)
        withContext(Dispatchers.IO) { fileOf(row)?.delete() }
    }

    fun fileOf(row: RecordingEntity): File? = row.file?.let { File(dir, it) }

    /** The file a recording is written to, creating the folder. */
    fun newFile(id: Long): File {
        dir.mkdirs()
        return File(dir, "$id.ts")
    }

    /** Bytes all recordings take on disk. */
    suspend fun usedBytes(): Long = withContext(Dispatchers.IO) { dir.listFiles()?.sumOf { it.length() } ?: 0L }

    val limitBytes: Long get() = settings.recordingsMb.value * 1024L * 1024L

    /** Bytes a new recording may still use before the limit in Settings. */
    suspend fun budgetBytes(): Long = (limitBytes - usedBytes()).coerceAtLeast(0)
}
