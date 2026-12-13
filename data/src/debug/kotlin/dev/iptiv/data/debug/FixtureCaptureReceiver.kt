package dev.iptiv.data.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import android.util.Xml
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import dev.iptiv.data.profile.ProfileRepository
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import java.io.File
import kotlin.concurrent.thread

@EntryPoint
@InstallIn(SingletonComponent::class)
interface FixtureEntryPoint {
    fun profiles(): ProfileRepository
    fun client(): OkHttpClient
}

/** Debug builds only. Send it with the app on screen; see `scripts/capture-fixtures.sh`. */
class FixtureCaptureReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val entry = EntryPointAccessors.fromApplication(app, FixtureEntryPoint::class.java)
        thread(name = "fixture-capture") {
            val result = runCatching {
                val profile = runBlocking { entry.profiles().activeNow() } ?: return@runCatching "no profile"
                FixtureCapture(entry.client(), profile, File(app.getExternalFilesDir(null), "fixtures")) {
                    Xml.newPullParser()
                }.run()
            }.getOrElse { "failed: ${it.javaClass.simpleName}" } // never the message: it can hold the URL
            Log.i("BigClassic", "fixtures: $result")
        }
    }
}
