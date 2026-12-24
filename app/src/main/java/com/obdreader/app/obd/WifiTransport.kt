package com.obdreader.app.obd

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Wi-Fi ELM327 adapter over TCP (typically 192.168.0.10:35000).
 *
 * The adapter's hotspot has no internet, so Android often keeps routing
 * traffic over mobile data. To avoid that, the socket is opened through the
 * Wi-Fi network's own socket factory.
 */
class WifiTransport(
    private val context: Context,
    private val host: String,
    private val port: Int,
) : StreamTransport() {

    private val socket = StoppableSocket()

    override val name: String = "Wi-Fi adapter ($host:$port)"

    override fun open() {
        try {
            // close() (Disconnect) stops this at any point, also before the socket exists.
            val s = socket.connect({ wifiNetwork()?.socketFactory?.createSocket() ?: Socket() }, InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            s.tcpNoDelay = true
            s.keepAlive = true
            input = s.getInputStream()
            output = s.getOutputStream()
        } catch (e: IOException) {
            val stopped = socket.stopped()
            close()
            if (stopped) throw IOException("Disconnected")
            throw IOException(
                "Couldn't reach $host:$port. Join the adapter's Wi-Fi network first, and check the address in its manual.",
                e,
            )
        }
        if (socket.stopped()) { // Disconnect was tapped just as it connected
            close()
            throw IOException("Disconnected")
        }
    }

    @Suppress("DEPRECATION")
    private fun wifiNetwork(): Network? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        return try {
            cm.allNetworks.firstOrNull { network ->
                cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }
        } catch (ignored: SecurityException) {
            null
        }
    }

    override fun close() {
        input = null
        output = null
        socket.close()
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 6000
    }
}
