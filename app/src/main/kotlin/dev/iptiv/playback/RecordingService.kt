package dev.iptiv.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.AndroidEntryPoint
import dev.iptiv.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Keeps the app alive, the processor awake and the network up while a recording is being
 * made, so it carries on when the app is left or the device goes to sleep. The recording
 * itself is done by [Recorder]; this stops as soon as that has nothing running.
 */
@AndroidEntryPoint
class RecordingService : Service() {
    @Inject lateinit var recorder: Recorder
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watcher: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bigclassic:recording").apply {
            setReferenceCounted(false)
            acquire(MAX_AWAKE_MS)
        }
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        @Suppress("DEPRECATION")
        wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "bigclassic:recording").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Must come first: a service started for the foreground has a few seconds to say so.
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), type)
        if (intent?.getBooleanExtra(EXTRA_DUE, false) == true) recorder.onAlarm()
        if (watcher == null) {
            watcher = scope.launch {
                recorder.busy.first { !it }
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.release()
        wifiLock?.release()
        super.onDestroy()
    }

    private fun notification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Recordings", NotificationManager.IMPORTANCE_LOW),
            )
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Big Classic TV")
            .setContentText("Recording")
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "recordings"
        private const val NOTIFICATION_ID = 41
        private const val EXTRA_DUE = "due"
        /** Longer than any recording can run; the lock is released when the service stops. */
        private const val MAX_AWAKE_MS = 6 * 3600_000L

        /** [due] asks the recorder to start whatever planned recording has come due. */
        fun start(context: Context, due: Boolean) {
            ContextCompat.startForegroundService(
                context, Intent(context, RecordingService::class.java).putExtra(EXTRA_DUE, due),
            )
        }
    }
}

/** A planned recording's alarm, or the device starting up: let the service work out what is due. */
class RecordingAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) = RecordingService.start(context, due = true)
}
