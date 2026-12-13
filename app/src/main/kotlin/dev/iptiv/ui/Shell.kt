package dev.iptiv.ui

import android.os.SystemClock
import android.util.Log
import android.view.SurfaceView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.iptiv.data.profile.Profile
import dev.iptiv.player.PlayerEngine
import dev.iptiv.ui.guide.GuideViewModel
import dev.iptiv.ui.home.HomeScreen
import kotlinx.coroutines.delay
import dev.iptiv.ui.player.PlayerScreen
import dev.iptiv.ui.player.PlayerViewModel

/**
 * One activity, one player. The video surface is always there; the full-screen
 * player controls or the home screen are drawn on top of it.
 */
@Composable
fun TvShell(profile: Profile, mute: Boolean, onAddProfile: () -> Unit) {
    val vm: PlayerViewModel = viewModel()
    // Bind during the first composition, not after it: playback starts a frame sooner.
    remember(profile) {
        vm.playback.bind(profile)
        if (mute) vm.engine.volume = 0f
        profile.id
    }
    LifecycleStartEffect(Unit) {
        vm.playback.onStart()
        onStopOrDispose { vm.playback.onStop() }
    }
    var home by rememberSaveable { mutableStateOf(false) }
    // Build the guide's data shortly after start-up, off the critical path to first video,
    // so the first time the guide is opened is as fast as every other time.
    var warmGuide by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(GUIDE_WARM_UP_DELAY_MS)
        warmGuide = true
    }
    if (warmGuide) viewModel<GuideViewModel>()
    var homeRequestedAt by remember { mutableLongStateOf(0L) }

    Box(Modifier.fillMaxSize()) {
        if (home) {
            // Time from the key press to the guide being on screen, for the 200ms target.
            LaunchedEffect(Unit) {
                withFrameNanos { }
                Log.i("BigClassic", "guide open after ${SystemClock.uptimeMillis() - homeRequestedAt}ms")
            }
            HomeScreen(
                profile = profile,
                video = { modifier -> VideoSurface(vm.engine, modifier) },
                onWatch = { home = false },
                onAddProfile = onAddProfile,
            )
        } else {
            VideoSurface(vm.engine, Modifier.fillMaxSize())
            PlayerScreen(onOpenHome = {
                homeRequestedAt = SystemClock.uptimeMillis()
                home = true
            }, vm = vm)
        }
    }
}

private const val GUIDE_WARM_UP_DELAY_MS = 2_500L

/** The single video output. Letterboxes to the stream's aspect ratio inside [modifier]. */
@Composable
fun VideoSurface(engine: PlayerEngine, modifier: Modifier = Modifier) {
    val stats by engine.stats.collectAsStateWithLifecycle()
    val aspect = stats.aspect.takeIf { it > 0.5f } ?: (16f / 9f)
    Box(modifier, contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { context ->
                SurfaceView(context).also {
                    it.keepScreenOn = true
                    engine.player.setVideoSurfaceView(it)
                }
            },
            onRelease = { engine.player.clearVideoSurfaceView(it) },
            modifier = Modifier.aspectRatio(aspect),
        )
    }
}
