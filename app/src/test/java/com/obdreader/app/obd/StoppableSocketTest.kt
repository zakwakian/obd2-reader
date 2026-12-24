package com.obdreader.app.obd

import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class StoppableSocketTest {
    /** A socket whose connect hangs until it's closed, like an adapter that doesn't answer. */
    private class Hanging : Socket() {
        val connecting = CountDownLatch(1)
        val closedNow = CountDownLatch(1)
        override fun connect(endpoint: SocketAddress?, timeout: Int) { connecting.countDown(); closedNow.await(); throw IOException("Socket closed") }
        override fun close() { closedNow.countDown() }
    }
    private val nowhere = InetSocketAddress("127.0.0.1", 9)

    @Test fun connects() {
        ServerSocket(0).use { server ->
            val s = StoppableSocket()
            val got = s.connect({ Socket() }, InetSocketAddress("127.0.0.1", server.localPort), 2000)
            assertTrue(got.isConnected)
            s.close()
            assertTrue(got.isClosed)
        }
    }

    @Test fun stoppedBeforeItBegins() {
        val s = StoppableSocket()
        s.close()
        var made = false
        try { s.connect({ made = true; Socket() }, nowhere, 6000); fail() } catch (e: IOException) { assertEquals("Disconnected", e.message) }
        assertFalse(made)
    }

    @Test fun stoppedWhileTheSocketIsMade() {
        val s = StoppableSocket()
        val hanging = Hanging()
        try { s.connect({ s.close(); hanging }, nowhere, 6000); fail() } catch (e: IOException) { assertEquals("Disconnected", e.message) }
        assertEquals("never tried to connect", 1L, hanging.connecting.count)
        assertEquals("closed", 0L, hanging.closedNow.count)
    }

    @Test(timeout = 5000) fun stoppedWhileConnecting() {
        val s = StoppableSocket()
        val hanging = Hanging()
        thread { hanging.connecting.await(); s.close() }
        try { s.connect({ hanging }, nowhere, 60_000); fail() } catch (e: IOException) { assertEquals("Disconnected", e.message) }
    }

    @Test fun aRealFailureKeepsItsReason() {
        val s = StoppableSocket()
        val refuses = object : Socket() { override fun connect(endpoint: SocketAddress?, timeout: Int) = throw IOException("refused") }
        try { s.connect({ refuses }, nowhere, 1000); fail() } catch (e: IOException) { assertEquals("refused", e.message) }
        assertFalse(s.stopped())
    }
}
