package dev.iptiv.ui.setup

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.iptiv.data.profile.ConnectResult
import dev.iptiv.data.profile.ProfileRepository
import dev.iptiv.data.sync.SyncScheduler
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ProfileSetupViewModel @Inject constructor(
    private val profiles: ProfileRepository,
    private val scheduler: SyncScheduler,
) : ViewModel() {
    var name by mutableStateOf("")
    var host by mutableStateOf("")
    var username by mutableStateOf("")
    var password by mutableStateOf("")
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun connect() {
        if (busy) return
        if (host.isBlank() || username.isBlank() || password.isEmpty()) {
            error = "Enter the server address, username and password."
            return
        }
        busy = true
        error = null
        viewModelScope.launch {
            when (val result = profiles.connect(name, host, username, password)) {
                // The root screen switches as soon as the profile is stored.
                is ConnectResult.Connected -> scheduler.syncNow()
                ConnectResult.InvalidHost -> error = "That server address doesn't look right. Example: http://example.com:8080"
                ConnectResult.Rejected -> error = "The provider rejected that username or password."
                is ConnectResult.Failed -> error = result.message
            }
            busy = false
        }
    }
}
