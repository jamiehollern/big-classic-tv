package dev.iptiv.provider.real

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest

/**
 * The samples in `testdata/real`: what the provider really sends, scrubbed and cut
 * down on the device by `scripts/capture-fixtures.sh`.
 */
object RealData {
    const val GUIDE_ETAG = "\"guide-v1\""

    fun text(name: String): String =
        checkNotNull(javaClass.getResourceAsStream("/real/$name")) { "missing testdata/real/$name" }
            .bufferedReader().use { it.readText() }

    private val manifest by lazy { Json.parseToJsonElement(text("manifest.json")).jsonObject }

    /** A number recorded at capture time, such as `get_live_streams.kept`. */
    fun fact(name: String): Long = manifest.getValue(name).jsonPrimitive.long

    /** Epoch seconds when the samples were taken: "now" for anything that reads the guide. */
    val capturedAt: Long get() = fact("captured_at")

    private val files = mapOf(
        null to "account.json",
        "get_live_categories" to "live_categories.json",
        "get_vod_categories" to "vod_categories.json",
        "get_series_categories" to "series_categories.json",
        "get_live_streams" to "live_streams.json",
        "get_vod_streams" to "vod_streams.json",
        "get_series" to "series.json",
        "get_vod_info" to "vod_info.json",
        "get_series_info" to "series_info.json",
    )

    /** Answers like the provider's panel does, including "not modified" for the guide. */
    val dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val url = checkNotNull(request.url)
            return when (url.encodedPath) {
                "/player_api.php" -> files[url.queryParameter("action")]
                    ?.let { MockResponse.Builder().code(200).body(text(it)).build() }
                    ?: MockResponse.Builder().code(404).build()
                "/xmltv.php" ->
                    if (request.headers["If-None-Match"] == GUIDE_ETAG) MockResponse.Builder().code(304).build()
                    else MockResponse.Builder().code(200).addHeader("ETag", GUIDE_ETAG).body(text("xmltv.xml")).build()
                else -> MockResponse.Builder().code(404).build()
            }
        }
    }
}
