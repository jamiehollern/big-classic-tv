package dev.iptiv.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.iptiv.data.AppSettings
import dev.iptiv.data.profile.Profile
import dev.iptiv.data.profile.ProfileRepository
import dev.iptiv.data.sync.SyncScheduler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

sealed interface RootState {
    data object Loading : RootState
    data object NoProfile : RootState
    data class Ready(val profile: Profile) : RootState
}

@HiltViewModel
class RootViewModel @Inject constructor(
    profiles: ProfileRepository,
    private val scheduler: SyncScheduler,
    private val settings: AppSettings,
) : ViewModel() {
    /** False only for a profile whose channels have never been downloaded: it gets the first-run screen. */
    fun isSetUp(profileId: Long): Boolean = settings.isSetUp(profileId)

    val state: StateFlow<RootState> = profiles.active
        .map { if (it == null) RootState.NoProfile else RootState.Ready(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, RootState.Loading)

    /** True while the sign-in screen is open to add another profile. */
    val addingProfile = MutableStateFlow(false)

    /** Suspends for as long as the app is on screen. */
    suspend fun keepFresh(profileId: Long) {
        scheduler.ensureBackgroundRefresh()
        scheduler.runForegroundLoop(profileId)
    }
}
