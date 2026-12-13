package dev.iptiv.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dagger.hilt.android.AndroidEntryPoint
import dev.iptiv.data.AppSettings
import dev.iptiv.data.catalogue.CatalogueRepository
import dev.iptiv.data.profile.ProfileRepository
import dev.iptiv.playback.Recorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Debug builds only. Plans a recording of the last-watched channel (or `--el stream <id>`)
 * starting `--ei in <seconds>` from now and lasting `--ei for <seconds>`, so the path that
 * records with nothing on screen can be tested from adb without touching the TV.
 */
@AndroidEntryPoint
class DebugRecordReceiver : BroadcastReceiver() {
    @Inject lateinit var recorder: Recorder
    @Inject lateinit var profiles: ProfileRepository
    @Inject lateinit var catalogue: CatalogueRepository
    @Inject lateinit var settings: AppSettings

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                val profile = profiles.activeNow() ?: return@launch
                val streamId = intent.getLongExtra("stream", settings.lastChannel(profile.id)?.streamId ?: -1)
                val channel = catalogue.channel(profile.id, streamId)
                if (channel == null) {
                    Log.i("BigClassic", "debug recording: no such channel")
                    return@launch
                }
                val start = System.currentTimeMillis() / 1000 + intent.getIntExtra("in", 60)
                val end = start + intent.getIntExtra("for", 60)
                val problem = recorder.schedule(profile.id, channel, "Test recording", start, end)
                Log.i("BigClassic", "debug recording planned: ${problem ?: "ok"}")
            } finally {
                pending.finish()
            }
        }
    }
}
