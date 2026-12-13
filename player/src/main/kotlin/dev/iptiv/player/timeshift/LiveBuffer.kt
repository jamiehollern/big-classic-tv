package dev.iptiv.player.timeshift

import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.RandomAccessFile

/**
 * The live stream, saved to disk as it arrives so the picture can be paused and
 * rewound. One thread owns the provider connection and appends to a chain of segment
 * files; the player reads the same files, waiting at the end for more. The oldest
 * segments are deleted once [maxBytes] is used or the disk is nearly full.
 *
 * Positions are byte offsets counted from the first byte received. Times are wall-clock
 * milliseconds of when a byte arrived, which is what "20 seconds ago" means on live TV.
 */
class LiveBuffer(
    private val dir: File,
    private val maxBytes: Long,
    private val source: Source,
    private val segmentBytes: Long = SEGMENT_BYTES,
    private val minFreeBytes: Long = MIN_FREE_BYTES,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Where the bytes come from. [open] blocks; [cancel] makes a blocked read fail, from any thread. */
    interface Source {
        @Throws(IOException::class) fun open(): InputStream
        fun cancel()
    }

    /** A failure with a message fit for the screen. Never carries a URL. */
    class SourceException(message: String) : IOException(message)

    /** The position asked for has been deleted to make room. */
    class Overrun : IOException("That part of the live buffer is gone")

    private class Mark(val offset: Long, val timeMs: Long)

    private val lock = Object()
    private val marks = ArrayList<Mark>()
    private var written = 0L
    private var oldest = 0L
    private var closed = false
    private var lastDataAt = clock()
    private var out: FileOutputStream? = null
    private val thread = Thread(::pump, "live-buffer")

    /** Why the stream is not arriving, when it is not. */
    @Volatile var lastError: String? = null
        private set

    fun start() {
        dir.mkdirs()
        thread.start()
    }

    /** Stops the download and deletes the files. */
    fun close() {
        synchronized(lock) {
            closed = true
            lock.notifyAll()
        }
        source.cancel()
        thread.interrupt()
    }

    /** Drops the provider connection; the download thread opens a new one and carries on appending. */
    fun reconnect() = source.cancel()

    /** Bytes received so far. */
    val size: Long get() = synchronized(lock) { written }

    val hasData: Boolean get() = size > 0

    /** Milliseconds since the last byte arrived. */
    fun stalledMs(): Long = synchronized(lock) { clock() - lastDataAt }

    /** Arrival time of the newest data. */
    fun liveMs(): Long = synchronized(lock) { marks.lastOrNull()?.timeMs ?: clock() }

    /** Arrival time of the oldest data still on disk. */
    fun oldestMs(): Long = synchronized(lock) { marks.firstOrNull()?.timeMs ?: clock() }

    /** Where to start reading to see what arrived at [timeMs], kept inside what is still on disk. */
    fun offsetAt(timeMs: Long): Long = synchronized(lock) {
        var lo = 0
        var hi = marks.size - 1
        var found = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (marks[mid].timeMs <= timeMs) {
                found = mid
                lo = mid + 1
            } else hi = mid - 1
        }
        marks.getOrNull(found)?.offset ?: oldest
    }

    /** When the byte at [offset] arrived. */
    fun timeAt(offset: Long): Long = synchronized(lock) {
        var lo = 0
        var hi = marks.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (marks[mid].offset <= offset) {
                found = mid
                lo = mid + 1
            } else hi = mid - 1
        }
        marks.getOrNull(found)?.timeMs ?: marks.firstOrNull()?.timeMs ?: clock()
    }

    fun reader(position: Long): Reader = Reader(position)

    /** Reads forward from a position, waiting for the download when it reaches the end. */
    inner class Reader internal constructor(private var position: Long) {
        private var file: RandomAccessFile? = null
        private var fileSegment = -1L

        /** Blocks until there is something to read. Returns -1 once the buffer is closed. */
        @Throws(IOException::class)
        fun read(target: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            val available: Long
            synchronized(lock) {
                while (true) {
                    if (closed) return -1
                    if (position < oldest) throw Overrun()
                    if (position < written) break
                    try {
                        lock.wait(WAIT_MS)
                    } catch (e: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw InterruptedIOException()
                    }
                }
                available = written - position
            }
            val segment = position / segmentBytes
            val inSegment = position % segmentBytes
            if (segment != fileSegment) {
                file?.close()
                file = try {
                    RandomAccessFile(segmentFile(segment), "r")
                } catch (e: FileNotFoundException) {
                    throw Overrun()
                }
                fileSegment = segment
            }
            val wanted = minOf(length.toLong(), available, segmentBytes - inSegment).toInt()
            val input = file!!
            input.seek(inSegment)
            val read = input.read(target, offset, wanted)
            if (read > 0) position += read
            return read.coerceAtLeast(0)
        }

        fun close() {
            file?.close()
            file = null
            fileSegment = -1
        }
    }

    private fun segmentFile(index: Long) = File(dir, "$index.ts")

    private fun isClosed(): Boolean = synchronized(lock) { closed }

    private fun pump() {
        val chunk = ByteArray(CHUNK_BYTES)
        var backoff = FIRST_BACKOFF_MS
        try {
            while (!isClosed()) {
                try {
                    source.open().use { input ->
                        while (true) {
                            val read = input.read(chunk)
                            if (read < 0) break
                            if (read > 0) {
                                append(chunk, read)
                                backoff = FIRST_BACKOFF_MS
                                lastError = null
                            }
                        }
                    }
                    lastError = "The stream stopped"
                } catch (e: SourceException) {
                    lastError = e.message
                } catch (e: Exception) {
                    // Deliberately not the exception's own message: it can hold the stream URL.
                    lastError = "Can't reach the provider"
                }
                if (isClosed()) break
                try {
                    Thread.sleep(backoff)
                } catch (e: InterruptedException) {
                    // close() interrupts; the loop condition decides.
                }
                backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
            }
        } finally {
            runCatching { out?.close() }
            dir.deleteRecursively()
        }
    }

    private fun append(chunk: ByteArray, length: Int) {
        var done = 0
        while (done < length) {
            val position = synchronized(lock) { written }
            val inSegment = position % segmentBytes
            val stream = out ?: FileOutputStream(segmentFile(position / segmentBytes)).also { out = it }
            val count = minOf((length - done).toLong(), segmentBytes - inSegment).toInt()
            stream.write(chunk, done, count)
            done += count
            val now = clock()
            val full: Boolean
            synchronized(lock) {
                if (marks.isEmpty() || now - marks.last().timeMs >= MARK_EVERY_MS) marks += Mark(written, now)
                written += count
                lastDataAt = now
                full = written % segmentBytes == 0L
                lock.notifyAll()
            }
            if (full) {
                stream.close()
                out = null
                prune()
            }
        }
    }

    /** Deletes the oldest segments while over the size limit or short of disk, always keeping the newest two. */
    private fun prune() {
        while (true) {
            val index: Long
            synchronized(lock) {
                val keepFrom = written - 2 * segmentBytes
                val tooBig = written - oldest > maxBytes
                val diskFull = dir.usableSpace < minFreeBytes
                if (oldest >= keepFrom || !(tooBig || diskFull)) return
                index = oldest / segmentBytes
                oldest += segmentBytes
                val firstKept = marks.indexOfFirst { it.offset >= oldest }
                if (firstKept > 0) marks.subList(0, firstKept).clear() else if (firstKept < 0) marks.clear()
            }
            segmentFile(index).delete()
        }
    }

    companion object {
        /** A whole number of 188-byte transport packets, about 16 MB. */
        const val SEGMENT_BYTES = 188L * 87_152
        const val MIN_FREE_BYTES = 400L * 1024 * 1024
        private const val CHUNK_BYTES = 64 * 1024
        private const val MARK_EVERY_MS = 250L
        private const val WAIT_MS = 500L
        private const val FIRST_BACKOFF_MS = 250L
        private const val MAX_BACKOFF_MS = 4_000L
    }
}
