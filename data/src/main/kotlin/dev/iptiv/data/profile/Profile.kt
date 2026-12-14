package dev.iptiv.data.profile

import kotlinx.serialization.Serializable

@Serializable
class Profile(
    val id: Long,
    val name: String,
    val host: String,
    val username: String,
    val password: String,
) {
    // Not a data class: a generated toString would put the password in logs.
    override fun toString(): String = "Profile(id=$id, name=$name)"
    override fun equals(other: Any?): Boolean =
        other is Profile && id == other.id && name == other.name && host == other.host &&
            username == other.username && password == other.password
    override fun hashCode(): Int = id.hashCode()
}

/**
 * Somebody who watches: their own favourites, recents and place in each movie, an optional
 * PIN, and optionally a limit on what they can see. Not tied to a provider sign-in.
 */
@Serializable
class Viewer(
    val id: Long,
    val name: String,
    /** PBKDF2 of the PIN, hex; null when no PIN is set. */
    val pinHash: String? = null,
    val pinSalt: String? = null,
    /** True when this viewer sees only the categories allowed for it. */
    val limited: Boolean = false,
) {
    val hasPin: Boolean get() = pinHash != null

    fun copy(name: String = this.name, pinHash: String? = this.pinHash, pinSalt: String? = this.pinSalt, limited: Boolean = this.limited) =
        Viewer(id, name, pinHash, pinSalt, limited)

    // Not a data class: the hash stays out of logs.
    override fun toString(): String = "Viewer(id=$id, name=$name)"
    override fun equals(other: Any?): Boolean =
        other is Viewer && id == other.id && name == other.name && pinHash == other.pinHash && limited == other.limited
    override fun hashCode(): Int = id.hashCode()

    companion object {
        /** The viewer that exists before any other is made. What was saved before viewers existed is theirs. */
        const val FIRST_ID = 1L
    }
}

/** Whose favourites to use ([viewerId]) and whose limits apply ([filterId], 0 for none). */
data class Who(val viewerId: Long = Viewer.FIRST_ID, val filterId: Long = 0)

@Serializable
internal data class ProfileState(
    val profiles: List<Profile> = emptyList(),
    val activeId: Long? = null,
    val nextId: Long = 1,
    val viewers: List<Viewer> = emptyList(),
    val activeViewerId: Long = Viewer.FIRST_ID,
    val nextViewerId: Long = Viewer.FIRST_ID + 1,
    /** The viewer the app starts as; null means whoever used it last. */
    val startViewerId: Long? = null,
) {
    val active: Profile? get() = profiles.firstOrNull { it.id == activeId }

    /** Never empty: until one is saved there is a single unnamed viewer. */
    val allViewers: List<Viewer> get() = viewers.ifEmpty { listOf(Viewer(Viewer.FIRST_ID, "Main")) }
}
