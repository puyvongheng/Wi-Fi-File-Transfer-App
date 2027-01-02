package com.koyshare.network

import android.util.Log
import com.koyshare.core.protocol.KspConstants
import com.koyshare.core.security.DeviceIdentity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/**
 * TLS 1.3 TCP server accepting incoming KSP/1.0 connections from Windows and Android peers.
 */
class KspServer(
    private val identity: DeviceIdentity,
    private val preferredPort: Int = KspConstants.DEFAULT_TCP_PORT,
    private val onConnection: suspend (KspConnection) -> Unit,
) {
    private var serverSocket: SSLServerSocket? = null
    private var acceptJob: Job? = null

    @Volatile
    var boundPort: Int = preferredPort
        private set

    fun start(scope: CoroutineScope): Int {
        stop()
        val ctx = TlsContextFactory.createServerContext(identity)
        val srv = try {
            (ctx.serverSocketFactory.createServerSocket() as SSLServerSocket).apply {
                reuseAddress = true
                try {
                    receiveBufferSize = 8 * 1024 * 1024
                } catch (_: Exception) {
                }
                bind(java.net.InetSocketAddress(preferredPort), 32)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Port $preferredPort unavailable, falling back to ephemeral port", e)
            (ctx.serverSocketFactory.createServerSocket() as SSLServerSocket).apply {
                reuseAddress = true
                try {
                    receiveBufferSize = 8 * 1024 * 1024
                } catch (_: Exception) {
                }
                bind(java.net.InetSocketAddress(0), 32)
            }
        }
        TlsContextFactory.enablePreferredProtocols(srv)
        serverSocket = srv
        boundPort = srv.localPort

        acceptJob = scope.launch(Dispatchers.IO) {
            Log.i(TAG, "KSP/1.0 TLS server listening on port $boundPort")
            while (isActive && !srv.isClosed) {
                try {
                    val client = srv.accept() as SSLSocket
                    TlsContextFactory.enablePreferredProtocols(client)
                    TlsContextFactory.tuneSocket(client)
                    launch(Dispatchers.IO) {
                        val conn = KspConnection(client)
                        try {
                            client.startHandshake()
                            onConnection(conn)
                        } catch (e: Exception) {
                            Log.d(TAG, "Peer connection ended: ${e.message}")
                        } finally {
                            conn.close()
                        }
                    }
                } catch (e: Exception) {
                    if (!srv.isClosed) {
                        Log.w(TAG, "Accept error: ${e.message}")
                    }
                }
            }
        }
        return boundPort
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
    }

    companion object {
        private const val TAG = "KoyServer"
    }
}
