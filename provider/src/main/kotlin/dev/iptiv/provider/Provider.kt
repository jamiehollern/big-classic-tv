package dev.iptiv.provider

import kotlinx.coroutines.flow.Flow
import java.time.ZoneId

/**
 * A source of channels, VOD and playback URLs. The UI never talks to this:
 * only the sync layer in `:data` and the player's URL resolution do.
 *
 * List endpoints are Flows of batches so a 20k-entry catalogue is never held
 * in memory as one list.
 */
interface Provider {
    /** Validates credentials. Throws [ProviderException.Auth] when rejected. */
    suspend fun account(): AccountInfo

    suspend fun categories(kind: ContentKind): List<Category>

    fun liveChannels(): Flow<List<LiveChannel>>
    fun vodItems(): Flow<List<VodItem>>
    fun seriesItems(): Flow<List<SeriesItem>>

    /** Episodes of a series, fetched on demand. */
    suspend fun episodes(seriesId: Long): List<Episode>

    /** Plot and other details of a movie; null when the provider has none. */
    suspend fun vodDetails(streamId: Long): VodDetails?

    /**
     * Downloads the full EPG and hands the stream to [consume] while it is still
     * arriving. [consume] runs on an IO thread and may block. Returns null without
     * calling it when the provider reports the file unchanged since [previous].
     */
    suspend fun <T> epg(previous: EpgValidators?, consume: (EpgDownload) -> T): T?

    fun liveUrl(streamId: Long): String
    fun vodUrl(streamId: Long, extension: String): String
    fun episodeUrl(episodeId: Long, extension: String): String

    /** Catch-up stream starting at [startEpochSec]; the provider expects server-local time. */
    fun catchupUrl(streamId: Long, startEpochSec: Long, durationMin: Int, serverZone: ZoneId): String

    /** Scheme, host and port only, for DNS/TCP pre-warming. Never contains credentials. */
    val origin: String
}

sealed class ProviderException(message: String) : Exception(message) {
    /** Credentials rejected. */
    class Auth : ProviderException("The provider rejected the username or password")

    /** Could not reach the provider. The message is already credential-free. */
    class Network(detail: String) : ProviderException("Could not reach the provider: $detail")

    class Http(val code: Int) : ProviderException("The provider returned HTTP $code")

    /** The response was not something we could read, e.g. an HTML error page. */
    class Malformed(detail: String) : ProviderException("Unreadable provider response: $detail")
}
