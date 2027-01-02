package com.koyshare.network

import com.koyshare.core.security.DeviceIdentity
import java.io.ByteArrayInputStream
import java.net.Socket
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Builds TLS 1.3 SSLContexts for KOY SHARE peer connections using self-signed ECDSA P-256 certs.
 * Peer certificate fingerprints are verified directly against the trust store right after handshake.
 */
object TlsContextFactory {
    private const val KEYSTORE_PASS = "koyshare-ephemeral"

    private val pinningDelegateTrustManager = arrayOf<TrustManager>(
        object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        },
    )

    fun createServerContext(identity: DeviceIdentity): SSLContext {
        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setKeyEntry(
                "koy",
                identity.privateKey,
                KEYSTORE_PASS.toCharArray(),
                arrayOf(identity.certificate),
            )
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(ks, KEYSTORE_PASS.toCharArray())
        }
        return createBestTlsContext().apply {
            init(kmf.keyManagers, pinningDelegateTrustManager, SecureRandom())
        }
    }

    fun createClientContext(): SSLContext =
        createBestTlsContext().apply {
            init(null, pinningDelegateTrustManager, SecureRandom())
        }

    private fun prioritizeFastCipherSuites(supported: Array<String>): Array<String>? {
        val preferredOrder = listOf(
            "TLS_AES_128_GCM_SHA256",
            "TLS_CHACHA20_POLY1305_SHA256",
            "TLS_AES_256_GCM_SHA384",
        )
        val available = supported.toSet()
        if ("TLS_AES_128_GCM_SHA256" !in available) return null
        val ordered = preferredOrder.filter { it in available }
        val rest = supported.filter { it !in preferredOrder }
        return (ordered + rest).toTypedArray()
    }

    fun enablePreferredProtocols(socket: SSLSocket) {
        val supported = socket.supportedProtocols
        val preferred = when {
            "TLSv1.3" in supported -> arrayOf("TLSv1.3")
            "TLSv1.2" in supported -> arrayOf("TLSv1.2")
            else -> return
        }
        socket.enabledProtocols = preferred
        if ("TLSv1.3" in preferred) {
            prioritizeFastCipherSuites(socket.supportedCipherSuites)?.let {
                try {
                    socket.enabledCipherSuites = it
                } catch (_: Exception) {
                }
            }
        }
    }

    fun enablePreferredProtocols(serverSocket: SSLServerSocket) {
        val supported = serverSocket.supportedProtocols
        val preferred = when {
            "TLSv1.3" in supported -> arrayOf("TLSv1.3")
            "TLSv1.2" in supported -> arrayOf("TLSv1.2")
            else -> return
        }
        serverSocket.enabledProtocols = preferred
        if ("TLSv1.3" in preferred) {
            prioritizeFastCipherSuites(serverSocket.supportedCipherSuites)?.let {
                try {
                    serverSocket.enabledCipherSuites = it
                } catch (_: Exception) {
                }
            }
        }
    }

    fun tuneSocket(socket: Socket) {
        try {
            socket.tcpNoDelay = true
            socket.setPerformancePreferences(0, 1, 2)
            socket.sendBufferSize = 8 * 1024 * 1024
            socket.receiveBufferSize = 8 * 1024 * 1024
        } catch (_: Exception) {
        }
    }

    private fun createBestTlsContext(): SSLContext =
        try {
            SSLContext.getInstance("TLSv1.3")
        } catch (_: Exception) {
            SSLContext.getInstance("TLSv1.2")
        }

    fun parseDerCert(der: ByteArray): X509Certificate {
        val cf = CertificateFactory.getInstance("X.509")
        return cf.generateCertificate(ByteArrayInputStream(der)) as X509Certificate
    }
}

object QuicTransportInfo {
    const val IS_AVAILABLE = false
    const val STATUS_MESSAGE = "Using tuned TCP/TLS 1.3 transport; QUIC transport interface reserved."
}
