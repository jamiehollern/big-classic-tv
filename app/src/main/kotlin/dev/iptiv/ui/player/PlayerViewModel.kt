package dev.iptiv.ui.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.iptiv.data.AppSettings
import dev.iptiv.data.db.ChannelEntity
import dev.iptiv.data.db.ProgrammeRow
import dev.iptiv.data.epg.EpgRepository
import dev.iptiv.playback.Playback
import dev.iptiv.playback.Recorder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class PlayerViewModel @Inject constructor(
    val playback: Playback,
    val recorder: Recorder,
    private val epg: EpgRepository,
    private val settings: AppSettings,
) : ViewModel() {
    val engine get() = playback.engine
    val debug: StateFlow<Boolean> = settings.debugOverlay.flow

    private val minuteTicker = flow {
        while (true) {
            emit(Unit)
            delay(30_000)
        }
    }

    /** Now and next for the channel in the banner. A local query, re-run as time passes. */
    val nowNext: StateFlow<List<ProgrammeRow>> =
        combine(playback.shownChannel, minuteTicker) { channel, _ -> channel }
            .mapLatest { channel ->
                val profileId = playback.currentProfileId.value
                if (channel == null || profileId == null) emptyList()
                else epg.nowAndNext(profileId, channel.epgChannelId)
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _digits = MutableStateFlow("")
    val digits: StateFlow<String> = _digits
    private val _notice = MutableStateFlow<String?>(null)
    /** A short message such as "No channel 123". */
    val notice: StateFlow<String?> = _notice
    private var digitJob: Job? = null

    fun onDigit(digit: Int) {
        if (!playback.isLive) return
        _digits.value = (_digits.value + digit).takeLast(MAX_DIGITS).trimStart('0').ifEmpty { if (digit == 0) "" else "$digit" }
        digitJob?.cancel()
        if (_digits.value.isEmpty()) return
        digitJob = viewModelScope.launch {
            delay(DIGIT_COMMIT_MS)
            commitDigits()
        }
    }

    /** Returns true when there were digits to commit. */
    fun commitDigits(): Boolean {
        val entered = _digits.value
        if (entered.isEmpty()) return false
        digitJob?.cancel()
        _digits.value = ""
        viewModelScope.launch {
            val number = entered.toIntOrNull() ?: return@launch
            if (!playback.tuneNumber(number)) {
                _notice.value = "No channel $number"
                delay(2_000)
                _notice.value = null
            }
        }
        return true
    }

    fun toggleDebug() = settings.debugOverlay.toggle()

    /** Records the live channel on screen until [endUtc]; [onProblem] gets a message if it can't. */
    fun record(channel: ChannelEntity, title: String, endUtc: Long, onProblem: (String) -> Unit) {
        viewModelScope.launch { recorder.recordNow(channel, title, endUtc)?.let(onProblem) }
    }

    /** Title of what is on now for each channel in [channels], keyed by stream id. */
    suspend fun onNow(channels: List<ChannelEntity>): Map<Long, String> {
        val profileId = playback.currentProfileId.value ?: return emptyMap()
        val ids = channels.mapNotNull { it.epgChannelId }
        if (ids.isEmpty()) return emptyMap()
        val byEpg = epg.onNow(profileId, ids)
        val out = HashMap<Long, String>(channels.size)
        for (c in channels) c.epgChannelId?.lowercase()?.let(byEpg::get)?.let { out[c.streamId] = it.title }
        return out
    }

    private companion object {
        const val MAX_DIGITS = 5
        const val DIGIT_COMMIT_MS = 1_500L
    }
}
