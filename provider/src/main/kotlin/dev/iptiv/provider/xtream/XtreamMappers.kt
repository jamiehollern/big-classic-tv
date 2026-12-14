package dev.iptiv.provider.xtream

import dev.iptiv.provider.AccountInfo
import dev.iptiv.provider.Category
import dev.iptiv.provider.Episode
import dev.iptiv.provider.VodDetails
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import dev.iptiv.provider.LiveChannel
import dev.iptiv.provider.SeriesItem
import dev.iptiv.provider.VodItem
import kotlinx.serialization.json.JsonObject

/* Each mapper returns null for an entry that has no usable id; the caller drops it. */

internal fun JsonObject.toAccountInfo(): AccountInfo? {
    val user = obj("user_info") ?: return null
    val server = obj("server_info")
    return AccountInfo(
        status = user.str("status") ?: "Unknown",
        expiresAt = user.long("exp_date")?.takeIf { it > 0 },
        maxConnections = user.int("max_connections")?.coerceAtLeast(1) ?: 1,
        activeConnections = user.int("active_cons")?.coerceAtLeast(0) ?: 0,
        isTrial = user.bool("is_trial"),
        allowedFormats = user.strings("allowed_output_formats"),
        serverTimezone = server?.str("timezone"),
    )
}

/** `auth` is 0 / "0" / false when credentials are rejected; absent on some panels when fine. */
internal fun JsonObject.isAuthRejected(): Boolean {
    val user = obj("user_info") ?: return false
    return "auth" in user && !user.bool("auth")
}

internal fun JsonObject.toCategory(): Category? {
    val id = str("category_id") ?: return null
    return Category(id = id, name = str("category_name") ?: "Category $id")
}

private fun JsonObject.categoryId(): String? = str("category_id") ?: strings("category_ids").firstOrNull()

internal fun JsonObject.toLiveChannel(): LiveChannel? {
    val id = long("stream_id") ?: return null
    return LiveChannel(
        streamId = id,
        num = int("num") ?: 0,
        name = str("name") ?: "Channel $id",
        logo = str("stream_icon"),
        epgChannelId = str("epg_channel_id"),
        categoryId = categoryId(),
        hasArchive = bool("tv_archive"),
        archiveDays = int("tv_archive_duration")?.coerceAtLeast(0) ?: 0,
        isAdult = bool("is_adult"),
    )
}

internal fun JsonObject.toVodItem(): VodItem? {
    val id = long("stream_id") ?: return null
    return VodItem(
        streamId = id,
        name = str("name") ?: "Movie $id",
        poster = str("stream_icon"),
        categoryId = categoryId(),
        extension = str("container_extension")?.trimStart('.') ?: "mp4",
        rating = double("rating"),
        addedAt = long("added"),
        year = releaseYear(str("year"), str("releaseDate"), str("release_date"), name = str("name")),
    )
}

private val LEADING_YEAR = Regex("""^\s*((?:19|20)\d\d)(?!\d)""")
private val YEAR_IN_NAME = Regex("""[(\[]((?:19|20)\d\d)[)\]]""")

/**
 * The release year from the first of [dates] that starts with one ("2019-03-28", "2019"),
 * else from a year in brackets in [name] ("Ip Man (2008)"). Lists rarely carry a date for
 * movies, but their names usually end in the year.
 */
internal fun releaseYear(vararg dates: String?, name: String?): Int? {
    for (date in dates) date?.let(LEADING_YEAR::find)?.let { return it.groupValues[1].toInt() }
    return name?.let { YEAR_IN_NAME.findAll(it).lastOrNull() }?.groupValues?.get(1)?.toInt()
}

internal fun JsonObject.toSeriesItem(): SeriesItem? {
    val id = long("series_id") ?: return null
    return SeriesItem(
        seriesId = id,
        name = str("name") ?: "Series $id",
        cover = str("cover"),
        categoryId = categoryId(),
        plot = str("plot"),
        rating = double("rating"),
        lastModified = long("last_modified"),
        year = releaseYear(str("releaseDate"), str("release_date"), str("year"), name = str("name")),
    )
}

/**
 * `episodes` in get_series_info is usually an object keyed by season number whose
 * values are arrays, but some panels send an array of arrays or a flat array.
 */
internal fun JsonObject.toEpisodes(): List<Episode> {
    val out = ArrayList<Episode>()
    fun visit(element: JsonElement?, seasonHint: Int?) {
        when (element) {
            is JsonArray -> element.forEach { visit(it, seasonHint) }
            is JsonObject ->
                if ("id" in element || "episode_num" in element) element.toEpisode(seasonHint)?.let(out::add)
                else element.forEach { (key, value) -> visit(value, key.toIntOrNull() ?: seasonHint) }
            else -> Unit
        }
    }
    visit(this["episodes"], null)
    return out.distinctBy { it.id }.sortedWith(compareBy({ it.season }, { it.number }))
}

private fun JsonObject.toEpisode(seasonHint: Int?): Episode? {
    val id = long("id") ?: return null
    val info = obj("info")
    val number = int("episode_num") ?: 0
    return Episode(
        id = id,
        season = int("season") ?: seasonHint ?: 1,
        number = number,
        title = str("title") ?: "Episode $number",
        extension = str("container_extension")?.trimStart('.') ?: "mp4",
        plot = info?.str("plot"),
        image = info?.str("movie_image") ?: info?.str("cover_big"),
        durationSecs = info?.int("duration_secs")?.coerceAtLeast(0) ?: 0,
    )
}

internal fun JsonObject.toVodDetails(): VodDetails? {
    val info = obj("info") ?: return null
    return VodDetails(
        plot = info.str("plot") ?: info.str("description"),
        genre = info.str("genre"),
        year = (info.str("releasedate") ?: info.str("release_date") ?: info.str("year"))?.take(4),
        durationSecs = info.int("duration_secs")?.coerceAtLeast(0) ?: 0,
        backdrop = info.strings("backdrop_path").firstOrNull(),
    )
}
