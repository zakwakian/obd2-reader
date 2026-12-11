package com.obdreader.app.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The Bluetooth Classic and Wi-Fi links, on a fake adapter that answers one command at a time, as a
 * real ELM327 does, each reply after a set delay.
 */
class StreamTransportTest {

    /**
     * Bytes the fake adapter has sent and the app hasn't read yet. Like a real socket, a read waits
     * until there is something to read, and returns -1 once the link is closed.
     */
    private class Incoming : InputStream() {
        private val bytes = ArrayDeque<Int>()
        private var closed = false
        private val lock = Object()

        fun add(text: String) = synchronized(lock) {
            text.forEach { bytes.addLast(it.code) }
            lock.notifyAll()
        }

        override fun available(): Int = synchronized(lock) { bytes.size }

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int = synchronized(lock) {
            while (bytes.isEmpty() && !closed) lock.wait()
            if (bytes.isEmpty()) return -1
            var n = 0
            while (n < len && bytes.isNotEmpty()) b[off + n++] = bytes.removeFirst().toByte()
            n
        }

        override fun close() = synchronized(lock) {
            closed = true
            lock.notifyAll()
        }
    }

    /**
     * An adapter that takes commands in order and answers each one [delays] milliseconds after it
     * finished the previous one, with [replies] split into the given pieces.
     */
    private class FakeAdapter(
        var replies: Map<String, List<String>>,
        private val delays: Map<String, Long>,
        override val maxReplyChars: Int = MAX_REPLY_CHARS,
    ) : StreamTransport() {
        override val name = "fake"
        override val lateReplyWaitMs = 400L
        var incoming = Incoming()
        val sent = mutableListOf<String>()
        private var worker = Executors.newSingleThreadExecutor()

        override fun open() {
            if (worker.isShutdown) {
                worker = Executors.newSingleThreadExecutor()
                incoming = Incoming()
            }
            val incoming = incoming
            input = incoming
            output = object : OutputStream() {
                private val line = StringBuilder()
                override fun write(b: Int) {
                    if (b.toChar() != '\r') { line.append(b.toChar()); return }
                    val cmd = line.toString().also { line.setLength(0) }
                    synchronized(sent) { sent += cmd }
                    // One command at a time: the next waits until this one is answered.
                    worker.execute {
                        Thread.sleep(delays[cmd] ?: 5)
                        for (piece in replies[cmd] ?: listOf("?\r\r>")) {
                            incoming.add(piece)
                            Thread.sleep(15)
                        }
                    }
                }
            }
        }

        override fun close() {
            worker.shutdownNow()
            worker.awaitTermination(1, TimeUnit.SECONDS)
            input = null
            output = null
            incoming.close()
        }
    }

    @Test
    fun aReplySplitAcrossSeveralReadsComesBackWhole() {
        val t = FakeAdapter(mapOf("010C" to listOf("41 0C", " 1A F8", "\r\r>")), emptyMap())
        t.open()
        try {
            assertEquals("41 0C 1A F8\r\r", t.exchange("010C", 2000))
        } finally {
            t.close()
        }
    }

    @Test
    fun noPromptMeansATimeout() {
        val t = FakeAdapter(mapOf("010C" to listOf("41 0C 1A F8\r\r")), emptyMap())
        t.open()
        val start = System.currentTimeMillis()
        try {
            t.exchange("010C", 300)
            fail("Expected a timeout")
        } catch (e: AdapterTimeoutException) {
            val took = System.currentTimeMillis() - start
            assertTrue("gave up after ${took} ms", took in 300..1500)
        } finally {
            t.close()
        }
    }

    @Test
    fun aLateReplyIsNotTakenForTheNextCommandsAnswer() {
        val t = FakeAdapter(
            mapOf("010D" to listOf("41 0D 32\r\r>"), "010C" to listOf("41 0C 1A F8\r\r>")),
            mapOf("010D" to 250L),
        )
        t.open()
        try {
            try {
                t.exchange("010D", 100)
                fail("Expected a timeout")
            } catch (expected: AdapterTimeoutException) {
            }
            // Speed's reply arrives late, while the app is already waiting for engine speed's.
            assertEquals("41 0C 1A F8\r\r", t.exchange("010C", 2000))
            assertEquals("41 0C 1A F8\r\r", t.exchange("010C", 2000))
        } finally {
            t.close()
        }
    }

    @Test
    fun aLateReplyThatNeverComesOnlyDelaysTheNextCommand() {
        val t = FakeAdapter(
            mapOf("010D" to listOf("41 0D 32\r\r"), "010C" to listOf("41 0C 1A F8\r\r>")),
            emptyMap(),
        )
        t.open()
        try {
            try {
                t.exchange("010D", 100)
                fail("Expected a timeout")
            } catch (expected: AdapterTimeoutException) {
            }
            val start = System.currentTimeMillis()
            assertEquals("41 0C 1A F8\r\r", t.exchange("010C", 2000))
            assertTrue(System.currentTimeMillis() - start < 2000)
        } finally {
            t.close()
        }
    }

    @Test
    fun aReplyThatNeverEndsIsCutOff() {
        val t = FakeAdapter(mapOf("010C" to listOf("41 0C 1A F8 ".repeat(20))), emptyMap(), maxReplyChars = 100)
        t.open()
        try {
            t.exchange("010C", 2000)
            fail("Expected the reply to be refused")
        } catch (e: IOException) {
            assertEquals(TOO_MUCH_FROM_ADAPTER, e.message)
        } finally {
            t.close()
        }
    }

    @Test
    fun aFloodOfLeftoverBytesIsRefused() {
        val t = FakeAdapter(mapOf("010C" to listOf("41 0C 1A F8\r\r>")), emptyMap(), maxReplyChars = 100)
        t.open()
        try {
            // Junk the adapter sent before any command, more than a reply's worth.
            t.incoming.add("Z".repeat(500))
            t.exchange("010C", 2000)
            fail("Expected the junk to be refused")
        } catch (e: IOException) {
            assertEquals(TOO_MUCH_FROM_ADAPTER, e.message)
        } finally {
            t.close()
        }
    }

    @Test
    fun aFewLeftoverBytesAreDroppedQuietly() {
        val t = FakeAdapter(mapOf("010C" to listOf("41 0C 1A F8\r\r>")), emptyMap(), maxReplyChars = 100)
        t.open()
        try {
            t.incoming.add("STOPPED\r\r>")
            assertEquals("41 0C 1A F8\r\r", t.exchange("010C", 2000))
        } finally {
            t.close()
        }
    }

    @Test
    fun aDroppedLinkStopsTheWaitAtOnce() {
        // The adapter never answers; the link drops while the app waits.
        val t = FakeAdapter(mapOf("010C" to emptyList()), emptyMap())
        t.open()
        val start = System.currentTimeMillis()
        try {
            Thread { Thread.sleep(150); t.incoming.close() }.start()
            t.exchange("010C", 5000)
            fail("Expected the dropped link to be reported")
        } catch (e: AdapterTimeoutException) {
            fail("Waited for the timeout instead of noticing the dropped link")
        } catch (e: IOException) {
            assertEquals("Adapter closed the connection", e.message)
            val took = System.currentTimeMillis() - start
            assertTrue("noticed after ${took} ms", took < 2000)
        } finally {
            t.close()
        }
    }

    @Test
    fun disconnectingStopsTheWaitAtOnce() {
        val t = FakeAdapter(mapOf("010C" to emptyList()), emptyMap())
        t.open()
        val start = System.currentTimeMillis()
        try {
            Thread { Thread.sleep(150); t.close() }.start()
            t.exchange("010C", 5000)
            fail("Expected the disconnect to be reported")
        } catch (e: AdapterTimeoutException) {
            fail("Waited for the timeout instead of noticing the disconnect")
        } catch (e: IOException) {
            assertEquals("Disconnected", e.message)
            assertTrue(System.currentTimeMillis() - start < 2000)
        }
    }

    @Test
    fun manyQuickRepliesComeBackInOrder() {
        val replies = (0 until 50).associate { i ->
            "01%02X".format(i) to listOf("41 %02X 00\r\r>".format(i))
        }
        val t = FakeAdapter(replies, replies.keys.associateWith { 1L })
        t.open()
        try {
            for (i in 0 until 50) {
                assertEquals("41 %02X 00\r\r".format(i), t.exchange("01%02X".format(i), 2000))
            }
        } finally {
            t.close()
        }
    }

    @Test
    fun aNewConnectionDoesNotWaitForTheOldOnesLateReply() {
        val t = FakeAdapter(mapOf("010D" to listOf("41 0D 32\r\r")), emptyMap())
        t.open()
        try {
            t.exchange("010D", 100)
            fail("Expected a timeout")
        } catch (expected: AdapterTimeoutException) {
        }
        t.close()
        t.replies = mapOf("010C" to listOf("41 0C 0B B8\r\r>"))
        t.open()
        try {
            val start = System.currentTimeMillis()
            assertEquals("41 0C 0B B8\r\r", t.exchange("010C", 2000))
            val took = System.currentTimeMillis() - start
            assertTrue("took ${took} ms", took < 350)
        } finally {
            t.close()
        }
    }
}
