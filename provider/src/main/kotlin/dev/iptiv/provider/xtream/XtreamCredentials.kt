package dev.iptiv.provider.xtream

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class XtreamCredentials(
    val baseUrl: HttpUrl,
    val username: String,
    val password: String,
) {
    // Deliberately no data class: the generated toString would leak the password.
    override fun toString(): String = "XtreamCredentials(${baseUrl.host})"

    /** Removes the username and password, raw or URL-encoded, from [text]. */
    fun redact(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        var out: String = text
        for (secret in secrets) out = out.replace(secret, "***")
        return out
    }

    private val secrets: List<String> by lazy {
        val probe = baseUrl.newBuilder()
            .addPathSegment(username).addPathSegment(password)
            .addQueryParameter("u", username).addQueryParameter("p", password)
            .build()
        // Longest first so a secret containing another is replaced whole.
        (listOf(username, password) + probe.encodedPathSegments.takeLast(2) +
            listOfNotNull(probe.encodedQuery?.substringAfter("u=")?.substringBefore("&p="),
                probe.encodedQuery?.substringAfter("&p=")))
            .filter { it.length >= 2 }
            .distinct()
            .sortedByDescending { it.length }
    }

    companion object {
        private val PANEL_FILES = setOf("player_api.php", "get.php", "xmltv.php", "panel_api.php")

        /**
         * Accepts what people actually type or paste: `example.com:8080`,
         * `http://example.com:8080/`, or a full `get.php?...` playlist link.
         * Returns null when it cannot be a host.
         */
        fun parseBaseUrl(input: String): HttpUrl? {
            val trimmed = input.trim()
            if (trimmed.isEmpty()) return null
            val withScheme = if ("://" in trimmed) trimmed else "http://$trimmed"
            val parsed = withScheme.toHttpUrlOrNull() ?: return null
            val segments = parsed.pathSegments.filter { it.isNotEmpty() }
                .let { if (it.lastOrNull() in PANEL_FILES) it.dropLast(1) else it }
            val builder = HttpUrl.Builder().scheme(parsed.scheme).host(parsed.host).port(parsed.port)
            segments.forEach(builder::addPathSegment)
            return builder.build()
        }
    }
}
