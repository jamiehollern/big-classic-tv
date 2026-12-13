package dev.iptiv.data

import dagger.Lazy
import dev.iptiv.data.profile.Profile
import dev.iptiv.provider.Provider
import dev.iptiv.provider.xtream.XtreamCredentials
import dev.iptiv.provider.xtream.XtreamProvider
import okhttp3.OkHttpClient
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The only place that knows which [Provider] implementation backs a profile.
 * An M3U provider would be chosen here; nothing above this changes.
 */
@Singleton
class ProviderFactory @Inject constructor(private val client: Lazy<OkHttpClient>) {
    /** Null when [host] can not be a host. */
    fun create(host: String, username: String, password: String): Provider? {
        val baseUrl = XtreamCredentials.parseBaseUrl(host) ?: return null
        return XtreamProvider(XtreamCredentials(baseUrl, username, password), client.get())
    }

    fun create(profile: Profile): Provider =
        requireNotNull(create(profile.host, profile.username, profile.password)) { "Profile ${profile.id} has an invalid host" }
}
