package dev.iptiv.player.timeshift

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class LiveBufferTest {
    private val dir: File = Files.createTempDirectory("timeshift").toFile().resolve("buffer")
    private val clock = AtomicLong(1_000_000)
    private val feed = Feed()
    private var buffer: LiveBuffer? = null

    @After fun tearDown() {
        buffer?.close()
        // The download thread deletes the buffer's folder as it winds down; let it finish first.
        if (buffer != null) waitUntil("the buffer to tidy up") { !dir.exists() }
        dir.parentFile?.deleteRecursively()
    }

    private fun start(maxBytes: Long = 1_000, segmentBytes: Long = 100): LiveBuffer =
        LiveBuffer(dir, maxBytes, feed, segmentBytes, minFreeBytes = 0, clock = clock::get).also {
            buffer = it
            it.start()
        }

    /** Sends [count] bytes, numbered on from the last, one second after the previous lot. */
    private fun send(count: Int) {
        clock.addAndGet(1_000)
        feed.send(ByteArray(count) { (feed.sent + it).toByte() })
        // Arrival times come from the clock, so each lot must land before the clock moves again.
        waitUntil("the data to land") { buffer!!.size == feed.sent.toLong() }
    }

    private fun LiveBuffer.Reader.readFully(count: Int): ByteArray {
        val out = ByteArray(count)
        var done = 0
        while (done < count) done += read(out, done, count - done).also { check(it >= 0) }
        return out
    }

    private fun expected(from: Int, count: Int) = ByteArray(count) { (from + it).toByte() }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "timed out waiting for $what" }
            Thread.sleep(5)
        }
    }

    @Test fun `a reader gets the bytes in order across segment files`() {
        val live = start()
        val reader = live.reader(0)
        send(250)
        assertArrayEquals(expected(0, 250), reader.readFully(250))
        assertTrue(File(dir, "0.ts").exists() && File(dir, "2.ts").exists())
    }

    @Test fun `a reader at the end waits for more`() {
        val live = start()
        val reader = live.reader(0)
        send(10)
        reader.readFully(10)
        val got = LinkedBlockingQueue<ByteArray>()
        Thread { got.put(reader.readFully(5)) }.start()
        assertEquals("nothing yet", null, got.poll(150, TimeUnit.MILLISECONDS))
        send(5)
        assertArrayEquals(expected(10, 5), got.poll(5, TimeUnit.SECONDS))
    }

    @Test fun `reading can start in the past`() {
        val live = start()
        send(100)
        send(100)
        send(100)
        val secondLot = live.offsetAt(clock.get() - 1_000)
        assertEquals(100L, secondLot)
        assertEquals(clock.get() - 1_000, live.timeAt(secondLot))
        assertArrayEquals(expected(100, 50), live.reader(secondLot).readFully(50))
        assertEquals(clock.get(), live.liveMs())
        assertEquals(clock.get() - 2_000, live.oldestMs())
    }

    @Test fun `old segments are deleted at the size limit and reading them fails`() {
        val live = start(maxBytes = 300)
        repeat(8) { send(100) }
        waitUntil("pruning") { !File(dir, "3.ts").exists() && File(dir, "7.ts").exists() }
        assertFalse(File(dir, "0.ts").exists())
        assertTrue("the limit holds", dir.listFiles()!!.sumOf { it.length() } <= 400)
        assertThrows(LiveBuffer.Overrun::class.java) { live.reader(0).read(ByteArray(10), 0, 10) }
        // A time from before what is kept lands on the oldest data still there.
        val oldest = live.offsetAt(0)
        assertTrue(oldest >= 400)
        assertArrayEquals(expected(oldest.toInt(), 20), live.reader(oldest).readFully(20))
    }

    @Test fun `a dropped connection is reopened and the buffer carries on`() {
        val live = start()
        send(50)
        feed.drop()
        waitUntil("reconnect") { feed.opens >= 2 }
        send(50)
        assertArrayEquals(expected(0, 100), live.reader(0).readFully(100))
    }

    @Test fun `a refusal is reported in words`() {
        feed.refuseWith = "The provider refused the stream (HTTP 403)"
        val live = start()
        waitUntil("the error") { live.lastError != null }
        assertEquals("The provider refused the stream (HTTP 403)", live.lastError)
        assertFalse(live.hasData)
    }

    @Test fun `closing ends readers and removes the files`() {
        val live = start()
        send(150)
        val reader = live.reader(0)
        reader.readFully(150)
        live.close()
        assertEquals(-1, reader.read(ByteArray(10), 0, 10))
        waitUntil("files deleted") { !dir.exists() }
    }

    /** A stream the test feeds by hand. */
    private class Feed : LiveBuffer.Source {
        private val END = ByteArray(0)
        private val queue = LinkedBlockingQueue<ByteArray>()
        @Volatile var opens = 0
        @Volatile var sent = 0
        @Volatile var refuseWith: String? = null

        fun send(bytes: ByteArray) {
            queue.put(bytes)
            sent += bytes.size
        }

        fun drop() = queue.put(END)

        override fun cancel() = drop()

        override fun open(): InputStream {
            opens++
            refuseWith?.let { throw LiveBuffer.SourceException(it) }
            return object : InputStream() {
                private var current = ByteArray(0)
                private var at = 0
                override fun read(): Int = throw UnsupportedOperationException()
                override fun read(target: ByteArray, offset: Int, length: Int): Int {
                    if (at == current.size) {
                        current = queue.take()
                        at = 0
                        if (current === END) throw IOException("dropped")
                    }
                    val count = minOf(length, current.size - at)
                    System.arraycopy(current, at, target, offset, count)
                    at += count
                    return count
                }
            }
        }
    }

    private class Ended(val bytes: Long, val problem: String?)

    private fun copyFile() = File(dir.parentFile, "copy.ts")

    @Test fun `a copy starts on a packet boundary and holds what arrived after it began`() {
        val live = start(maxBytes = 10_000, segmentBytes = 1_000)
        send(100)
        val ended = LinkedBlockingQueue<Ended>()
        assertTrue(live.copyTo(copyFile(), 10_000, 0) { bytes, problem -> ended.add(Ended(bytes, problem)) })
        send(300)
        live.stopCopy()
        val end = ended.poll(5, TimeUnit.SECONDS)!!
        // 100 bytes had gone by; the next 188-byte packet starts at byte 188.
        assertEquals(212L, end.bytes)
        assertEquals(null, end.problem)
        assertArrayEquals(expected(188, 212), copyFile().readBytes())
        // The buffer itself carries on.
        send(50)
        assertEquals(450L, live.size)
        assertEquals(0L, live.copiedBytes)
    }

    @Test fun `a copy stops at its size limit and says why`() {
        val live = start(maxBytes = 10_000, segmentBytes = 1_000)
        val ended = LinkedBlockingQueue<Ended>()
        live.copyTo(copyFile(), 120, 0) { bytes, problem -> ended.add(Ended(bytes, problem)) }
        send(500)
        val end = ended.poll(5, TimeUnit.SECONDS)!!
        assertEquals(120L, end.bytes)
        assertEquals("The recordings storage limit was reached", end.problem)
        assertEquals(120L, copyFile().length())
    }

    @Test fun `closing the buffer finishes the copy`() {
        val live = start(maxBytes = 10_000, segmentBytes = 1_000)
        val ended = LinkedBlockingQueue<Ended>()
        live.copyTo(copyFile(), 10_000, 0) { bytes, problem -> ended.add(Ended(bytes, problem)) }
        send(400)
        live.close()
        val end = ended.poll(5, TimeUnit.SECONDS)!!
        assertEquals(400L, end.bytes)
        assertEquals(null, end.problem)
        assertEquals(400L, copyFile().length())
    }
}
