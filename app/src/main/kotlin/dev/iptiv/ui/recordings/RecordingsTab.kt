package dev.iptiv.ui.recordings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.iptiv.data.db.RecordingEntity
import dev.iptiv.data.db.RecordingStatus
import dev.iptiv.ui.common.Badge
import dev.iptiv.ui.common.Choices
import dev.iptiv.ui.common.FocusPlate
import dev.iptiv.ui.common.Formats
import dev.iptiv.ui.common.LocalDialogs
import dev.iptiv.ui.common.Option
import dev.iptiv.ui.common.ProgressLine
import dev.iptiv.ui.home.HomeDimens
import dev.iptiv.ui.theme.IptivColors
import kotlinx.coroutines.delay

/** What has been recorded, what is being recorded and what is planned. */
@Composable
fun RecordingsTab(contentFocus: FocusRequester, onWatch: () -> Unit, vm: RecordingsViewModel) {
    val loaded by vm.recordings.collectAsStateWithLifecycle()
    val list = loaded.orEmpty()
    val dialogs = LocalDialogs.current
    var focused by remember { mutableStateOf<RecordingEntity?>(null) }
    var used by remember { mutableLongStateOf(0L) }
    var liveBytes by remember { mutableLongStateOf(0L) }
    val recordingNow = list.any { it.status == RecordingStatus.RECORDING }
    // Disk use is a folder listing, so it is read off the main thread and again while a recording grows.
    LaunchedEffect(list, recordingNow) {
        do {
            used = vm.usedBytes()
            liveBytes = vm.recorder.activeBytes()
            delay(2_000)
        } while (recordingNow)
    }

    fun open(recording: RecordingEntity) {
        val options = buildList {
            when (recording.status) {
                RecordingStatus.DONE -> {
                    add(Option("Play") {
                        if (vm.play(recording)) onWatch() else dialogs.tell("Can't play that", "The recording's file is missing.")
                    })
                    add(Option("Delete") { vm.remove(recording) })
                }
                RecordingStatus.RECORDING -> {
                    add(Option("Stop recording") { vm.stop() })
                    add(Option("Stop and delete") { vm.remove(recording) })
                }
                RecordingStatus.SCHEDULED -> add(Option("Cancel this recording") { vm.remove(recording) })
                else -> add(Option("Remove from the list") { vm.remove(recording) })
            }
            add(Option("Close") {})
        }
        dialogs.show(Choices(recording.title, { describe(recording) }, options))
    }

    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.height(HomeDimens.HeroHeight).fillMaxWidth().padding(end = HomeDimens.PreviewWidth + 24.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            val item = focused?.let { f -> list.firstOrNull { it.id == f.id } }
            Text(
                item?.channelName ?: "Recordings", color = IptivColors.Accent,
                style = MaterialTheme.typography.labelLarge, maxLines = 1,
            )
            Text(
                item?.title ?: if (loaded != null && list.isEmpty()) "Nothing recorded yet" else "Recordings",
                color = IptivColors.Text, style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                item?.let(::describe)
                    ?: "To record what you are watching, press OK twice on live TV. To record something later, press OK on it in the TV Guide.",
                color = IptivColors.TextDim, style = MaterialTheme.typography.bodyMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ProgressLine(used.toFloat() / vm.limitBytes.coerceAtLeast(1), Modifier.width(220.dp))
                Text(
                    "${size(used)} of ${size(vm.limitBytes)} used",
                    color = IptivColors.TextFaint, style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        LazyColumn(
            // The list starts below the live picture, so it can use the full width.
            Modifier.fillMaxSize().padding(top = 12.dp)
                .focusRequester(contentFocus).focusRestorer(),
            contentPadding = PaddingValues(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            items(list, key = { it.id }) { recording ->
                FocusPlate(
                    onClick = { open(recording) },
                    modifier = Modifier.fillMaxWidth().onFocusChanged { if (it.isFocused) focused = recording },
                ) {
                    Row(
                        Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        StatusBadge(recording.status)
                        Text(
                            recording.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            recording.channelName, Modifier.width(170.dp), style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "${Formats.day(recording.startUtc)}  ${Formats.time(recording.startUtc)}",
                            Modifier.width(120.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                        )
                        Text(
                            when (recording.status) {
                                RecordingStatus.DONE -> size(recording.sizeBytes)
                                RecordingStatus.RECORDING -> size(liveBytes)
                                else -> ""
                            },
                            Modifier.width(64.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusBadge(status: String) {
    val (text, color) = when (status) {
        RecordingStatus.RECORDING -> "RECORDING" to IptivColors.Rec
        RecordingStatus.SCHEDULED -> "PLANNED" to IptivColors.Accent
        RecordingStatus.DONE -> "SAVED" to IptivColors.Good
        RecordingStatus.MISSED -> "MISSED" to IptivColors.TextFaint
        else -> "FAILED" to IptivColors.Bad
    }
    Row(Modifier.width(88.dp)) { Badge(text, color) }
}

private fun describe(recording: RecordingEntity): String {
    val whenText = "${Formats.day(recording.startUtc)}  ${Formats.range(recording.startUtc, recording.endUtc)}"
    val state = when (recording.status) {
        RecordingStatus.RECORDING -> "Recording now, until ${Formats.time(recording.endUtc)}"
        RecordingStatus.SCHEDULED -> "Will record. If something else is on screen at the time, you will be asked first"
        RecordingStatus.DONE -> {
            val started = recording.startedAt
            val ended = recording.endedAt
            val length = if (started != null && ended != null) "${((ended - started) / 60_000).coerceAtLeast(1)} min, " else ""
            "$length${size(recording.sizeBytes)}"
        }
        RecordingStatus.MISSED -> "Not recorded"
        else -> "Failed"
    }
    return listOfNotNull("${recording.channelName}  ·  $whenText", state + (recording.note?.let { ". $it" } ?: "")).joinToString("\n")
}

private fun size(bytes: Long): String =
    if (bytes >= 1_073_741_824L) "%.1f GB".format(bytes / 1_073_741_824.0) else "${bytes / 1_048_576} MB"
