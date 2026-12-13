package dev.iptiv.ui.guide

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.toBitmap

/**
 * Channel logos as bitmaps for the guide Canvas. Loading goes through Coil, so the
 * shared memory and disk caches apply; this only keeps the decoded bitmaps the grid
 * is drawing. Main thread only.
 */
class LogoCache(private val context: Context, private val widthPx: Int, private val heightPx: Int) {
    /** Bumped whenever a logo arrives, so the Canvas redraws. */
    var version by mutableIntStateOf(0)
        private set

    private val bitmaps = LruCache<String, Bitmap>(240)
    private val inFlight = HashSet<String>()
    private val failed = HashSet<String>()

    fun get(url: String): Bitmap? = bitmaps.get(url)

    fun request(url: String) {
        if (bitmaps.get(url) != null || url in failed || !inFlight.add(url)) return
        val request = ImageRequest.Builder(context)
            .data(url)
            .size(widthPx, heightPx)
            .target(
                onError = {
                    inFlight.remove(url)
                    failed.add(url)
                },
                onSuccess = { image ->
                    inFlight.remove(url)
                    bitmaps.put(url, image.toBitmap())
                    version++
                },
            )
            .build()
        SingletonImageLoader.get(context).enqueue(request)
    }
}
