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

@Serializable
internal data class ProfileState(
    val profiles: List<Profile> = emptyList(),
    val activeId: Long? = null,
    val nextId: Long = 1,
) {
    val active: Profile? get() = profiles.firstOrNull { it.id == activeId }
}
