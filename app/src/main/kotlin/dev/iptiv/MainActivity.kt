package dev.iptiv

import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dagger.hilt.android.AndroidEntryPoint
import dev.iptiv.ui.RootState
import dev.iptiv.ui.RootViewModel
import dev.iptiv.ui.TvShell
import dev.iptiv.ui.setup.ProfileSetupScreen
import dev.iptiv.ui.setup.FirstRunScreen
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.iptiv.ui.theme.IptivTheme
import dev.iptiv.ui.viewers.WhoScreen
import androidx.activity.viewModels

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("shot")?.let { DebugShot.capture(this, it) }
    }

    /** Which remote buttons reach the app at all: `adb logcat -s BigClassic` while pressing them. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            Log.i("BigClassic", "key ${KeyEvent.keyCodeToString(event.keyCode)}")
        }
        return super.dispatchKeyEvent(event)
    }

    private val rootModel: RootViewModel by viewModels()

    override fun onStart() {
        // Before the screens hear about it, so a locked viewer's channel is never started.
        rootModel.onBackOnScreen()
        super.onStart()
    }

    override fun onStop() {
        super.onStop()
        rootModel.onLeftScreen()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // `--ez mute true` on the launch intent silences playback, for unattended testing.
        val mute = intent?.getBooleanExtra("mute", false) == true
        // `--ez firstrun true` shows the first-run screen for a profile that is already set up, to look at it.
        val previewFirstRun = intent?.getBooleanExtra("firstrun", false) == true
        setContent {
            IptivTheme {
                val root: RootViewModel = viewModel()
                val state by root.state.collectAsStateWithLifecycle()
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    when (val s = state) {
                        RootState.Loading -> Unit
                        RootState.NoProfile -> ProfileSetupScreen()
                        is RootState.Ready -> {
                            val owner = LocalLifecycleOwner.current
                            LaunchedEffect(s.profile.id, owner) {
                                // Refresh on a timer only while the app is on screen.
                                owner.repeatOnLifecycle(Lifecycle.State.STARTED) { root.keepFresh(s.profile.id) }
                            }
                            val adding by root.addingProfile.collectAsStateWithLifecycle()
                            // A new profile becomes the active one, which closes the sign-in screen.
                            LaunchedEffect(s.profile.id) { root.addingProfile.value = false }
                            val choosing by root.choosingViewer.collectAsStateWithLifecycle()
                            val viewer = s.viewer
                            if (adding) {
                                BackHandler { root.addingProfile.value = false }
                                ProfileSetupScreen()
                            } else if (viewer == null || choosing) {
                                val viewers by root.viewerList.collectAsStateWithLifecycle()
                                WhoScreen(
                                    viewers, viewer, root::enter,
                                    onCancel = if (viewer == null) null else ({ root.choosingViewer.value = false }),
                                )
                            } else {
                                // Read from preferences, so a normal start goes straight to the picture.
                                var setUp by remember(s.profile.id) { mutableStateOf(root.isSetUp(s.profile.id) && !previewFirstRun) }
                                if (setUp) TvShell(
                                    s.profile, viewer, mute,
                                    onAddProfile = { root.addingProfile.value = true },
                                    onSwitchViewer = { root.choosingViewer.value = true },
                                )
                                else FirstRunScreen(s.profile, onDone = { setUp = true }, preview = previewFirstRun)
                            }
                        }
                    }
                }
            }
        }
    }
}
