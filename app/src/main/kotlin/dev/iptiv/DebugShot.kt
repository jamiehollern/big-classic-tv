package dev.iptiv

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.PixelCopy
import java.io.File

/**
 * Debug builds only: saves the app's own UI layer as a PNG so it can be checked over
 * adb. The system screenshot tool can not see past the hardware video plane on Fire TV.
 * Trigger: `adb shell am start -n dev.iptiv/.MainActivity --es shot <name>`,
 * then pull `/sdcard/Android/data/dev.iptiv/files/shots/<name>.png`.
 * The video area is transparent in the capture and is saved as black.
 */
object DebugShot {
    fun capture(activity: Activity, name: String) {
        val debuggable = activity.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        if (!debuggable || Build.VERSION.SDK_INT < 26) return
        val view = activity.window.decorView
        if (view.width == 0) return
        val raw = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        PixelCopy.request(activity.window, raw, { result ->
            if (result != PixelCopy.SUCCESS) {
                Log.w("BigClassic", "shot $name failed: $result")
                return@request
            }
            Thread {
                val flat = Bitmap.createBitmap(raw.width, raw.height, Bitmap.Config.ARGB_8888)
                Canvas(flat).apply {
                    drawColor(Color.BLACK)
                    drawBitmap(raw, 0f, 0f, null)
                }
                val dir = File(activity.getExternalFilesDir(null), "shots").apply { mkdirs() }
                File(dir, "${name.filter { it.isLetterOrDigit() || it == '-' || it == '_' }}.png")
                    .outputStream().use { flat.compress(Bitmap.CompressFormat.PNG, 100, it) }
                Log.i("BigClassic", "shot $name saved")
            }.start()
        }, Handler(Looper.getMainLooper()))
    }
}
