package com.obdreader.app.obd

import java.io.IOException
import java.net.Socket
import java.net.SocketAddress

/**
 * A network connection that [close] can stop at any moment, even before it has begun: pressing
 * Disconnect right after Connect used to find nothing to close yet, so the attempt ran its full
 * time. Once closed it stays closed; a new attempt needs a new one.
 */
class StoppableSocket {
    private var socket: Socket? = null
    private var closed = false

    /** Connects a socket from [make]. Throws IOException when it can't, or when [close] was called (before or during). */
    fun connect(make: () -> Socket, address: SocketAddress, timeoutMs: Int): Socket {
        if (stopped()) throw IOException(STOPPED)
        val s = make()
        val stopped = synchronized(this) { if (!closed) socket = s; closed }
        try {
            if (stopped) throw IOException(STOPPED)
            s.connect(address, timeoutMs)
            if (stopped()) throw IOException(STOPPED)
            return s
        } catch (e: IOException) {
            try { s.close() } catch (ignored: IOException) { }
            throw if (stopped()) IOException(STOPPED, e) else e
        }
    }

    @Synchronized fun stopped(): Boolean = closed

    fun close() {
        val s = synchronized(this) { closed = true; socket.also { socket = null } }
        try { s?.close() } catch (ignored: IOException) { }
    }

    private companion object {
        const val STOPPED = "Disconnected"
    }
}
