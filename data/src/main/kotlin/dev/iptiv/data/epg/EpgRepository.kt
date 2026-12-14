package dev.iptiv.data.epg

import dev.iptiv.data.db.EpgDao
import dev.iptiv.data.db.EpgMetaEntity
import dev.iptiv.data.db.ProgrammeHit
import dev.iptiv.data.db.ProgrammeRow
import dev.iptiv.data.profile.ViewerRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/** Local programme data. Every call is a Room query; none touches the network. */
@Singleton
class EpgRepository @Inject constructor(private val dao: EpgDao, private val viewers: ViewerRepository) {

    /** The programme on now (if known) followed by what comes next. */
    suspend fun nowAndNext(profileId: Long, epgChannelId: String?, limit: Int = 2): List<ProgrammeRow> {
        val id = epgChannelId?.lowercase() ?: return emptyList()
        return dao.nowAndNext(profileId, id, nowSec(), limit)
    }

    /** Programmes overlapping [from, to) for each EPG id, in start order. Ids are matched case-insensitively. */
    suspend fun programmes(profileId: Long, epgIds: Collection<String>, from: Long, to: Long): Map<String, List<ProgrammeRow>> {
        val out = HashMap<String, MutableList<ProgrammeRow>>()
        for (chunk in epgIds.map { it.lowercase() }.distinct().chunked(SQL_VARIABLES)) {
            for (row in dao.programmes(profileId, chunk, from, to)) out.getOrPut(row.epgId) { ArrayList() }.add(row)
        }
        return out
    }

    /** Title of the current programme per lower-cased EPG id. */
    suspend fun onNow(profileId: Long, epgIds: Collection<String>): Map<String, ProgrammeRow> {
        val out = HashMap<String, ProgrammeRow>()
        val at = nowSec()
        for (chunk in epgIds.map { it.lowercase() }.distinct().chunked(SQL_VARIABLES)) {
            for (row in dao.onNow(profileId, chunk, at)) out[row.epgId] = row
        }
        return out
    }

    suspend fun search(profileId: Long, query: String, limit: Int = 40): List<ProgrammeHit> =
        dao.searchProgrammes(profileId, query, nowSec(), limit, viewers.who.value.filterId)

    fun meta(profileId: Long): Flow<EpgMetaEntity?> = dao.meta(profileId)
    fun programmeCount(profileId: Long): Flow<Int> = dao.programmeCount(profileId)

    private fun nowSec() = System.currentTimeMillis() / 1000

    private companion object {
        /** SQLite allows 999 bound variables per statement on the oldest supported devices. */
        const val SQL_VARIABLES = 900
    }
}
