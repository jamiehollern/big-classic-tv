package dev.iptiv.ui.guide

import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.KeyEvent
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import dev.iptiv.ui.common.Formats
import dev.iptiv.ui.theme.IptivColors
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.math.max
import kotlin.math.min

/** Pixel sizes and paints for the grid, built once per density. */
private class GuideLook(density: Float, fontScale: Float) {
    val rowHeight = 46f * density
    val rulerHeight = 28f * density
    val channelWidth = 190f * density
    val pxPerSecond = 5.2f * density / 60f
    val gap = 2f * density
    val pad = 10f * density
    val radius = 6f * density
    val numberWidth = 36f * density
    val logoWidth = 52f * density
    val logoHeight = 32f * density
    val nowLine = 2f * density

    val background = IptivColors.Background.toArgb()
    val cell = IptivColors.Panel.toArgb()
    val cellNow = IptivColors.PanelRaised.toArgb()
    val cellElapsed = IptivColors.PanelElapsed.toArgb()
    val hot = IptivColors.Hot.toArgb()
    val rec = IptivColors.Rec.toArgb()
    val focus = IptivColors.Focus.toArgb()
    val onFocus = IptivColors.OnFocus.toArgb()
    val text = IptivColors.Text.toArgb()
    val textDim = IptivColors.TextDim.toArgb()
    val textFaint = IptivColors.TextFaint.toArgb()
    val accent = IptivColors.Accent.toArgb()
    val line = IptivColors.Line.toArgb()

    val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }
    val bitmap = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 15f * density * fontScale
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12.5f * density * fontScale }
    val titleBaseline = (title.descent() + title.ascent()) / 2f
    val smallBaseline = (small.descent() + small.ascent()) / 2f
    val ellipsisWidth = title.measureText(ELLIPSIS)
    val smallEllipsisWidth = small.measureText(ELLIPSIS)
    val rect = RectF()
    val timeLabels = HashMap<Long, String>()

    companion object {
        const val ELLIPSIS = "…"
    }
}

/**
 * The EPG grid: one focusable box, one draw pass. Rows and programmes are
 * virtualised by only drawing what intersects the viewport; nothing here is a
 * per-programme composable.
 *
 * @param onActivate OK on the focused cell.
 * @param onLongPress long OK, or Play/Pause, on the focused cell.
 * @param onFocusMoved focus moved to another row, so nearby rows may need loading.
 */
@Composable
fun GuideGrid(
    state: GuideState,
    onActivate: () -> Unit,
    onLongPress: () -> Unit,
    onFocusMoved: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val context = LocalContext.current
    val look = remember(density.density, density.fontScale) { GuideLook(density.density, density.fontScale) }
    val logos = remember(look) {
        LogoCache(context.applicationContext, (look.logoWidth * 2).toInt(), (look.logoHeight * 2).toInt())
    }
    var kick by remember { mutableIntStateOf(0) }
    val keys = remember { OkPress() }

    // Glide the scroll position towards its target, one step per display frame, only while moving.
    LaunchedEffect(kick) {
        var last = -1L
        do {
            val t = withFrameNanos { it }
            val dt = if (last < 0) 0.016f else ((t - last) / 1e9f).coerceIn(0.001f, 0.05f)
            last = t
        } while (state.animate(dt))
    }
    // Ask for the logos of the rows on screen and a few beyond.
    LaunchedEffect(state, look) {
        snapshotFlow { (state.scrollY / look.rowHeight).toInt() to state.channels }
            .distinctUntilChanged()
            .collect { (first, channels) ->
                val visible = (state.viewportHeight / look.rowHeight).toInt() + 1
                for (i in max(0, first - 3)..min(channels.size - 1, first + visible + 6)) {
                    channels[i].logo?.let(logos::request)
                }
            }
    }
    LaunchedEffect(state) {
        snapshotFlow { state.focusRow / 8 }.distinctUntilChanged().collect { onFocusMoved() }
    }

    fun onKey(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        val moved = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> if (down) state.moveRow(1) else return true
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP ->
                // At the top row Up leaves the grid for the tabs.
                if (down) state.moveRow(-1) else return state.focusRow > 0
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) { state.moveTime(1); true } else return true
            KeyEvent.KEYCODE_DPAD_LEFT -> if (down) state.moveTime(-1) else return true
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> if (down) state.moveRow(PAGE) || state.moveRow(1) else return true
            KeyEvent.KEYCODE_MEDIA_REWIND -> if (down) state.moveRow(-PAGE) || state.moveRow(-1) else return true
            // Play/Pause does nothing useful on a grid, so it is the quick way to star a channel.
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (down && event.repeatCount == 0) onLongPress()
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (down) {
                    if (event.repeatCount == 0) keys.armed = true
                    else if (event.repeatCount == 1 && keys.armed) {
                        keys.armed = false
                        onLongPress()
                    }
                } else if (keys.armed) {
                    // Only a press that started here counts; a long OK that opened the guide does not.
                    keys.armed = false
                    onActivate()
                }
                return true
            }
            else -> return false
        }
        if (moved) kick++
        // Not moved on Left or Up means the edge was reached: let focus go to the rail or the tabs.
        return moved || event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
    }

    Box(
        modifier
            .onSizeChanged {
                state.rowHeight = look.rowHeight
                state.viewportHeight = it.height - look.rulerHeight
                state.visibleSeconds = (it.width - look.channelWidth) / look.pxPerSecond
                state.settleScroll(snap = true)
            }
            .onFocusChanged { state.hasFocus = it.isFocused }
            // An empty list has nothing to focus: taking focus would make it vanish from the screen.
            .focusable(enabled = state.channels.isNotEmpty())
            .onKeyEvent { onKey(it.nativeKeyEvent) }
            .drawBehind { drawGuide(state, look, logos) },
    )
}

private class OkPress {
    var armed = false
}

private const val PAGE = 6

private fun DrawScope.drawGuide(state: GuideState, look: GuideLook, logos: LogoCache) {
    // Reading these subscribes the draw pass to data and logo arrivals.
    state.dataVersion
    logos.version
    state.recordings
    val channels = state.channels
    val width = size.width
    val height = size.height
    val left = look.channelWidth
    val top = look.rulerHeight
    val leftTime = state.timeBase + state.leftOffset.toLong()
    val rightTime = leftTime + ((width - left) / look.pxPerSecond).toLong() + 1
    val now = state.now
    val focusRow = state.focusRow
    val anchor = state.anchor
    val focused = state.hasFocus

    fun x(time: Long): Float = left + ((time - state.timeBase) - state.leftOffset) * look.pxPerSecond

    drawIntoCanvas { composeCanvas ->
        val canvas = composeCanvas.nativeCanvas
        val firstRow = (state.scrollY / look.rowHeight).toInt().coerceAtLeast(0)
        val lastRow = min(channels.size - 1, firstRow + (height / look.rowHeight).toInt() + 1)

        canvas.save()
        canvas.clipRect(0f, top, width, height)
        for (r in firstRow..lastRow) {
            val channel = channels[r]
            val y = top + r * look.rowHeight - state.scrollY
            val centre = y + look.rowHeight / 2f
            val isFocusRow = r == focusRow

            // --- channel cell ---
            if (channel.streamId == state.playingId) {
                look.fill.color = look.hot
                canvas.drawRect(0f, y + look.gap, look.gap * 1.5f, y + look.rowHeight - look.gap, look.fill)
            }
            look.small.color = if (isFocusRow) look.text else look.textDim
            look.small.textAlign = Paint.Align.RIGHT
            canvas.drawText((channel.sortIndex + 1).toString(), look.numberWidth, centre - look.smallBaseline, look.small)
            look.small.textAlign = Paint.Align.LEFT
            var nameX = look.numberWidth + look.pad
            val logo = channel.logo?.let(logos::get)
            if (logo != null) {
                val scale = min(look.logoWidth / logo.width, look.logoHeight / logo.height)
                val w = logo.width * scale
                val h = logo.height * scale
                val cx = nameX + look.logoWidth / 2f
                look.rect.set(cx - w / 2f, centre - h / 2f, cx + w / 2f, centre + h / 2f)
                canvas.drawBitmap(logo, null, look.rect, look.bitmap)
            }
            nameX += look.logoWidth + look.pad * 0.8f
            var nameWidth = left - nameX - look.pad * 0.6f
            if (channel.streamId in state.favourites) {
                look.small.color = look.accent
                canvas.drawText("★", left - look.pad * 1.6f, centre - look.smallBaseline, look.small)
                nameWidth -= look.pad * 1.6f
            }
            look.small.color = if (isFocusRow) look.text else look.textDim
            drawLabel(canvas, channel.name, nameX, centre - look.smallBaseline, nameWidth, look.small, look.smallEllipsisWidth)

            // --- programmes ---
            canvas.save()
            canvas.clipRect(left, y, width, y + look.rowHeight)
            val row = state.rowOf(channel)
            val cellTop = y + look.gap
            val cellBottom = y + look.rowHeight - look.gap
            if (row == null || row.size == 0) {
                val plate = isFocusRow
                paintCell(canvas, look, left + look.gap, cellTop, width - look.gap, cellBottom, plate && focused, plate && !focused, false, 0f)
                if (row != null || channel.epgChannelId == null) {
                    look.title.color = if (plate && focused) look.onFocus else look.textFaint
                    canvas.drawText("No programme information", left + look.gap + look.pad, centre - look.titleBaseline, look.title)
                }
            } else {
                val focusIndex = if (isFocusRow) row.indexAt(anchor) else -1
                var i = row.indexAt(leftTime).coerceAtLeast(0)
                while (i < row.size && row.starts[i] < rightTime) {
                    val end = row.ends[i]
                    if (end > leftTime) {
                        val x0 = max(x(row.starts[i]), left) + look.gap
                        val x1 = x(end) - look.gap
                        val isFocus = i == focusIndex
                        val onNow = row.starts[i] <= now && end > now
                        paintCell(canvas, look, x0, cellTop, x1, cellBottom, isFocus && focused, isFocus && !focused, onNow, x(now))
                        look.title.color = when {
                            isFocus && focused -> look.onFocus
                            end <= now -> look.textFaint
                            else -> look.text
                        }
                        // A red dot marks a programme that is being recorded or will be.
                        val marked = x1 - x0 > look.pad * 3f && state.isRecording(channel.streamId, row.starts[i])
                        if (marked) {
                            look.fill.color = look.rec
                            canvas.drawCircle(x1 - look.pad, centre, look.pad * 0.42f, look.fill)
                        }
                        drawLabel(
                            canvas, row.titles[i], x0 + look.pad, centre - look.titleBaseline,
                            x1 - x0 - look.pad * (if (marked) 3.2f else 2f), look.title, look.ellipsisWidth,
                        )
                    }
                    i++
                }
            }
            canvas.restore()
        }
        canvas.restore()

        // --- time ruler ---
        look.small.color = look.textDim
        canvas.drawText(Formats.day(leftTime), look.pad, top / 2f - look.smallBaseline, look.small)
        canvas.save()
        canvas.clipRect(left, 0f, width, top)
        var slot = GuideState.floorTo(leftTime, GuideState.SLOT)
        while (slot < rightTime) {
            val sx = x(slot)
            look.fill.color = look.line
            canvas.drawRect(sx, top * 0.25f, sx + 1f, top * 0.75f, look.fill)
            val label = look.timeLabels.getOrPut(slot) { Formats.time(slot) }
            canvas.drawText(label, sx + look.pad * 0.7f, top / 2f - look.smallBaseline, look.small)
            slot += GuideState.SLOT
        }
        canvas.restore()

        // --- now line ---
        val nowX = x(now)
        if (nowX >= left && nowX <= width) {
            look.fill.color = look.hot
            canvas.drawRect(nowX - look.nowLine / 2f, top * 0.7f, nowX + look.nowLine / 2f, height, look.fill)
            canvas.drawCircle(nowX, top * 0.7f, look.nowLine * 2f, look.fill)
        }
    }
}

private fun paintCell(
    canvas: android.graphics.Canvas, look: GuideLook,
    x0: Float, y0: Float, x1: Float, y1: Float,
    focused: Boolean, outlined: Boolean, onNow: Boolean, nowX: Float,
) {
    if (x1 <= x0) return
    look.fill.color = when {
        focused -> look.focus
        onNow -> look.cellNow
        else -> look.cell
    }
    canvas.drawRoundRect(x0, y0, x1, y1, look.radius, look.radius, look.fill)
    // How far through the programme on air is: the part already shown is brighter.
    if (onNow && !focused && nowX > x0) {
        canvas.save()
        canvas.clipRect(x0, y0, min(nowX, x1), y1)
        look.fill.color = look.cellElapsed
        canvas.drawRoundRect(x0, y0, x1, y1, look.radius, look.radius, look.fill)
        canvas.restore()
    }
    if (outlined) {
        look.stroke.color = look.accent
        val inset = look.stroke.strokeWidth / 2f
        canvas.drawRoundRect(x0 + inset, y0 + inset, x1 - inset, y1 - inset, look.radius, look.radius, look.stroke)
    }
}

/** Single-line text cut to [maxWidth] with an ellipsis. No allocation. */
private fun drawLabel(
    canvas: android.graphics.Canvas, text: String, x: Float, baseline: Float,
    maxWidth: Float, paint: Paint, ellipsisWidth: Float,
) {
    if (maxWidth <= ellipsisWidth * 2f) return
    val fits = paint.breakText(text, 0, text.length, true, maxWidth, null)
    if (fits >= text.length) {
        canvas.drawText(text, x, baseline, paint)
        return
    }
    val kept = paint.breakText(text, 0, text.length, true, maxWidth - ellipsisWidth, null)
    if (kept <= 0) return
    canvas.drawText(text, 0, kept, x, baseline, paint)
    canvas.drawText(GuideLook.ELLIPSIS, x + paint.measureText(text, 0, kept), baseline, paint)
}
