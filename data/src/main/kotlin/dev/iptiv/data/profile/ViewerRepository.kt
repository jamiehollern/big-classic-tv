package dev.iptiv.data.profile

import androidx.datastore.core.DataStore
import dev.iptiv.data.db.CatalogueDao
import dev.iptiv.data.db.CategoryEntity
import dev.iptiv.data.db.UserDao
import dev.iptiv.data.db.ViewerAllowedEntity
import dev.iptiv.provider.ContentKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.inject.Inject
import javax.inject.Singleton

enum class PinResult { OK, WRONG, WAIT }

/**
 * Who is watching. The viewers are stored with the sign-ins (encrypted); which one is in
 * use right now is kept in memory only, so a viewer with a PIN is locked again whenever
 * the app starts. Everything the screens read is narrowed through [who].
 */
@Singleton
class ViewerRepository @Inject internal constructor(
    private val store: DataStore<ProfileState>,
    private val user: UserDao,
    private val catalogue: CatalogueDao,
) {
    val viewers: Flow<List<Viewer>> = store.data.map { it.allViewers }.distinctUntilChanged()

    /** The viewer the app starts as; null is whoever used it last. */
    val startViewerId: Flow<Long?> = store.data.map { it.startViewerId }.distinctUntilChanged()

    private val _current = MutableStateFlow<Viewer?>(null)
    /** The viewer in use, or null while nobody has been chosen (the app shows the list of viewers). */
    val current: StateFlow<Viewer?> = _current

    private val _who = MutableStateFlow(Who())
    val who: StateFlow<Who> = _who

    private var wrongTries = 0
    private var waitUntil = 0L

    private fun use(viewer: Viewer?) {
        _current.value = viewer
        if (viewer != null) _who.value = Who(viewer.id, if (viewer.limited) viewer.id else 0)
    }

    /**
     * Picks the viewer for a start of the app, or for coming back to it after a while: the
     * one chosen in settings, else whoever was last. One with a PIN is not let in: [current]
     * becomes null and the list of viewers is shown.
     */
    suspend fun start() {
        val state = store.data.first()
        val all = state.allViewers
        val wanted = all.firstOrNull { it.id == state.startViewerId }
            ?: all.firstOrNull { it.id == state.activeViewerId }
            ?: all.first()
        use(wanted.takeUnless { it.hasPin })
    }

    /** Leaves the current viewer, so the list of viewers is shown. */
    fun leave() = use(null)

    /** Switches to [viewer]. [pin] is needed when it has one. */
    suspend fun enter(viewer: Viewer, pin: String?): PinResult {
        val fresh = store.data.first().allViewers.firstOrNull { it.id == viewer.id } ?: return PinResult.WRONG
        if (fresh.hasPin) {
            if (System.currentTimeMillis() < waitUntil) return PinResult.WAIT
            if (pin == null || !matches(fresh, pin)) {
                if (++wrongTries >= MAX_TRIES) {
                    wrongTries = 0
                    waitUntil = System.currentTimeMillis() + WAIT_MS
                    return PinResult.WAIT
                }
                return PinResult.WRONG
            }
            wrongTries = 0
        }
        store.updateData { it.copy(activeViewerId = fresh.id) }
        use(fresh)
        return PinResult.OK
    }

    suspend fun add(name: String): Viewer {
        var created: Viewer? = null
        store.updateData { state ->
            val viewer = Viewer(state.nextViewerId, name.trim().ifEmpty { "Viewer ${state.nextViewerId}" })
            created = viewer
            state.copy(viewers = state.allViewers + viewer, nextViewerId = state.nextViewerId + 1)
        }
        return checkNotNull(created)
    }

    suspend fun rename(id: Long, name: String) {
        if (name.isNotBlank()) change(id) { it.copy(name = name.trim()) }
    }

    /** Sets the PIN, or removes it when [pin] is null. */
    suspend fun setPin(id: Long, pin: String?) {
        if (pin == null) change(id) { it.copy(pinHash = null, pinSalt = null) }
        else {
            val salt = ByteArray(16).also(SecureRandom()::nextBytes)
            val hash = hash(pin, salt)
            change(id) { it.copy(pinHash = hash.hex(), pinSalt = salt.hex()) }
        }
    }

    /**
     * Turns the limit on or off. Returns false when that would leave no viewer who can change
     * the settings. Turning it on for the first time allows every category of [profileId]
     * that does not look adult, to be gone through afterwards.
     */
    suspend fun setLimited(id: Long, limited: Boolean, profileId: Long): Boolean {
        val all = store.data.first().allViewers
        if (limited && all.none { it.id != id && !it.limited }) return false
        if (limited && user.allowedCount(profileId, id) == 0) allowSafeDefaults(profileId, id)
        change(id) { it.copy(limited = limited) }
        return true
    }

    /** Returns false for the viewer in use and for the last one who can change the settings. */
    suspend fun remove(id: Long): Boolean {
        val all = store.data.first().allViewers
        if (_current.value?.id == id || all.size < 2 || all.none { it.id != id && !it.limited }) return false
        store.updateData { state ->
            val left = state.allViewers.filterNot { it.id == id }
            state.copy(
                viewers = left,
                activeViewerId = if (state.activeViewerId == id) left.first().id else state.activeViewerId,
                startViewerId = state.startViewerId.takeUnless { it == id },
            )
        }
        user.forgetViewer(id)
        return true
    }

    suspend fun setStartViewer(id: Long?) {
        store.updateData { it.copy(startViewerId = id) }
    }

    private suspend fun change(id: Long, edit: (Viewer) -> Viewer) {
        store.updateData { state -> state.copy(viewers = state.allViewers.map { if (it.id == id) edit(it) else it }) }
        if (_current.value?.id == id) use(store.data.first().allViewers.firstOrNull { it.id == id })
    }

    // --- what a limited viewer may watch ---

    fun allowed(profileId: Long, viewerId: Long, kind: ContentKind): Flow<List<String>> =
        user.allowedCategoryIds(profileId, viewerId, kind)

    suspend fun setAllowed(profileId: Long, viewerId: Long, kind: ContentKind, categoryId: String, allowed: Boolean) {
        if (allowed) user.allow(listOf(ViewerAllowedEntity(profileId, viewerId, kind, categoryId)))
        else user.disallow(profileId, viewerId, kind, categoryId)
    }

    suspend fun setAllAllowed(profileId: Long, viewerId: Long, kind: ContentKind, allowed: Boolean) {
        user.disallowAll(profileId, viewerId, kind)
        if (allowed) {
            user.allow(catalogue.categoriesNow(profileId).filter { it.kind == kind }.map { it.allowedFor(viewerId) })
        }
    }

    private suspend fun allowSafeDefaults(profileId: Long, viewerId: Long) {
        val flagged = catalogue.adultCategoryIds(profileId).toHashSet()
        user.allow(
            catalogue.categoriesNow(profileId)
                .filterNot { looksAdult(it.name) || (it.kind == ContentKind.LIVE && it.categoryId in flagged) }
                .map { it.allowedFor(viewerId) },
        )
    }

    private fun CategoryEntity.allowedFor(viewerId: Long) = ViewerAllowedEntity(profileId, viewerId, kind, categoryId)

    private suspend fun matches(viewer: Viewer, pin: String): Boolean {
        val salt = viewer.pinSalt?.unhex() ?: return false
        return MessageDigest.isEqual(hash(pin, salt), viewer.pinHash?.unhex() ?: return false)
    }

    private suspend fun hash(pin: String, salt: ByteArray): ByteArray = withContext(Dispatchers.Default) {
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
            .generateSecret(PBEKeySpec(pin.toCharArray(), salt, PIN_ROUNDS, 256)).encoded
    }

    companion object {
        const val PIN_LENGTH = 4
        private const val PIN_ROUNDS = 20_000
        private const val MAX_TRIES = 5
        private const val WAIT_MS = 60_000L

        private val ADULT = Regex("""xxx|adult|18\s*\+|\+\s*18|porn|erotic|\bsex|nsfw|playboy|hustler""", RegexOption.IGNORE_CASE)

        /** A guess from the name, used only to choose what starts out blocked. */
        internal fun looksAdult(name: String): Boolean = ADULT.containsMatchIn(name)

        private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
        private fun String.unhex(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}
