package dev.iptiv.provider

enum class ContentKind { LIVE, VOD, SERIES }

data class AccountInfo(
    /** Provider's status string, e.g. "Active", "Expired", "Banned", "Disabled". */
    val status: String,
    /** Epoch seconds; null means no expiry. */
    val expiresAt: Long?,
    val maxConnections: Int,
    val activeConnections: Int,
    val isTrial: Boolean,
    val allowedFormats: List<String>,
    /** IANA zone id of the server, used for catch-up URLs. */
    val serverTimezone: String?,
) {
    val isActive: Boolean get() = status.equals("Active", ignoreCase = true)
}

data class Category(
    val id: String,
    val name: String,
)

data class LiveChannel(
    val streamId: Long,
    /** Provider's own channel number; 0 when absent. */
    val num: Int,
    val name: String,
    val logo: String?,
    val epgChannelId: String?,
    val categoryId: String?,
    val hasArchive: Boolean,
    val archiveDays: Int,
    val isAdult: Boolean,
)

data class VodItem(
    val streamId: Long,
    val name: String,
    val poster: String?,
    val categoryId: String?,
    val extension: String,
    val rating: Double?,
    /** Epoch seconds. */
    val addedAt: Long?,
    /** Year of release, when the provider says or the name ends in one. */
    val year: Int? = null,
)

data class SeriesItem(
    val seriesId: Long,
    val name: String,
    val cover: String?,
    val categoryId: String?,
    val plot: String?,
    val rating: Double?,
    /** Epoch seconds. */
    val lastModified: Long?,
    /** Year of first release, when the provider says or the name ends in one. */
    val year: Int? = null,
)

data class Episode(
    val id: Long,
    val season: Int,
    val number: Int,
    val title: String,
    val extension: String,
    val plot: String?,
    val image: String?,
    val durationSecs: Int,
)

data class VodDetails(
    val plot: String?,
    val genre: String?,
    val year: String?,
    val durationSecs: Int,
    val backdrop: String?,
)

/** HTTP validators from the previous EPG download, used to skip an unchanged file. */
class EpgValidators(val etag: String?, val lastModified: String?)

/** An EPG download in progress. [stream] is XMLTV, possibly gzipped. */
class EpgDownload(val stream: java.io.InputStream, val validators: EpgValidators)
