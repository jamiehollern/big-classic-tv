package dev.iptiv.data.profile

import androidx.datastore.core.DataStore
import dev.iptiv.data.ProviderFactory
import dev.iptiv.data.db.AccountEntity
import dev.iptiv.data.db.SyncDao
import dev.iptiv.provider.AccountInfo
import dev.iptiv.provider.ProviderException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

sealed interface ConnectResult {
    data class Connected(val profile: Profile, val account: AccountInfo) : ConnectResult
    data object InvalidHost : ConnectResult
    data object Rejected : ConnectResult
    data class Failed(val message: String) : ConnectResult
}

@Singleton
class ProfileRepository @Inject internal constructor(
    private val store: DataStore<ProfileState>,
    private val providers: ProviderFactory,
    private val syncDao: SyncDao,
) {
    val profiles: Flow<List<Profile>> = store.data.map { it.profiles }.distinctUntilChanged()
    val active: Flow<Profile?> = store.data.map { it.active }.distinctUntilChanged()

    suspend fun activeNow(): Profile? = store.data.first().active

    /** Checks the credentials against the provider, and only then saves and activates the profile. */
    suspend fun connect(name: String, host: String, username: String, password: String): ConnectResult {
        val provider = providers.create(host, username.trim(), password)
            ?: return ConnectResult.InvalidHost
        val account = try {
            provider.account()
        } catch (e: ProviderException.Auth) {
            return ConnectResult.Rejected
        } catch (e: ProviderException) {
            return ConnectResult.Failed(e.message.orEmpty())
        }
        var created: Profile? = null
        store.updateData { state ->
            val profile = Profile(
                id = state.nextId,
                name = name.trim().ifEmpty { "My TV" },
                host = host.trim(),
                username = username.trim(),
                password = password,
            )
            created = profile
            state.copy(profiles = state.profiles + profile, activeId = profile.id, nextId = state.nextId + 1)
        }
        val profile = checkNotNull(created)
        syncDao.upsertAccount(account.toEntity(profile.id, System.currentTimeMillis()))
        return ConnectResult.Connected(profile, account)
    }

    suspend fun setActive(id: Long) {
        store.updateData { state -> if (state.profiles.any { it.id == id }) state.copy(activeId = id) else state }
    }

    suspend fun remove(id: Long) {
        store.updateData { state ->
            val remaining = state.profiles.filterNot { it.id == id }
            state.copy(
                profiles = remaining,
                activeId = if (state.activeId == id) remaining.firstOrNull()?.id else state.activeId,
            )
        }
    }
}

internal fun AccountInfo.toEntity(profileId: Long, now: Long) = AccountEntity(
    profileId = profileId,
    status = status,
    expiresAt = expiresAt,
    maxConnections = maxConnections,
    activeConnections = activeConnections,
    isTrial = isTrial,
    serverTimezone = serverTimezone,
    fetchedAt = now,
)
