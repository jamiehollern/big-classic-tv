package dev.iptiv.provider.xtream

import dev.iptiv.provider.AccountInfo
import dev.iptiv.provider.Category
import dev.iptiv.provider.ContentKind
import dev.iptiv.provider.EpgDownload
import dev.iptiv.provider.EpgValidators
import dev.iptiv.provider.Episode
import dev.iptiv.provider.VodDetails
import kotlinx.coroutines.withContext
import okhttp3.Response
import java.util.concurrent.TimeUnit
import dev.iptiv.provider.LiveChannel
import dev.iptiv.provider.Provider
import dev.iptiv.provider.ProviderException
import dev.iptiv.provider.SeriesItem
import dev.iptiv.provider.VodItem
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.decodeToSequence
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalSerializationApi::class)
class XtreamProvider(
    private val credentials: XtreamCredentials,
    private val client: OkHttpClient,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : Provider {

    override val origin: String =
        credentials.baseUrl.newBuilder().encodedPath("/").build().toString().trimEnd('/')

    override suspend fun account(): AccountInfo {
        val objects = fetch(action = null) { it }.toList().flatten()
        return objects.firstOrNull()?.toAccountInfo()
            ?: throw ProviderException.Malformed("no account details in the response")
    }

    override suspend fun categories(kind: ContentKind): List<Category> {
        val action = when (kind) {
            ContentKind.LIVE -> "get_live_categories"
            ContentKind.VOD -> "get_vod_categories"
            ContentKind.SERIES -> "get_series_categories"
        }
        return fetch(action) { it.toCategory() }.toList().flatten().distinctBy { it.id }
    }

    override fun liveChannels(): Flow<List<LiveChannel>> = fetch("get_live_streams") { it.toLiveChannel() }
    override fun vodItems(): Flow<List<VodItem>> = fetch("get_vod_streams") { it.toVodItem() }
    override fun seriesItems(): Flow<List<SeriesItem>> = fetch("get_series") { it.toSeriesItem() }

    override suspend fun episodes(seriesId: Long): List<Episode> =
        fetchObject("get_series_info", "series_id", seriesId)?.toEpisodes().orEmpty()

    override suspend fun vodDetails(streamId: Long): VodDetails? =
        fetchObject("get_vod_info", "vod_id", streamId)?.toVodDetails()

    override suspend fun <T> epg(previous: EpgValidators?, consume: (EpgDownload) -> T): T? {
        val url = credentials.baseUrl.newBuilder()
            .addPathSegment("xmltv.php")
            .addQueryParameter("username", credentials.username)
            .addQueryParameter("password", credentials.password)
            .build()
        val request = Request.Builder().url(url).apply {
            previous?.etag?.let { header("If-None-Match", it) }
            previous?.lastModified?.let { header("If-Modified-Since", it) }
        }.build()
        // The panel can take a while to start sending a large guide.
        return execute(request, epgClient) { response ->
            if (response.code == 304) return@execute null
            if (!response.isSuccessful) throw ProviderException.Http(response.code)
            val now = EpgValidators(response.header("ETag"), response.header("Last-Modified"))
            // Some panels ignore conditional requests but still send the same validators.
            val unchanged = previous != null &&
                ((now.etag != null && now.etag == previous.etag) ||
                    (now.etag == null && now.lastModified != null && now.lastModified == previous.lastModified))
            if (unchanged) null else consume(EpgDownload(response.body.byteStream(), now))
        }
    }

    private val epgClient: OkHttpClient by lazy {
        client.newBuilder().readTimeout(90, TimeUnit.SECONDS).build()
    }

    /** A small single-object response, read whole. Null when the body is not an object. */
    private suspend fun fetchObject(action: String, idName: String, id: Long): JsonObject? {
        val url = apiUrl(action).newBuilder().addQueryParameter(idName, id.toString()).build()
        return execute(Request.Builder().url(url).build(), client) { response ->
            if (!response.isSuccessful) throw ProviderException.Http(response.code)
            val stream = BufferedInputStream(response.body.byteStream(), 64 * 1024)
            if (stream.peekFirstChar() != '{') null
            else JSON.decodeFromStream<JsonObject>(stream).also { if (it.isAuthRejected()) throw ProviderException.Auth() }
        }
    }

    /** Runs a blocking call on [io], cancelling it if the coroutine is cancelled. */
    private suspend fun <T> execute(request: Request, client: OkHttpClient, block: (Response) -> T): T =
        withContext(io) {
            val call = client.newCall(request)
            val watcher = launch { try { awaitCancellation() } finally { call.cancel() } }
            try {
                call.execute().use { response ->
                    if (response.code == 401 || response.code == 403) throw ProviderException.Auth()
                    block(response)
                }
            } catch (e: IOException) {
                coroutineContext.ensureActive()
                throw ProviderException.Network(credentials.redact(e.message).ifEmpty { e.javaClass.simpleName })
            } catch (e: SerializationException) {
                throw ProviderException.Malformed("invalid JSON")
            } finally {
                watcher.cancel()
            }
        }

    override fun liveUrl(streamId: Long): String = streamUrl("live", "$streamId.ts")

    override fun vodUrl(streamId: Long, extension: String): String =
        streamUrl("movie", "$streamId.${extension.trimStart('.')}")

    override fun episodeUrl(episodeId: Long, extension: String): String =
        streamUrl("series", "$episodeId.${extension.trimStart('.')}")

    override fun catchupUrl(streamId: Long, startEpochSec: Long, durationMin: Int, serverZone: ZoneId): String {
        val start = CATCHUP_TIME.format(Instant.ofEpochSecond(startEpochSec).atZone(serverZone))
        return credentials.baseUrl.newBuilder()
            .addPathSegment("timeshift")
            .addPathSegment(credentials.username)
            .addPathSegment(credentials.password)
            .addPathSegment(durationMin.coerceAtLeast(1).toString())
            // The colon is part of the panel's format, so this segment must not be re-encoded.
            .addEncodedPathSegment(start)
            .addPathSegment("$streamId.ts")
            .build().toString()
    }

    private fun streamUrl(kind: String, file: String): String =
        credentials.baseUrl.newBuilder()
            .addPathSegment(kind)
            .addPathSegment(credentials.username)
            .addPathSegment(credentials.password)
            .addPathSegment(file)
            .build().toString()

    private fun apiUrl(action: String?): HttpUrl =
        credentials.baseUrl.newBuilder()
            .addPathSegment("player_api.php")
            .addQueryParameter("username", credentials.username)
            .addQueryParameter("password", credentials.password)
            .apply { if (action != null) addQueryParameter("action", action) }
            .build()

    /**
     * Streams one API response as batches of mapped entries. The body is decoded
     * while it downloads; entries that are not objects or have no id are dropped.
     */
    private fun <T : Any> fetch(action: String?, map: (JsonObject) -> T?): Flow<List<T>> = channelFlow {
        val call = client.newCall(Request.Builder().url(apiUrl(action)).build())
        // Blocking IO does not see coroutine cancellation, so cancel the call explicitly.
        val watcher = launch { try { awaitCancellation() } finally { call.cancel() } }
        try {
            call.execute().use { response ->
                if (response.code == 401 || response.code == 403) throw ProviderException.Auth()
                if (!response.isSuccessful) throw ProviderException.Http(response.code)
                emitEntries(BufferedInputStream(response.body.byteStream(), 64 * 1024), map)
            }
        } catch (e: IOException) {
            coroutineContext.ensureActive()
            // The cause is dropped on purpose: its message can carry the request URL.
            throw ProviderException.Network(credentials.redact(e.message).ifEmpty { e.javaClass.simpleName })
        } catch (e: SerializationException) {
            throw ProviderException.Malformed("invalid JSON")
        } finally {
            watcher.cancel()
        }
    }.buffer(1).flowOn(io)

    private suspend fun <T : Any> ProducerScope<List<T>>.emitEntries(stream: InputStream, map: (JsonObject) -> T?) {
        when (stream.peekFirstChar()) {
            '[' -> {
                val elements = JSON.decodeToSequence<JsonElement>(stream, DecodeSequenceMode.ARRAY_WRAPPED)
                for (batch in elements.mapNotNull { (it as? JsonObject)?.let(map) }.chunked(BATCH)) send(batch)
            }
            '{' -> {
                val root = JSON.decodeFromStream<JsonObject>(stream)
                if (root.isAuthRejected()) throw ProviderException.Auth()
                // Either a single object (account details) or, on some panels, a list
                // returned as an object keyed by index.
                val entries = map(root)?.let(::listOf)
                    ?: root.values.mapNotNull { (it as? JsonObject)?.let(map) }
                for (batch in entries.chunked(BATCH)) send(batch)
            }
            '<' -> throw ProviderException.Malformed("got a web page instead of data")
            // Empty body, `null`, `false`: panels use all of these for "nothing here".
            else -> Unit
        }
    }

    /** First significant character without consuming it; skips whitespace and a UTF-8 BOM. */
    private fun InputStream.peekFirstChar(): Char? {
        while (true) {
            mark(1)
            val b = read()
            if (b == -1) return null
            if (b == 0xEF || b == 0xBB || b == 0xBF || b.toChar().isWhitespace()) continue
            reset()
            return b.toChar()
        }
    }

    private companion object {
        const val BATCH = 500
        val JSON = Json { ignoreUnknownKeys = true; isLenient = true }
        val CATCHUP_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd:HH-mm")
    }
}
