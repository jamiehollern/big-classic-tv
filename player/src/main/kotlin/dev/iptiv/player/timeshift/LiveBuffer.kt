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

    /** A copy of the stream being kept as a recording, written by the download thread. */
    private class Tee(
        val out: FileOutputStream,
        val dir: File,
        val maxBytes: Long,
        val minFreeBytes: Long,
        val onEnd: (bytes: Long, problem: String?) -> Unit,
    ) {
        var bytes = 0L
        var nextSpaceCheck = SPACE_CHECK_BYTES
    }

    private val teeLock = Any()
    private var tee: Tee? = null

    /**
     * Starts copying everything that arrives from now on into [file]. The copy ends when
     * [stopCopy] is called, the buffer closes, [maxBytes] have been written or the disk has
     * less than [minFreeBytes] left. [onEnd] is then called once, on whichever thread ended
     * it, with the size written and the reason if it was not asked for.
     */
    fun copyTo(file: File, maxBytes: Long, minFreeBytes: Long, onEnd: (bytes: Long, problem: String?) -> Unit): Boolean {
        val out = try {
            FileOutputStream(file)
        } catch (e: IOException) {
            return false
        }
        val previous = synchronized(teeLock) {
            tee.also { tee = Tee(out, file.absoluteFile.parentFile ?: dir, maxBytes, minFreeBytes, onEnd) }
        }
        previous?.let { finish(it, null) }
        return true
    }

    fun stopCopy() = endCopy(null)

    /** Bytes written to the copy so far; 0 when there is none. */
    val copiedBytes: Long get() = synchronized(teeLock) { tee?.bytes ?: 0L }

    private fun endCopy(problem: String?) {
        val ended = synchronized(teeLock) { tee.also { tee = null } } ?: return
        finish(ended, problem)
    }

    private fun finish(ended: Tee, problem: String?) {
        runCatching { ended.out.close() }
        ended.onEnd(ended.bytes, problem)
    }

    /** [position] is the stream offset of the first byte of this piece. */
    private fun copy(chunk: ByteArray, offset: Int, count: Int, position: Long) {
        var problem: String? = null
        synchronized(teeLock) {
            val tee = tee ?: return
            // Begin on a transport packet boundary so the file starts cleanly.
            val skip = if (tee.bytes == 0L) ((PACKET_BYTES - position % PACKET_BYTES) % PACKET_BYTES).toInt() else 0
            if (skip >= count) return
            val length = minOf((count - skip).toLong(), tee.maxBytes - tee.bytes).toInt()
            try {
                tee.out.write(chunk, offset + skip, length)
                tee.bytes += length
            } catch (e: IOException) {
                problem = "Storage ran out"
            }
            if (problem == null && tee.bytes >= tee.maxBytes) problem = "The recordings storage limit was reached"
            if (problem == null && tee.bytes >= tee.nextSpaceCheck) {
                tee.nextSpaceCheck = tee.bytes + SPACE_CHECK_BYTES
                if (tee.dir.usableSpace < tee.minFreeBytes) problem = "The device is nearly out of storage"
            }
        }
        problem?.let(::endCopy)
    }

    /** Stops the download and deletes the files. */
    fun close() {
        synchronized(lock) {
            closed = true
            lock.notifyAll()
        }
        source.cancel()
        thread.interrupt()
        // The copy is complete as it stands; don't leave its owner waiting for the thread to wind down.
        endCopy(null)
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
            endCopy(null)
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
            copy(chunk, done, count, position)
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
        private const val PACKET_BYTES = 188L
        private const val SPACE_CHECK_BYTES = 8L * 1024 * 1024
        private const val CHUNK_BYTES = 64 * 1024
        private const val MARK_EVERY_MS = 250L
        private const val WAIT_MS = 500L
        private const val FIRST_BACKOFF_MS = 250L
        private const val MAX_BACKOFF_MS = 4_000L
    }
}
