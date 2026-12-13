package dev.iptiv.ui.player

import android.view.KeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.iptiv.playback.NowPlaying
import dev.iptiv.playback.Recorder
import dev.iptiv.ui.common.Choices
import dev.iptiv.ui.common.Formats
import dev.iptiv.ui.common.LocalDialogs
import dev.iptiv.ui.common.Option
import androidx.compose.runtime.DisposableEffect
import kotlinx.coroutines.delay

/**
 * Full-screen viewing. The video itself is drawn by the shell underneath; this is
 * the remote handling and everything that appears on top of the picture.
 *
 *  Live:   Up/Down or CH+/CH- zap · OK banner, OK again to record · Back previous channel, twice for the guide
 *          Play/Pause pause · Back returns to live
 *          Left/Right channel list · Menu, Guide or long OK guide · digits direct entry
 *  Video:  Left/Right skip 10s · OK pause · Back returns to where it was started from
 *  Both:   Rewind/Fast forward search at 1x, again for 2x, 4x, 10x; Play/Pause or OK watches from there, Back cancels
 *  Both:   long Play/Pause toggles the debug overlay
 */
@Composable
fun PlayerScreen(onOpenHome: () -> Unit, vm: PlayerViewModel = viewModel()) {
    val playback = vm.playback
    val shown by playback.shownChannel.collectAsStateWithLifecycle()
    val nowPlaying by playback.nowPlaying.collectAsStateWithLifecycle()
    val state by vm.engine.state.collectAsStateWithLifecycle()
    val nowNext by vm.nowNext.collectAsStateWithLifecycle()
    val digits by vm.digits.collectAsStateWithLifecycle()
    val notice by vm.notice.collectAsStateWithLifecycle()
    val debug by vm.debug.collectAsStateWithLifecycle()

    val live = nowPlaying == null || nowPlaying is NowPlaying.Live
    var listOpen by remember { mutableStateOf(false) }
    var bannerVisible by remember { mutableStateOf(false) }
    var bannerNudge by remember { mutableIntStateOf(0) }
    var transportNudge by remember { mutableIntStateOf(0) }
    var transportVisible by remember { mutableStateOf(false) }
    var shiftNudge by remember { mutableIntStateOf(0) }
    var shiftBarVisible by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val keys = remember { KeyMemory() }
    val dialogs = LocalDialogs.current
    val recording by vm.recorder.active.collectAsStateWithLifecycle()
    val scan by vm.engine.scanSpeed.collectAsStateWithLifecycle()
    DisposableEffect(dialogs) {
        dialogs.refocus = { focus.requestFocus() }
        onDispose { }
    }

    /** OK on the banner: what can be done with the programme on now. */
    fun showOptions() {
        val channel = shown ?: return
        val nowSec = System.currentTimeMillis() / 1000
        val current = nowNext.firstOrNull { it.startUtc <= nowSec && it.endUtc > nowSec }
        val problem: (String) -> Unit = { dialogs.tell("Can't record", it) }
        val options = buildList {
            val running = recording
            if (running != null) {
                add(Option("Stop recording “${running.title}”") { vm.recorder.stop() })
            } else {
                if (current != null) {
                    add(Option("Record this programme, until ${Formats.time(current.endUtc)}") {
                        vm.record(channel, current.title, current.endUtc, problem)
                    })
                }
                add(Option("Record until I stop it") {
                    vm.record(channel, current?.title ?: channel.name, nowSec + Recorder.OPEN_ENDED_SEC, problem)
                })
            }
            add(Option("Close") {})
        }
        dialogs.show(Choices(current?.title ?: channel.name, { channel.name }, options))
    }

    LaunchedEffect(listOpen) { if (!listOpen) runCatching { focus.requestFocus() } }
    // The banner appears on every channel change and whenever OK asks for it.
    LaunchedEffect(shown?.streamId, bannerNudge) {
        if (shown != null) {
            bannerVisible = true
            delay(BANNER_MS)
            bannerVisible = false
        }
    }
    LaunchedEffect(nowPlaying, transportNudge) {
        if (!live) {
            transportVisible = true
            delay(BANNER_MS)
            transportVisible = false
        }
    }

    fun onKey(event: KeyEvent): Boolean {
        val code = event.keyCode
        val down = event.action == KeyEvent.ACTION_DOWN
        val first = down && event.repeatCount == 0
        val isOk = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER ||
            code == KeyEvent.KEYCODE_NUMPAD_ENTER

        // After a long OK opened something, the rest of that press belongs to nobody.
        if (isOk && keys.swallowOk) {
            if (!down) keys.swallowOk = false
            return true
        }
        if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE && down && event.repeatCount == 1) {
            keys.longPlay = true
            vm.toggleDebug()
            return true
        }

        if (listOpen) {
            return when (code) {
                KeyEvent.KEYCODE_BACK -> {
                    if (!down) listOpen = false
                    true
                }
                // A fresh press only: the release of the press that opened the list must not close it.
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (first) listOpen = false
                    true
                }
                else -> false
            }
        }

        if (code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_GUIDE) {
            if (!down) onOpenHome()
            return true
        }

        // Rewinding or fast forwarding, on live TV and video alike. Each press is one speed step,
        // so a held key counts once.
        val scanning = vm.engine.scanSpeed.value != 0
        if (code == KeyEvent.KEYCODE_MEDIA_REWIND || code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) {
            if (first) {
                vm.engine.scan(if (code == KeyEvent.KEYCODE_MEDIA_REWIND) -1 else 1)
                transportNudge++
                shiftNudge++
            }
            return true
        }
        if (scanning) {
            val play = isOk || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            if (play || code == KeyEvent.KEYCODE_BACK) {
                // Act on the press and swallow its release, which would otherwise pause or leave.
                if (first) {
                    vm.engine.endScan(play)
                    keys.endedScan = true
                    transportNudge++
                    shiftNudge++
                }
                return true
            }
        } else if (keys.endedScan) {
            // The rest of the press that ended a search belongs to nobody.
            if (!first && (isOk || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || code == KeyEvent.KEYCODE_BACK)) {
                if (!down) {
                    keys.endedScan = false
                    keys.longPlay = false
                }
                return true
            }
            keys.endedScan = false
        }

        if (!live) {
            when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT -> if (down) { vm.engine.seekBy(-VIDEO_SKIP_MS); transportNudge++ }
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) { vm.engine.seekBy(VIDEO_SKIP_MS); transportNudge++ }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (!down) {
                    if (!keys.longPlay) { vm.engine.togglePause(); transportNudge++ }
                    keys.longPlay = false
                }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> if (first) transportNudge++
                KeyEvent.KEYCODE_BACK -> if (!down) {
                    playback.returnToLive()
                    onOpenHome()
                }
                else -> if (isOk) {
                    if (first) { vm.engine.togglePause(); transportNudge++ }
                } else return false
            }
            return true
        }

        when (code) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP ->
                if (down) playback.zap(+1, held = event.repeatCount > 0)
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN ->
                if (down) playback.zap(-1, held = event.repeatCount > 0)
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> if (first) listOpen = true
            KeyEvent.KEYCODE_BACK -> if (!down) {
                // Paused or rewound: Back means "take me back to live".
                if (vm.engine.isTimeshifted) {
                    vm.engine.goLive()
                    shiftNudge++
                    return true
                }
                val now = event.eventTime
                val again = now - keys.lastBackAt < DOUBLE_BACK_MS
                keys.lastBackAt = now
                // From the banner, or pressed twice quickly, Back leaves for the guide.
                if (bannerVisible || again || !playback.previous()) onOpenHome()
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (!down) {
                if (!keys.longPlay) {
                    vm.engine.togglePause()
                    shiftNudge++
                }
                keys.longPlay = false
            }
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> if (first) vm.onDigit(code - KeyEvent.KEYCODE_0)
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 ->
                if (first) vm.onDigit(code - KeyEvent.KEYCODE_NUMPAD_0)
            else -> if (isOk) {
                if (down && event.repeatCount == 1) {
                    keys.swallowOk = true
                    onOpenHome()
                } else if (!down) {
                    if (!vm.commitDigits()) {
                        // OK shows the banner; OK again while it is up opens the options.
                        if (bannerVisible) {
                            bannerVisible = false
                            showOptions()
                        } else bannerNudge++
                    }
                }
            } else return false
        }
        return true
    }

    Box(
        Modifier.fillMaxSize().focusRequester(focus).focusable().onPreviewKeyEvent { onKey(it.nativeKeyEvent) },
    ) {
        if (!listOpen) StatusOverlay(state, title = shown?.name, live = live)

        AnimatedVisibility(
            visible = live && bannerVisible && shown != null && !listOpen && !shiftBarVisible,
            enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) { shown?.let { InfoBanner(it, nowNext, hint = "OK again to record") } }

        recording?.let { RecordingBadge(it.title, Modifier.align(Alignment.TopStart)) }

        AnimatedVisibility(
            visible = !live && (transportVisible || scan != 0),
            enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) { nowPlaying?.let { TransportBar(it, vm.engine) } }

        if (live && !listOpen) {
            LiveShiftOverlay(vm.engine, shiftNudge, shown?.name, onBarVisible = { shiftBarVisible = it })
        }

        if (digits.isNotEmpty() || notice != null) {
            DigitEntry(digits.ifEmpty { notice.orEmpty() }, Modifier.align(Alignment.TopEnd))
        }

        AnimatedVisibility(
            visible = listOpen,
            enter = slideInHorizontally { -it } + fadeIn(),
            exit = slideOutHorizontally { -it } + fadeOut(),
        ) {
            ChannelListOverlay(vm, onPick = { channel ->
                playback.tune(channel)
                listOpen = false
            })
        }

        if (debug) DebugOverlay(vm, Modifier.align(Alignment.TopStart))
    }
}

/** Key state that must not trigger recomposition. */
private class KeyMemory {
    var swallowOk = false
    var longPlay = false
    var endedScan = false
    var lastBackAt = 0L
}

private const val BANNER_MS = 4_500L
private const val DOUBLE_BACK_MS = 2_500L
private const val VIDEO_SKIP_MS = 10_000L
