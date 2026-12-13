package dev.iptiv.ui.recordings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.iptiv.data.db.RecordingEntity
import dev.iptiv.data.db.RecordingStatus
import dev.iptiv.data.recording.RecordingRepository
import dev.iptiv.playback.Playback
import dev.iptiv.playback.Recorder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class RecordingsViewModel @Inject constructor(
    private val playback: Playback,
    val recorder: Recorder,
    private val repo: RecordingRepository,
) : ViewModel() {

    /** Being recorded first, then what is planned (soonest first), then everything else (newest first). */
    val recordings: StateFlow<List<RecordingEntity>?> = playback.currentProfileId.filterNotNull()
        .flatMapLatest { recorder.list(it) }
        .map { list ->
            val running = list.filter { it.status == RecordingStatus.RECORDING }
            val planned = list.filter { it.status == RecordingStatus.SCHEDULED }.sortedBy { it.startUtc }
            val rest = list.filter { it.status != RecordingStatus.RECORDING && it.status != RecordingStatus.SCHEDULED }
            running + planned + rest
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val limitBytes: Long get() = repo.limitBytes

    suspend fun usedBytes(): Long = repo.usedBytes()

    /** Returns false when the file is gone. */
    fun play(recording: RecordingEntity): Boolean {
        val file = repo.fileOf(recording)?.takeIf { it.exists() } ?: return false
        playback.playRecording(recording.id, file, recording.title, recording.channelName)
        return true
    }

    fun stop() = recorder.stop()

    fun remove(recording: RecordingEntity) = recorder.remove(recording)
}
