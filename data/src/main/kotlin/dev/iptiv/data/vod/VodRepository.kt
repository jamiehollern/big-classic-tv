package dev.iptiv.data.vod

import dev.iptiv.data.ProviderFactory
import dev.iptiv.data.db.CatalogueDao
import dev.iptiv.data.db.EpisodeEntity
import dev.iptiv.data.db.SeriesEntity
import dev.iptiv.data.db.UserDao
import dev.iptiv.data.db.VodDetailEntity
import dev.iptiv.data.db.VodEntity
import dev.iptiv.data.db.WatchProgressEntity
import dev.iptiv.data.profile.ProfileRepository
import dev.iptiv.provider.ProviderException
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Movies and series. Lists come from Room. Plots and episode lists are fetched the
 * first time something is opened and cached, so the screen shows what it has at once
 * and fills in when the answer arrives; a failed fetch just leaves the cached state.
 */
@Singleton
class VodRepository @Inject constructor(
    private val dao: CatalogueDao,
    private val user: UserDao,
    private val providers: ProviderFactory,
    private val profiles: ProfileRepository,
) {
    /** [categoryId] null means the most recently added. */
    fun movies(profileId: Long, categoryId: String?): Flow<List<VodEntity>> =
        if (categoryId == null) dao.recentVod(profileId, RECENT_LIMIT) else dao.vodInCategory(profileId, categoryId)

    fun series(profileId: Long, categoryId: String?): Flow<List<SeriesEntity>> =
        if (categoryId == null) dao.recentSeries(profileId, RECENT_LIMIT) else dao.seriesInCategory(profileId, categoryId)

    suspend fun movie(profileId: Long, streamId: Long): VodEntity? = dao.vod(profileId, streamId)
    suspend fun seriesItem(profileId: Long, seriesId: Long): SeriesEntity? = dao.series(profileId, seriesId)

    suspend fun searchMovies(profileId: Long, query: String, limit: Int = 30) = dao.searchVod(profileId, query, limit)
    suspend fun searchSeries(profileId: Long, query: String, limit: Int = 30) = dao.searchSeries(profileId, query, limit)

    fun movieDetail(profileId: Long, streamId: Long): Flow<VodDetailEntity?> = dao.vodDetail(profileId, streamId)
    fun episodes(profileId: Long, seriesId: Long): Flow<List<EpisodeEntity>> = dao.episodes(profileId, seriesId)

    suspend fun progress(profileId: Long, kind: String, itemId: Long): WatchProgressEntity? =
        user.progress(profileId, kind, itemId)

    suspend fun clearProgress(profileId: Long, kind: String, itemId: Long) = user.clearProgress(profileId, kind, itemId)

    /** Fetches and caches a movie's details. Returns false when the provider could not be reached. */
    suspend fun refreshMovieDetail(profileId: Long, streamId: Long): Boolean {
        val profile = profiles.activeNow()?.takeIf { it.id == profileId } ?: return false
        return try {
            val details = providers.create(profile).vodDetails(streamId)
            if (details != null) {
                dao.upsertVodDetail(
                    VodDetailEntity(
                        profileId, streamId, details.plot, details.genre, details.year,
                        details.durationSecs, details.backdrop,
                    ),
                )
            }
            true
        } catch (e: ProviderException) {
            false
        }
    }

    /** Fetches and caches a series' episodes. Returns false when the provider could not be reached. */
    suspend fun refreshEpisodes(profileId: Long, seriesId: Long): Boolean {
        val profile = profiles.activeNow()?.takeIf { it.id == profileId } ?: return false
        return try {
            val episodes = providers.create(profile).episodes(seriesId)
            // An empty answer never replaces episodes already cached.
            if (episodes.isNotEmpty()) {
                dao.replaceEpisodes(
                    profileId, seriesId,
                    episodes.map {
                        EpisodeEntity(
                            profileId, it.id, seriesId, it.season, it.number, it.title,
                            it.extension, it.plot, it.image, it.durationSecs,
                        )
                    },
                )
            }
            true
        } catch (e: ProviderException) {
            false
        }
    }

    private companion object {
        const val RECENT_LIMIT = 120
    }
}
