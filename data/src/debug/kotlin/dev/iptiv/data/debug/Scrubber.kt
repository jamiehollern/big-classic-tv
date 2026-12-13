package dev.iptiv.data.debug

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * Makes a provider response safe to commit. It keeps the shape exactly (which fields
 * exist, and whether each is a string, a number or null), because the shape is what the
 * parsers are tested against, and removes everything that identifies the account or
 * the provider: credentials, the server address, every URL, IP addresses and emails.
 *
 * @param secrets the username, password and host of the profile being captured.
 */
class Scrubber(secrets: List<String>) {
    // Longest first, so a secret that contains another is replaced whole.
    private val secrets = secrets.filter { it.length >= MIN_SECRET }.distinct().sortedByDescending { it.length }
    private val urls = HashMap<String, Int>()

    fun text(value: String): String {
        if (value.isEmpty()) return value
        // URLs go first and go whole: a stream URL has the credentials in its path.
        var out = URL.replace(value) { url(it.value) }
        for (secret in secrets) out = out.replace(secret, "redacted", ignoreCase = true)
        out = EMAIL.replace(out, "someone@example.invalid")
        return IPV4.replace(out, "192.0.2.1")
    }

    /** True when [value] still holds one of the secrets. */
    fun leaks(value: String): Boolean = secrets.any { value.contains(it, ignoreCase = true) }

    /** The same URL always becomes the same placeholder; the file extension is kept. */
    private fun url(original: String): String {
        val path = original.substringAfter("://").substringAfter('/', "").substringBefore('?').substringBefore('#')
        val extension = path.substringAfterLast('.', "")
            .takeIf { it.length in 2..4 && it.all(Char::isLetterOrDigit) && '/' !in it }
        val number = urls.getOrPut(original) { urls.size + 1 }
        return "http://example.invalid/$number" + (extension?.let { ".$it" } ?: "")
    }

    /** @param maxArray longer arrays are cut to this many entries. */
    fun json(element: JsonElement, key: String? = null, maxArray: Int = Int.MAX_VALUE): JsonElement = when (element) {
        is JsonNull -> element
        is JsonObject -> JsonObject(element.mapValues { (name, value) -> json(value, name, maxArray) })
        is JsonArray -> JsonArray(element.take(maxArray).map { json(it, key, maxArray) })
        is JsonPrimitive -> primitive(key, element)
    }

    private fun primitive(key: String?, value: JsonPrimitive): JsonPrimitive {
        val content = ACCOUNT_FIELDS[key?.lowercase()] ?: text(value.content)
        return when {
            value.isString -> JsonPrimitive(content)
            content == value.content -> value
            else -> content.toLongOrNull()?.let(::JsonPrimitive) ?: JsonPrimitive(content)
        }
    }

    companion object {
        private const val MIN_SECRET = 3
        private val URL = Regex("""[a-zA-Z][a-zA-Z0-9+.\-]*://[^\s"'<>\\]+""")
        private val EMAIL = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}""")
        private val IPV4 = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}\b""")

        /** Account fields that are replaced whatever they hold. Dates are personal too. */
        private val ACCOUNT_FIELDS = mapOf(
            "username" to "user", "password" to "pass", "url" to "example.invalid",
            "port" to "8080", "https_port" to "8443", "rtmp_port" to "1935",
            "exp_date" to "1893456000", "created_at" to "1700000000", "message" to "", "user_id" to "1000",
        )

        /**
         * The fields of [entry] and the kind of value in each. Two entries with the same
         * shape exercise the same parser paths, so one of them is enough in a fixture.
         */
        fun shape(entry: JsonObject): String = entry.entries.sortedBy { it.key }.joinToString(",") { (name, value) ->
            name + ":" + when (value) {
                is JsonNull -> "null"
                is JsonArray -> if (value.isEmpty()) "[]" else "[..]"
                is JsonObject -> "{}"
                is JsonPrimitive -> when {
                    !value.isString -> if (value.booleanOrNull != null) "bool" else "num"
                    value.content.isEmpty() -> "empty"
                    value.content.toDoubleOrNull() != null -> "numstr"
                    else -> "str"
                }
            }
        }
    }
}

/** Keeps the first [head] entries of a list and then one entry of every shape not seen yet. */
class ShapeSampler(private val head: Int, private val limit: Int) {
    private val shapes = HashSet<String>()
    var seen = 0
        private set
    var kept = 0
        private set

    fun keep(entry: JsonObject): Boolean {
        val isNewShape = shapes.add(Scrubber.shape(entry))
        val keep = kept < limit && (seen < head || isNewShape)
        seen++
        if (keep) kept++
        return keep
    }
}
