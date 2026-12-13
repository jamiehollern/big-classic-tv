package dev.iptiv.ui.player

import androidx.compose.foundation.background
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.iptiv.data.db.ChannelEntity
import dev.iptiv.data.db.ProgrammeRow
import dev.iptiv.playback.NowPlaying
import dev.iptiv.player.PlaybackState
import dev.iptiv.player.PlayerEngine
import dev.iptiv.ui.common.ChannelLogo
import dev.iptiv.ui.common.FocusPlate
import dev.iptiv.ui.common.Formats
import dev.iptiv.ui.common.ProgressLine
import dev.iptiv.ui.theme.IptivBrushes
import dev.iptiv.ui.theme.IptivColors
import dev.iptiv.ui.common.Badge
import dev.iptiv.ui.common.Dot
import androidx.compose.foundation.layout.widthIn
import kotlinx.coroutines.delay

/** Channel number as shown everywhere: provider order, starting at 1. */
val ChannelEntity.number: Int get() = sortIndex + 1

@Composable
fun InfoBanner(channel: ChannelEntity, nowNext: List<ProgrammeRow>, modifier: Modifier = Modifier, hint: String? = null) {
    val nowSec = System.currentTimeMillis() / 1000
    val current = nowNext.firstOrNull { it.startUtc <= nowSec && it.endUtc > nowSec }
    val next = nowNext.firstOrNull { it.startUtc > nowSec }
    Box(
        modifier.fillMaxWidth()
            .background(IptivBrushes.Scrim)
            .padding(start = 56.dp, end = 56.dp, top = 72.dp, bottom = 40.dp),
    ) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ChannelLogo(channel.logo, Modifier.size(width = 132.dp, height = 84.dp))
                Text("${channel.number}", color = IptivColors.Accent, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    channel.name, color = IptivColors.TextDim, style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    current?.title ?: "No programme information",
                    color = if (current != null) IptivColors.Text else IptivColors.TextFaint,
                    style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (current != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text(Formats.time(current.startUtc), color = IptivColors.TextDim, style = MaterialTheme.typography.bodyMedium)
                        ProgressLine(
                            (nowSec - current.startUtc).toFloat() / (current.endUtc - current.startUtc).coerceAtLeast(1),
                            Modifier.width(360.dp),
                        )
                        Text(Formats.time(current.endUtc), color = IptivColors.TextDim, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (next != null) {
                    Text(
                        "Next  ${Formats.time(next.startUtc)}  ${next.title}",
                        color = IptivColors.TextDim, style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Clock()
                if (hint != null) Text(hint, color = IptivColors.TextFaint, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

/** Always on screen while a recording is being made, so it is never a surprise. */
@Composable
fun RecordingBadge(title: String?, modifier: Modifier = Modifier) {
    Row(
        modifier.padding(start = 40.dp, top = 28.dp)
            .background(Color(0xB305040F), RoundedCornerShape(50))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Dot(IptivColors.Rec)
        Text("REC", color = IptivColors.Text, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black)
        if (title != null) {
            Text(
                title, Modifier.widthIn(max = 260.dp), color = IptivColors.TextDim,
                style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun Clock(modifier: Modifier = Modifier) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(10_000)
            now = System.currentTimeMillis() / 1000
        }
    }
    Text(Formats.time(now), modifier, color = IptivColors.Text, style = MaterialTheme.typography.headlineSmall)
}

/** Controls for a movie, episode or catch-up programme. */
@Composable
fun TransportBar(playing: NowPlaying, engine: PlayerEngine, modifier: Modifier = Modifier) {
    var position by remember { mutableLongStateOf(engine.shownPositionMs()) }
    var duration by remember { mutableLongStateOf(engine.durationMs()) }
    var paused by remember { mutableStateOf(engine.isPaused) }
    val scan by engine.scanSpeed.collectAsStateWithLifecycle()
    LaunchedEffect(scan != 0) {
        while (true) {
            position = engine.shownPositionMs()
            duration = engine.durationMs()
            paused = engine.isPaused
            delay(if (scan != 0) SCAN_REDRAW_MS else 250)
        }
    }
    val (title, subtitle) = when (playing) {
        is NowPlaying.Video -> playing.title to playing.subtitle
        is NowPlaying.Catchup -> playing.title to
            "${playing.channel.name} · ${Formats.day(playing.startUtc)} ${Formats.range(playing.startUtc, playing.endUtc)}"
        is NowPlaying.Live -> playing.channel.name to null
    }
    Column(
        modifier.fillMaxWidth()
            .background(IptivBrushes.Scrim)
            .padding(start = 56.dp, end = 56.dp, top = 72.dp, bottom = 40.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            title, color = IptivColors.Text, style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (subtitle != null) {
            Text(subtitle, color = IptivColors.TextDim, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            when {
                scan != 0 -> Badge(scanLabel(scan), IptivColors.Accent)
                paused -> Badge("PAUSED", IptivColors.Cool)
                else -> Badge("PLAYING", IptivColors.Hot)
            }
            Text(Formats.duration(position), color = IptivColors.Text, style = MaterialTheme.typography.bodyMedium)
            ProgressLine(if (duration > 0) position.toFloat() / duration else 0f, Modifier.weight(1f))
            Text(
                if (duration > 0) "-${Formats.duration((duration - position).coerceAtLeast(0))}" else "--:--",
                color = IptivColors.TextDim, style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (scan != 0) Text(SCAN_HINT, color = IptivColors.TextFaint, style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * Paused or rewound live TV. The full bar shows while paused and for a few seconds after
 * a key; in between, a small label keeps saying how far behind live the picture is.
 *
 * @param nudge changes whenever a pause or seek key is pressed.
 */
@Composable
fun BoxScope.LiveShiftOverlay(engine: PlayerEngine, nudge: Int, channelName: String?, onBarVisible: (Boolean) -> Unit) {
    var timeline by remember { mutableStateOf(engine.liveTimeline()) }
    var recent by remember { mutableStateOf(false) }
    val scan by engine.scanSpeed.collectAsStateWithLifecycle()
    LaunchedEffect(scan != 0) {
        while (true) {
            timeline = engine.liveTimeline()
            delay(if (scan != 0) SCAN_REDRAW_MS else 500)
        }
    }
    LaunchedEffect(nudge) {
        if (nudge == 0) return@LaunchedEffect
        timeline = engine.liveTimeline()
        recent = true
        delay(4_500)
        recent = false
    }
    val line = timeline
    val shifted = line != null && (line.paused || engine.isTimeshifted)
    val bar = line != null && (line.paused || recent)
    LaunchedEffect(bar) { onBarVisible(bar) }
    if (line == null) return

    AnimatedVisibility(bar, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
        Column(
            Modifier.fillMaxWidth().background(IptivBrushes.Scrim)
                .padding(start = 56.dp, end = 56.dp, top = 72.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                channelName.orEmpty(), color = IptivColors.Text, style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                when {
                    scan != 0 -> Badge(scanLabel(scan), IptivColors.Accent)
                    line.paused -> Badge("PAUSED", IptivColors.Cool)
                    shifted -> Badge("${Formats.duration(line.behindMs)} BEHIND", IptivColors.Accent)
                    else -> Badge("LIVE", IptivColors.Hot)
                }
                // Where the picture is: the time it was broadcast, and how far behind live that is.
                Text(
                    if (shifted) "${Formats.timeMs(line.playMs)}  ·  -${Formats.duration(line.behindMs)}" else Formats.timeMs(line.playMs),
                    color = IptivColors.Text, style = MaterialTheme.typography.bodyMedium,
                )
                Text(Formats.time(line.startMs / 1000), color = IptivColors.TextDim, style = MaterialTheme.typography.bodyMedium)
                val span = (line.liveMs - line.startMs).coerceAtLeast(1)
                ProgressLine((line.playMs - line.startMs).toFloat() / span, Modifier.weight(1f))
                Text("Live ${Formats.time(line.liveMs / 1000)}", color = IptivColors.TextDim, style = MaterialTheme.typography.bodyMedium)
            }
            Text(
                if (scan != 0) SCAN_HINT
                else if (shifted) "Play/Pause  ·  Rewind  ·  Fast forward  ·  Back for live"
                else "Play/Pause to pause  ·  Rewind to go back",
                color = IptivColors.TextFaint, style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
    if (shifted && !bar) {
        Badge(
            "${Formats.duration(line.behindMs)} BEHIND LIVE", IptivColors.Accent,
            Modifier.align(Alignment.TopEnd).padding(40.dp),
        )
    }
}

/** "REWIND 4×" or "FORWARD 2×". [speed] is negative for rewind. */
private fun scanLabel(speed: Int) = "${if (speed < 0) "REWIND" else "FORWARD"} ${kotlin.math.abs(speed)}×"

private const val SCAN_HINT = "Rewind or Fast forward again to change speed  ·  Play or OK to watch from here  ·  Back to cancel"
/** How often the position is redrawn while it is moving on its own. */
private const val SCAN_REDRAW_MS = 50L

@Composable
fun DigitEntry(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier.padding(48.dp).background(Color(0xD9000000), RoundedCornerShape(12.dp))
            .padding(horizontal = 28.dp, vertical = 14.dp),
    ) {
        Text(text, color = IptivColors.Text, fontSize = 44.sp, fontWeight = FontWeight.Bold)
    }
}

/** Never a silent black screen: loading, retrying and failure all say so. */
@Composable
fun StatusOverlay(state: PlaybackState, title: String?, live: Boolean) {
    // A brief Loading is the normal zap; only say something if it drags on.
    var slow by remember(state) { mutableStateOf(false) }
    LaunchedEffect(state) {
        if (state == PlaybackState.Loading || state == PlaybackState.Buffering) {
            delay(1_200)
            slow = true
        }
    }
    val (headline, detail, bad) = when (state) {
        PlaybackState.Loading -> if (slow) Triple("Starting…", title, false) else return
        PlaybackState.Buffering -> if (slow) Triple("Buffering…", title, false) else return
        is PlaybackState.Retrying -> Triple("Reconnecting…", state.reason, false)
        is PlaybackState.Failed -> Triple(
            if (live) "Can't play this channel" else "Can't play this",
            if (live) "${state.reason}. Still trying; press Up or Down for another channel."
            else "${state.reason}. Still trying; press Back to return.",
            true,
        )
        PlaybackState.Ended -> Triple("Finished", "Press Back to return", false)
        else -> return
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.background(Color(0xD9000000), RoundedCornerShape(14.dp)).padding(horizontal = 36.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                headline, color = if (bad) IptivColors.Bad else IptivColors.Text,
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold,
            )
            if (!detail.isNullOrEmpty()) {
                Text(detail, color = IptivColors.TextDim, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** Left/Right overlay: the current lineup with what is on now, focused on the current channel. */
@Composable
fun ChannelListOverlay(vm: PlayerViewModel, onPick: (ChannelEntity) -> Unit) {
    val channels by vm.playback.channels.collectAsStateWithLifecycle()
    val current = vm.playback.shownChannel.collectAsStateWithLifecycle().value?.streamId
    val start = remember { channels.indexOfFirst { it.streamId == current }.coerceAtLeast(0) }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (start - 3).coerceAtLeast(0))
    val focus = remember { FocusRequester() }
    var onNow by remember { mutableStateOf<Map<Long, String>>(emptyMap()) }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    LaunchedEffect(channels) { onNow = vm.onNow(channels) }

    Box(
        Modifier.fillMaxHeight().width(560.dp)
            .background(Brush.horizontalGradient(listOf(Color(0xF20B0A22), Color(0xE60B0A22), Color.Transparent)))
            .padding(start = 40.dp, top = 32.dp, bottom = 32.dp, end = 72.dp),
    ) {
        LazyColumn(state = listState, contentPadding = PaddingValues(vertical = 8.dp)) {
            itemsIndexed(channels, key = { _, c -> c.streamId }) { index, channel ->
                ChannelRow(
                    channel, onNow[channel.streamId], selected = channel.streamId == current,
                    onClick = { onPick(channel) },
                    modifier = if (index == start) Modifier.focusRequester(focus) else Modifier,
                )
            }
        }
    }
}

@Composable
fun ChannelRow(
    channel: ChannelEntity,
    nowTitle: String?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
) {
    FocusPlate(onClick = onClick, onLongClick = onLongClick, selected = selected, modifier = modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("${channel.number}", Modifier.width(52.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
            ChannelLogo(channel.logo, Modifier.size(width = 60.dp, height = 40.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    channel.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (nowTitle != null) {
                    Text(nowTitle, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** Zap time, buffer and decoder at a glance. Toggle with a long press of Play/Pause. */
@Composable
fun DebugOverlay(vm: PlayerViewModel, modifier: Modifier = Modifier) {
    val stats by vm.engine.stats.collectAsStateWithLifecycle()
    val state by vm.engine.state.collectAsStateWithLifecycle()
    val connections by vm.playback.maxConnections.collectAsStateWithLifecycle()
    var buffered by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            buffered = vm.engine.bufferedMs()
            delay(500)
        }
    }
    val lines = listOf(
        "zap      ${stats.zapMs?.let { "$it ms" } ?: "…"}",
        "state    ${state::class.simpleName}",
        "buffer   $buffered ms",
        "video    ${stats.width}x${stats.height} ${"%.0f".format(stats.frameRate)}fps ${stats.videoCodec.orEmpty().substringAfter('/')}",
        "audio    ${stats.audioCodec.orEmpty().substringAfter('/')}",
        "decoder  ${stats.videoDecoder ?: "-"}",
        "dropped  ${stats.droppedFrames}   failures ${stats.failures}",
        "conns    $connections allowed · preload ${if (connections > 1) "on" else "off"}",
    )
    Column(
        modifier.padding(24.dp).background(Color(0xCC000000), RoundedCornerShape(8.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        for (line in lines) Text(line, color = Color(0xFF9CFF9C), fontFamily = FontFamily.Monospace, fontSize = 13.sp)
    }
    Spacer(Modifier.height(0.dp))
}
