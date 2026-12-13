package dev.iptiv.data.debug

import dev.iptiv.data.profile.Profile
import dev.iptiv.provider.xtream.XtreamCredentials
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.decodeToSequence
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.io.Writer
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * Saves small, scrubbed samples of what the provider really sends, for the test suite.
 * Everything is scrubbed here, on the device, before it is written: the files this
 * leaves behind hold no credentials, no server address and no URLs. Nothing is logged
 * but counts.
 */
@OptIn(ExperimentalSerializationApi::class)
class FixtureCapture(
    client: OkHttpClient,
    profile: Profile,
    private val outDir: File,
    private val newParser: () -> XmlPullParser,
) {
    private val client = client.newBuilder().readTimeout(90, TimeUnit.SECONDS).build()
    private val username = profile.username
    private val password = profile.password
    private val base: HttpUrl = requireNotNull(XtreamCredentials.parseBaseUrl(profile.host))
    private val scrubber = Scrubber(
        listOf(
            username, password, base.host,
            base.newBuilder().addPathSegment(username).build().encodedPathSegments.last(),
            base.newBuilder().addPathSegment(password).build().encodedPathSegments.last(),
        ),
    )
    private val facts = LinkedHashMap<String, JsonElement>()

    /** Returns a one-line summary that is safe to log. */
    fun run(): String {
        outDir.deleteRecursively()
        outDir.mkdirs()
        facts["captured_at"] = JsonPrimitive(System.currentTimeMillis() / 1000)

        whole(null, "account.json")
        whole("get_live_categories", "live_categories.json")
        whole("get_vod_categories", "vod_categories.json")
        whole("get_series_categories", "series_categories.json")
        val live = sampled("get_live_streams", "live_streams.json")
        val vod = sampled("get_vod_streams", "vod_streams.json")
        val series = sampled("get_series", "series.json")
        vod.firstId("stream_id")?.let { whole("get_vod_info", "vod_info.json", "vod_id" to it) }
        series.firstId("series_id")?.let { whole("get_series_info", "series_info.json", "series_id" to it) }
        val epgIds = live.mapNotNull { it["epg_channel_id"].asText()?.lowercase() }.filter { it.isNotEmpty() }
        xmltv(LinkedHashSet(epgIds))

        val leaking = outDir.listFiles().orEmpty().filter { scrubber.leaks(it.readText()) }
        leaking.forEach { it.delete() }
        facts["leak_check"] = JsonPrimitive(if (leaking.isEmpty()) "passed" else "failed: ${leaking.map { it.name }}")
        File(outDir, "manifest.json").writeText(PRETTY.encodeToString(JsonElement.serializer(), JsonObject(facts)))
        return "${outDir.listFiles().orEmpty().size} files, leak check ${if (leaking.isEmpty()) "passed" else "FAILED"}"
    }

    private fun api(action: String?, extra: Pair<String, String>? = null): Request {
        val url = base.newBuilder().addPathSegment("player_api.php")
            .addQueryParameter("username", username).addQueryParameter("password", password)
            .apply { if (action != null) addQueryParameter("action", action) }
            .apply { if (extra != null) addQueryParameter(extra.first, extra.second) }
            .build()
        return Request.Builder().url(url).build()
    }

    private fun <T> get(request: Request, block: (Response) -> T): T =
        client.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code}" }
            block(response)
        }

    /** A small response kept in full, with long arrays cut down. */
    private fun whole(action: String?, file: String, extra: Pair<String, String>? = null) {
        val scrubbed = get(api(action, extra)) { response ->
            val body = JSON.decodeFromStream<JsonElement>(response.body.byteStream())
            scrubber.json(body, maxArray = if (extra == null) Int.MAX_VALUE else DETAIL_ARRAY_LIMIT)
        }
        write(file, scrubbed)
    }

    /** A big list, decoded as it downloads; only a sample of it is kept. */
    private fun sampled(action: String, file: String): List<JsonObject> {
        val sampler = ShapeSampler(HEAD, LIMIT)
        val kept = ArrayList<JsonObject>()
        get(api(action)) { response ->
            val stream = BufferedInputStream(response.body.byteStream(), 64 * 1024)
            stream.mark(1)
            val first = stream.read()
            stream.reset()
            val entries: Sequence<JsonElement> =
                if (first == '['.code) JSON.decodeToSequence(stream, DecodeSequenceMode.ARRAY_WRAPPED)
                // Some panels send a list as an object keyed by index.
                else (JSON.decodeFromStream<JsonElement>(stream) as? JsonObject)?.values?.asSequence().orEmpty()
            for (entry in entries) {
                if (entry is JsonObject && sampler.keep(entry)) kept += scrubber.json(entry) as JsonObject
            }
            facts["$action.shape"] = JsonPrimitive(if (first == '['.code) "array" else "object")
        }
        facts["$action.total"] = JsonPrimitive(sampler.seen)
        facts["$action.kept"] = JsonPrimitive(sampler.kept)
        write(file, JsonArray(kept))
        return kept
    }

    private fun List<JsonObject>.firstId(key: String): String? = firstNotNullOfOrNull { it[key].asText() }

    private fun JsonElement?.asText(): String? = (this as? JsonPrimitive)?.jsonPrimitive?.content?.takeIf { it != "null" }

    private fun write(file: String, element: JsonElement) {
        File(outDir, file).writeText(PRETTY.encodeToString(JsonElement.serializer(), element))
    }

    /**
     * Keeps the guide for channels in the sampled lineup, plus a few channels nothing
     * points at, with a limited number of programmes each.
     */
    private fun xmltv(wanted: Set<String>) {
        val url = base.newBuilder().addPathSegment("xmltv.php")
            .addQueryParameter("username", username).addQueryParameter("password", password).build()
        get(Request.Builder().url(url).build()) { response ->
            facts["xmltv.etag"] = JsonPrimitive(response.header("ETag") != null)
            facts["xmltv.last_modified"] = JsonPrimitive(response.header("Last-Modified") != null)
            val raw = BufferedInputStream(response.body.byteStream(), 64 * 1024)
            raw.mark(2)
            val gzip = raw.read() == 0x1f && raw.read() == 0x8b
            raw.reset()
            facts["xmltv.gzip"] = JsonPrimitive(gzip)
            File(outDir, "xmltv.xml").bufferedWriter().use { out ->
                copyGuide(if (gzip) GZIPInputStream(raw) else raw, wanted, out)
            }
        }
    }

    private fun copyGuide(input: InputStream, wanted: Set<String>, out: Writer) {
        val parser = newParser()
        parser.setInput(input, null)
        val kept = HashMap<String, Int>()
        var matched = 0
        var strays = 0
        var channels = 0
        var programmes = 0
        out.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (parser.name) {
                    // The generator names the panel software or the provider, so it is not copied.
                    "tv" -> out.write("<tv generator-info-name=\"example\">\n")
                    "channel" -> {
                        channels++
                        val id = parser.getAttributeValue(null, "id").orEmpty()
                        val isWanted = id.lowercase() in wanted && matched < MATCHED_CHANNELS
                        val isStray = !isWanted && id.lowercase() !in wanted && strays < STRAY_CHANNELS
                        if (isWanted || isStray) {
                            if (isWanted) matched++ else strays++
                            kept[id] = 0
                            copyElement(parser, out)
                            out.write("\n")
                        } else skip(parser)
                    }
                    "programme" -> {
                        programmes++
                        val id = parser.getAttributeValue(null, "channel").orEmpty()
                        val count = kept[id]
                        if (count != null && count < PROGRAMMES_PER_CHANNEL) {
                            kept[id] = count + 1
                            copyElement(parser, out)
                            out.write("\n")
                        } else skip(parser)
                    }
                    else -> skip(parser)
                }
            }
            event = parser.next()
        }
        out.write("</tv>\n")
        facts["xmltv.channels_total"] = JsonPrimitive(channels)
        facts["xmltv.programmes_total"] = JsonPrimitive(programmes)
        facts["xmltv.channels_kept"] = JsonPrimitive(kept.size)
        facts["xmltv.channels_unmatched_kept"] = JsonPrimitive(strays)
        facts["xmltv.programmes_kept"] = JsonPrimitive(kept.values.sum())
    }

    /** Copies the element the parser is on, scrubbing attribute values and text. */
    private fun copyElement(parser: XmlPullParser, out: Writer) {
        val name = parser.name
        out.write("<$name")
        writeAttributes(parser, out)
        out.write(">")
        while (true) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> copyElement(parser, out)
                XmlPullParser.TEXT -> out.write(escape(scrubber.text(parser.text.orEmpty())))
                XmlPullParser.END_TAG, XmlPullParser.END_DOCUMENT -> break
            }
        }
        out.write("</$name>")
    }

    private fun writeAttributes(parser: XmlPullParser, out: Writer) {
        for (i in 0 until parser.attributeCount) {
            out.write(" ${parser.getAttributeName(i)}=\"${escape(scrubber.text(parser.getAttributeValue(i)))}\"")
        }
    }

    private fun skip(parser: XmlPullParser) {
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> return
            }
        }
    }

    private fun escape(text: String): String =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private companion object {
        const val HEAD = 60
        const val LIMIT = 250
        const val DETAIL_ARRAY_LIMIT = 4
        const val MATCHED_CHANNELS = 40
        const val STRAY_CHANNELS = 5
        const val PROGRAMMES_PER_CHANNEL = 40
        val JSON = Json { isLenient = true }
        val PRETTY = Json { prettyPrint = true }
    }
}
