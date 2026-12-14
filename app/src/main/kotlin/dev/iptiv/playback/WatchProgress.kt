package dev.iptiv.playback

import dev.iptiv.data.db.UserDao
import dev.iptiv.data.db.WatchProgressEntity
import javax.inject.Inject
import javax.inject.Singleton

/** Remembers where the user got to in movies and episodes. */
@Singleton
class WatchProgress @Inject constructor(private val user: UserDao) {

    /** 0 when there is nothing worth resuming. */
    suspend fun resumePosition(profileId: Long, viewerId: Long, kind: String, itemId: Long): Long =
        user.progress(profileId, viewerId, kind, itemId)?.positionMs ?: 0

    suspend fun save(profileId: Long, viewerId: Long, kind: String, itemId: Long, positionMs: Long, durationMs: Long) {
        val nearStart = positionMs < 60_000
        val nearEnd = durationMs > 0 && positionMs > durationMs * 0.95
        if (nearStart || nearEnd) user.clearProgress(profileId, viewerId, kind, itemId)
        else user.upsertProgress(
            WatchProgressEntity(profileId, viewerId, kind, itemId, positionMs, durationMs, System.currentTimeMillis()),
        )
    }

    companion object {
        const val MOVIE = "movie"
        const val EPISODE = "episode"
        const val RECORDING = "recording"
    }
}
