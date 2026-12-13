package dev.iptiv.playback

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.AlarmManagerCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.iptiv.data.catalogue.CatalogueRepository
import dev.iptiv.data.db.ChannelEntity
import dev.iptiv.data.db.RecordingEntity
import dev.iptiv.data.db.RecordingStatus
import dev.iptiv.data.profile.ProfileRepository
import dev.iptiv.data.recording.RecordingRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/** A scheduled recording is due while something else is on screen: record it, or carry on watching? */
class DuePrompt(val recording: RecordingEntity, val deadlineMs: Long)

/**
 * Records live TV to this device. The account plays one stream at a time, so a recording
 * is always a copy of the one live stream the player engine is downloading:
 *
 *  - Recording what is on screen copies the stream being watched.
 *  - A scheduled recording that comes due while the app is not on screen downloads its
 *    channel with no picture. If something else is being watched, the viewer is asked.
 *
 * Only one recording runs at a time. Main thread only.
 */
@Singleton
class Recorder @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repo: RecordingRepository,
    private val playback: Playback,
    private val profiles: ProfileRepository,
    private val catalogue: CatalogueRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val engine get() = playback.engine

    private val _active = MutableStateFlow<RecordingEntity?>(null)
    /** The recording being made now. */
    val active: StateFlow<RecordingEntity?> = _active

    private val _prompt = MutableStateFlow<DuePrompt?>(null)
    val prompt: StateFlow<DuePrompt?> = _prompt

    private val _busy = MutableStateFlow(false)
    /** True while the background service must keep the app alive. */
    val busy: StateFlow<Boolean> = _busy

    private var stopJob: Job? = null
    private var promptJob: Job? = null
    private var checking = false
    /** Above zero while a recording is being set up, so nothing tidies the connection away underneath it. */
    private var starting = 0

    /** Tidies up after a previous run of the app, once, before anything else looks at the list. */
    private val restored = scope.async(start = CoroutineStart.LAZY) { restore() }

    init {
        // Off the critical path to the first video frame.
        scope.launch {
            delay(STARTUP_CHECK_DELAY_MS)
            checkDue()
        }
    }

    fun list(profileId: Long): Flow<List<RecordingEntity>> = repo.all(profileId)

    /** Bytes written so far to the recording in progress. */
    fun activeBytes(): Long = engine.recordedBytes()

    /**
     * Records [channel], which must be the live channel on screen, until [endUtc].
     * Returns a message for the screen when it could not start.
     */
    suspend fun recordNow(channel: ChannelEntity, title: String, endUtc: Long): String? {
        restored.await()
        val profileId = playback.boundProfileId ?: return "No profile is signed in"
        if (_active.value != null) return "A recording is already running"
        if (playback.liveChannelId != channel.streamId || !playback.isLive) return "Only the live channel on screen can be recorded"
        val now = nowSec()
        val row = repo.insert(
            RecordingEntity(
                profileId = profileId, streamId = channel.streamId, channelName = channel.name, title = title,
                // Never "scheduled", even for a moment: the check for due recordings must not pick it up.
                startUtc = now, endUtc = endUtc.coerceAtLeast(now + 60), status = RecordingStatus.RECORDING,
            ),
        )
        return start(row, padEndMs = 0)
    }

    /** Plans a recording of a programme that has not started. Returns a message when it can't be planned. */
    suspend fun schedule(profileId: Long, channel: ChannelEntity, title: String, startUtc: Long, endUtc: Long): String? {
        restored.await()
        if (endUtc <= nowSec()) return "That programme has finished"
        repo.overlapping(startUtc, endUtc).firstOrNull()?.let {
            return "It overlaps with “${it.title}”, and only one programme can be recorded at a time"
        }
        repo.insert(
            RecordingEntity(
                profileId = profileId, streamId = channel.streamId, channelName = channel.name, title = title,
                startUtc = startUtc, endUtc = endUtc, status = RecordingStatus.SCHEDULED,
            ),
        )
        checkDue()
        return null
    }

    /** Stops the recording in progress and keeps what was recorded. */
    fun stop() {
        val row = _active.value ?: return
        if (engine.isRecording) engine.stopRecording()
        // The engine reports the end itself; this covers the case where it already has nothing running.
        scope.launch {
            delay(END_GRACE_MS)
            if (_active.value?.id == row.id) finish(row.id, repo.fileOf(row)?.length() ?: 0L, null)
        }
    }

    /** Cancels a planned recording, stops a running one, or deletes a finished one with its file. */
    fun remove(row: RecordingEntity) {
        scope.launch {
            if (_active.value?.id == row.id) {
                engine.stopRecording()
                withTimeoutOrNull(END_WAIT_MS) { _active.first { it?.id != row.id } }
            }
            if (_prompt.value?.recording?.id == row.id) closePrompt()
            repo.byId(row.id)?.let { repo.delete(it) }
            arm()
        }
    }

    /** The alarm for a planned recording went off, or the device restarted. Called by the background service. */
    fun onAlarm() {
        _busy.value = true
        scope.launch { checkDue() }
    }

    /** The viewer's answer to [prompt]. */
    fun answerPrompt(record: Boolean) {
        val prompt = _prompt.value ?: return
        closePrompt()
        scope.launch {
            val row = repo.byId(prompt.recording.id)?.takeIf { it.status == RecordingStatus.SCHEDULED }
            if (row == null) Unit
            else if (!record) repo.update(row.copy(status = RecordingStatus.MISSED, note = "Skipped to keep watching something else"))
            else {
                val channel = catalogue.channel(row.profileId, row.streamId)
                if (channel == null || playback.boundProfileId != row.profileId) fail(row, "The channel is no longer available")
                else {
                    playback.tune(channel)
                    start(row, PAD_END_MS)
                }
            }
            settle()
        }
    }

    private fun closePrompt() {
        promptJob?.cancel()
        _prompt.value = null
    }

    /** Starts whatever is due, marks what was missed, and sets the alarm for the next one. */
    private suspend fun checkDue() {
        restored.await()
        if (checking) return
        checking = true
        try {
            val now = nowSec()
            for (row in repo.inStatus(RecordingStatus.SCHEDULED)) {
                if (row.endUtc <= now) {
                    repo.update(row.copy(status = RecordingStatus.MISSED, note = "The device was off or the app was not running"))
                } else if (row.startUtc - EARLY_SEC <= now && _prompt.value?.recording?.id != row.id) {
                    begin(row)
                }
            }
        } finally {
            checking = false
        }
        settle()
    }

    private suspend fun begin(row: RecordingEntity) {
        starting++
        try {
            beginNow(row)
        } finally {
            starting--
        }
    }

    private suspend fun beginNow(row: RecordingEntity) {
        _active.value?.let { running ->
            // The one before is only still going because of the minute added to its end.
            if (running.endUtc > row.startUtc + EARLY_SEC) return fail(row, "Another recording was still running")
            engine.stopRecording()
            withTimeoutOrNull(END_WAIT_MS) { _active.first { it == null } }
        }
        val profile = profiles.profiles.first().firstOrNull { it.id == row.profileId }
            ?: return fail(row, "Its profile has been removed")
        when {
            !playback.visible -> {
                playback.capture(profile, row.streamId)
                if (start(row, PAD_END_MS) != null) playback.releaseIfHidden()
            }
            playback.boundProfileId == row.profileId && playback.liveChannelId == row.streamId && playback.isLive ->
                start(row, PAD_END_MS)
            else -> {
                // Something else is on screen. Ask; if nobody answers, nobody is watching, so record.
                _busy.value = true
                _prompt.value = DuePrompt(row, System.currentTimeMillis() + PROMPT_MS)
                promptJob?.cancel()
                promptJob = scope.launch {
                    delay(PROMPT_MS)
                    answerPrompt(record = true)
                }
            }
        }
    }

    /** Begins copying the live stream into [row]'s file. Returns a message when it could not. */
    private suspend fun start(row: RecordingEntity, padEndMs: Long): String? {
        starting++
        try {
            return startNow(row, padEndMs)
        } finally {
            starting--
        }
    }

    private suspend fun startNow(row: RecordingEntity, padEndMs: Long): String? {
        val budget = repo.budgetBytes()
        if (budget < MIN_BUDGET_BYTES) {
            val why = "Recordings storage is full. Delete a recording or raise the limit in Settings"
            fail(row, why)
            return why
        }
        val file = repo.newFile(row.id)
        val started = engine.startRecording(row.streamId, file, budget) { bytes, problem ->
            scope.launch { finish(row.id, bytes, problem) }
        }
        if (!started) {
            val why = "The channel could not be recorded"
            fail(row, why)
            return why
        }
        val running = row.copy(status = RecordingStatus.RECORDING, file = file.name, startedAt = System.currentTimeMillis())
        repo.update(running)
        _active.value = running
        _busy.value = true
        RecordingService.start(context, due = false)
        stopJob?.cancel()
        stopJob = scope.launch {
            delay((row.endUtc * 1000 + padEndMs - System.currentTimeMillis()).coerceAtLeast(0))
            stop()
        }
        Log.i(TAG, "recording ${row.id} started")
        return null
    }

    private suspend fun finish(id: Long, bytes: Long, problem: String?) {
        if (_active.value?.id == id) {
            stopJob?.cancel()
            _active.value = null
        }
        val row = repo.byId(id)
        if (row != null && row.status == RecordingStatus.RECORDING) {
            val kept = bytes >= MIN_KEEP_BYTES
            if (!kept) repo.fileOf(row)?.delete()
            repo.update(
                row.copy(
                    status = if (kept) RecordingStatus.DONE else RecordingStatus.FAILED,
                    sizeBytes = if (kept) bytes else 0,
                    file = if (kept) row.file else null,
                    endedAt = System.currentTimeMillis(),
                    note = problem ?: if (kept) null else "Nothing arrived from the channel",
                ),
            )
            Log.i(TAG, "recording $id ended after ${bytes / 1_048_576} MB${problem?.let { ": $it" } ?: ""}")
        }
        if (_active.value == null && starting == 0 && !engine.isRecording) playback.releaseIfHidden()
        settle()
    }

    private suspend fun fail(row: RecordingEntity, why: String) {
        repo.update(row.copy(status = RecordingStatus.FAILED, note = why, endedAt = System.currentTimeMillis()))
        Log.i(TAG, "recording ${row.id} failed: $why")
    }

    /** Sets the alarm for the next planned recording and lets the service go when nothing needs it. */
    private suspend fun settle() {
        arm()
        _busy.value = _active.value != null || _prompt.value != null || starting > 0
    }

    private suspend fun arm() {
        val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = PendingIntent.getBroadcast(
            context, 0, Intent(context, RecordingAlarmReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val asking = _prompt.value?.recording?.id
        val next = repo.inStatus(RecordingStatus.SCHEDULED).firstOrNull { it.id != asking }
        if (next == null) {
            alarms.cancel(intent)
            return
        }
        val at = (next.startUtc - EARLY_SEC) * 1000
        try {
            AlarmManagerCompat.setExactAndAllowWhileIdle(alarms, AlarmManager.RTC_WAKEUP, at, intent)
        } catch (e: SecurityException) {
            // Exact alarms were refused (newer Android only): a minute or so late is better than never.
            alarms.set(AlarmManager.RTC_WAKEUP, at, intent)
        }
    }

    /** Nothing can be recording when the app has only just started: close off what a dead run left open. */
    private suspend fun restore() {
        for (row in repo.inStatus(RecordingStatus.RECORDING)) {
            val size = repo.fileOf(row)?.length() ?: 0L
            val kept = size >= MIN_KEEP_BYTES
            if (!kept) repo.fileOf(row)?.delete()
            repo.update(
                row.copy(
                    status = if (kept) RecordingStatus.DONE else RecordingStatus.FAILED,
                    sizeBytes = if (kept) size else 0,
                    file = if (kept) row.file else null,
                    endedAt = System.currentTimeMillis(),
                    note = "The app was closed while recording",
                ),
            )
        }
    }

    private fun nowSec() = System.currentTimeMillis() / 1000

    companion object {
        private const val TAG = "BigClassic"
        /** A planned recording starts this long before the programme, and ends [PAD_END_MS] after it. */
        private const val EARLY_SEC = 45L
        private const val PAD_END_MS = 90_000L
        private const val PROMPT_MS = 30_000L
        private const val STARTUP_CHECK_DELAY_MS = 4_000L
        private const val END_WAIT_MS = 3_000L
        private const val END_GRACE_MS = 1_500L
        private const val MIN_BUDGET_BYTES = 50L * 1024 * 1024
        /** Less than this is not worth keeping: the stream never really started. */
        private const val MIN_KEEP_BYTES = 1L * 1024 * 1024
        /** How long "record until I stop it" runs if it is never stopped. */
        const val OPEN_ENDED_SEC = 3 * 3600L
    }
}
