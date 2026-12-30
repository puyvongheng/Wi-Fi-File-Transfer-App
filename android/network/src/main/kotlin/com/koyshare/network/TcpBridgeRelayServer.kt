package com.koyshare.network

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * Transparent end-to-end TLS 1.3 TCP Bridge Relay for KOY SHARE Android.
 *
 * When this phone acts as a dual-homed bridge (e.g. USB Tethering to Computer + Wi-Fi Hotspot
 * to HONOR), it listens on TCP 47893 (or ephemeral fallback) and relays raw encrypted TLS 1.3
 * byte streams strictly between currently online KOY SHARE devices.
 */
class TcpBridgeRelayServer(
    private val targetLookup: (deviceId: String) -> Pair<String, Int>?,
    private val preferredPort: Int = DEFAULT_RELAY_PORT,
) {
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    @Volatile
    var boundPort: Int = 0
        private set

    fun start(scope: CoroutineScope): Int {
        stop()
        val srv = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(preferredPort), 64)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Relay port $preferredPort busy, falling back to ephemeral", e)
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(0), 64)
            }
        }
        serverSocket = srv
        boundPort = srv.localPort

        acceptJob = scope.launch(Dispatchers.IO) {
            Log.i(TAG, "KOY Bridge Relay listening on port $boundPort")
            while (isActive && !srv.isClosed) {
                try {
                    val client = srv.accept()
                    launch(Dispatchers.IO) {
                        handleClient(client, this)
                    }
                } catch (e: Exception) {
                    if (!srv.isClosed) {
                        Log.w(TAG, "Bridge Relay accept error: ${e.message}")
                    }
                }
            }
        }
        return boundPort
    }

    private fun handleClient(client: Socket, scope: CoroutineScope) {
        var targetSock: Socket? = null
        try {
            TlsContextFactory.tuneSocket(client)
            client.soTimeout = 5_000
            val cIn = client.getInputStream()
            val cOut = client.getOutputStream()

            // Read single header line without over-buffering subsequent TLS ClientHello bytes
            val lineBuf = ByteArray(256)
            var len = 0
            while (len < lineBuf.size) {
                val b = cIn.read()
                if (b < 0) return
                if (b == '\n'.code) break
                lineBuf[len++] = b.toByte()
            }
            val header = String(lineBuf, 0, len, Charsets.UTF_8).trim()
            if (!header.startsWith(RELAY_HEADER_PREFIX)) {
                cOut.write("ERR bad_header\n".toByteArray(Charsets.UTF_8))
                cOut.flush()
                return
            }
            val targetId = header.removePrefix(RELAY_HEADER_PREFIX).trim()
            val target = if (targetId.isNotBlank()) targetLookup(targetId) else null
            if (target == null) {
                cOut.write("ERR unknown_peer\n".toByteArray(Charsets.UTF_8))
                cOut.flush()
                return
            }

            val ts = Socket()
            TlsContextFactory.tuneSocket(ts)
            try {
                ts.connect(InetSocketAddress(target.first, target.second), 5_000)
            } catch (e: Exception) {
                ts.close()
                cOut.write("ERR unreachable\n".toByteArray(Charsets.UTF_8))
                cOut.flush()
                return
            }
            targetSock = ts
            client.soTimeout = 0
            ts.soTimeout = 0

            cOut.write("OK\n".toByteArray(Charsets.UTF_8))
            cOut.flush()

            val tIn = ts.getInputStream()
            val tOut = ts.getOutputStream()

            val reverseJob = scope.launch(Dispatchers.IO) {
                pump(tIn, cOut, client)
            }
            pump(cIn, tOut, ts)
            try {
                reverseJob.cancel()
            } catch (_: Exception) {
            }
        } catch (e: Exception) {
            Log.d(TAG, "Bridge Relay session closed: ${e.message}")
        } finally {
            try {
                targetSock?.close()
            } catch (_: Exception) {
            }
            try {
                client.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun pump(src: InputStream, dst: OutputStream, dstSocket: Socket) {
        val buf = ByteArray(PIPE_BUF_SIZE)
        try {
            while (true) {
                val n = src.read(buf)
                if (n <= 0) break
                dst.write(buf, 0, n)
                dst.flush()
            }
        } catch (_: Exception) {
        } finally {
            try {
                dstSocket.shutdownOutput()
            } catch (_: Exception) {
            }
        }
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        boundPort = 0
    }

    companion object {
        private const val TAG = "KoyBridgeRelay"
        const val DEFAULT_RELAY_PORT = 47893
        const val RELAY_HEADER_PREFIX = "KOYRELAY "
        private const val PIPE_BUF_SIZE = 256 * 1024
    }
}
