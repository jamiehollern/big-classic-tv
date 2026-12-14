package dev.iptiv.ui

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.iptiv.data.AppSettings
import dev.iptiv.data.profile.PinResult
import dev.iptiv.data.profile.Profile
import dev.iptiv.data.profile.ProfileRepository
import dev.iptiv.data.profile.Viewer
import dev.iptiv.data.profile.ViewerRepository
import dev.iptiv.data.sync.SyncScheduler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface RootState {
    data object Loading : RootState
    data object NoProfile : RootState

    /** [viewer] is null while nobody has been chosen: a viewer with a PIN has to enter it first. */
    data class Ready(val profile: Profile, val viewer: Viewer?) : RootState
}

@HiltViewModel
class RootViewModel @Inject constructor(
    profiles: ProfileRepository,
    private val viewers: ViewerRepository,
    private val scheduler: SyncScheduler,
    private val settings: AppSettings,
) : ViewModel() {
    /** False only for a profile whose channels have never been downloaded: it gets the first-run screen. */
    fun isSetUp(profileId: Long): Boolean = settings.isSetUp(profileId)

    private val started = MutableStateFlow(false)

    val state: StateFlow<RootState> = combine(profiles.active, viewers.current, started) { profile, viewer, started ->
        when {
            !started -> RootState.Loading
            profile == null -> RootState.NoProfile
            else -> RootState.Ready(profile, viewer)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, RootState.Loading)

    val viewerList: StateFlow<List<Viewer>> = viewers.viewers.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** True while the sign-in screen is open to add another profile. */
    val addingProfile = MutableStateFlow(false)

    /** True while the list of viewers is open to switch to another one. */
    val choosingViewer = MutableStateFlow(false)

    private var leftAt = 0L

    init {
        viewModelScope.launch {
            viewers.start()
            started.value = true
        }
    }

    suspend fun enter(viewer: Viewer, pin: String?): PinResult =
        viewers.enter(viewer, pin).also { if (it == PinResult.OK) choosingViewer.value = false }

    fun onLeftScreen() {
        leftAt = SystemClock.elapsedRealtime()
    }

    /**
     * Back on screen. After a while away it counts as a new start: a viewer with a PIN is
     * locked again, at once so that not a frame of their channel is shown, and the viewer
     * chosen for starting takes over.
     */
    fun onBackOnScreen() {
        val away = if (leftAt == 0L) 0 else SystemClock.elapsedRealtime() - leftAt
        leftAt = 0
        if (away < LOCK_AFTER_MS || !started.value) return
        if (viewers.current.value?.hasPin == true) viewers.leave()
        choosingViewer.value = false
        viewModelScope.launch { viewers.start() }
    }

    /** Suspends for as long as the app is on screen. */
    suspend fun keepFresh(profileId: Long) {
        scheduler.ensureBackgroundRefresh()
        scheduler.runForegroundLoop(profileId)
    }

    private companion object {
        const val LOCK_AFTER_MS = 5 * 60_000L
    }
}
