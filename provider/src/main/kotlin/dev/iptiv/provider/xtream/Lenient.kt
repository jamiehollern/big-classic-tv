package dev.iptiv.provider.xtream

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * Xtream Codes panels return the same field as a string, a number, null, an
 * empty string, or not at all, depending on the panel version. Everything is
 * read through these helpers so no shape can throw.
 */

private fun JsonElement?.primitiveText(): String? {
    if (this == null || this is JsonNull || this !is JsonPrimitive) return null
    val text = content.trim()
    return if (text.isEmpty() || text.equals("null", ignoreCase = true)) null else text
}

internal fun JsonObject.str(key: String): String? = this[key].primitiveText()

internal fun JsonObject.long(key: String): Long? {
    val text = this[key].primitiveText() ?: return null
    return text.toLongOrNull() ?: text.toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong()
}

internal fun JsonObject.int(key: String): Int? =
    long(key)?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()

internal fun JsonObject.double(key: String): Double? =
    this[key].primitiveText()?.toDoubleOrNull()?.takeIf { it.isFinite() }

/** True for 1, "1", true, "true", "yes". Anything else, including absent, is false. */
internal fun JsonObject.bool(key: String): Boolean {
    val text = this[key].primitiveText() ?: return false
    return text == "1" || text.equals("true", ignoreCase = true) || text.equals("yes", ignoreCase = true)
}

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

/** A list of strings whether the field is an array, a single value, or absent. */
internal fun JsonObject.strings(key: String): List<String> = when (val value = this[key]) {
    is JsonArray -> value.mapNotNull { it.primitiveText() }
    else -> listOfNotNull(value.primitiveText())
}
