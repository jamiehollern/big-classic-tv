package dev.iptiv.baselineprofile

import android.content.Intent
import android.view.KeyEvent
import androidx.benchmark.macro.MacrobenchmarkScope

const val APP = "tv.bigclassic"

/** Starts the app with the sound off: these run unattended. A profile must already be signed in. */
fun MacrobenchmarkScope.launchMuted() {
    val intent = Intent(Intent.ACTION_MAIN)
        .setClassName(APP, "$APP.MainActivity")
        .putExtra("mute", true)
    startActivityAndWait(intent)
}

fun MacrobenchmarkScope.openGuide() {
    device.pressKeyCode(KeyEvent.KEYCODE_MENU)
    device.waitForIdle()
}

fun MacrobenchmarkScope.scrollGuide(rows: Int = 40) {
    repeat(rows) { device.pressKeyCode(KeyEvent.KEYCODE_DPAD_DOWN) }
    repeat(6) { device.pressKeyCode(KeyEvent.KEYCODE_DPAD_RIGHT) }
    device.waitForIdle()
}
