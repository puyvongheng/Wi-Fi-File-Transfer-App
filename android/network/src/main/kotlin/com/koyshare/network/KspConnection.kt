package com.koyshare.network

import com.koyshare.core.protocol.FrameType
import com.koyshare.core.protocol.KspConstants
import com.koyshare.core.protocol.KspFrame
import com.koyshare.core.protocol.KspProtocol
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.net.ssl.SSLSocket

/**
 * Result of a zero-copy incoming frame read: either a control/JSON frame or a FILE_CHUNK
 * read directly into the caller's reusable buffer (0 heap allocations per chunk).
 */
sealed class ReceivedIncoming {
    data class ControlFrame(val frame: KspFrame) : ReceivedIncoming()
    data class ChunkData(
        val itemIndex: Int,
        val offset: Long,
        val dataLen: Int,
        val buffer: ByteArray,
    ) : ReceivedIncoming()
}

/**
 * Framed KSP/1.0 connection over TLS 1.3 TCP socket.
 */
class KspConnection(private val socket: SSLSocket) : Closeable {
    private val input = DataInputStream(BufferedInputStream(socket.inputStream, 4 * 1024 * 1024))
    private val output = BufferedOutputStream(socket.outputStream, 4 * 1024 * 1024)
    private val chunkHdrBuf = ByteArray(KspConstants.FRAME_HEADER_SIZE + KspConstants.CHUNK_HEADER_SIZE)
    private val inHdrBuf = ByteArray(KspConstants.FRAME_HEADER_SIZE)
    private val inChunkMetaBuf = ByteArray(KspConstants.CHUNK_HEADER_SIZE)
    private val writeMutex = Mutex()
    private var seq = 0

    val peerHost: String get() = socket.inetAddress?.hostAddress ?: "unknown"
    val peerPort: Int get() = socket.port
    val tlsVersion: String get() = socket.session?.protocol.orEmpty()
    val peerCertDer: ByteArray
        get() = try {
            socket.session.peerCertificates.firstOrNull()?.encoded ?: ByteArray(0)
        } catch (_: Exception) {
            ByteArray(0)
        }

    suspend fun sendJson(type: FrameType, json: JSONObject) {
        val bytes = KspProtocol.encodeJsonFrame(type, json, nextSeq())
        writeMutex.withLock {
            output.write(bytes)
            output.flush()
        }
    }

    suspend fun sendRaw(type: FrameType, payload: ByteArray) {
        val bytes = KspProtocol.encodeFrame(type, payload, nextSeq())
        writeMutex.withLock {
            output.write(bytes)
            output.flush()
        }
    }

    /**
     * Zero-copy FILE_CHUNK streaming: avoids 2x ByteArray copies and per-chunk TLS flushes.
     */
    suspend fun sendFileChunk(itemIndex: Int, offset: Long, data: ByteArray, length: Int) {
        val payloadLen = KspConstants.CHUNK_HEADER_SIZE + length
        val s = nextSeq()
        writeMutex.withLock {
            val bb = ByteBuffer.wrap(chunkHdrBuf).order(ByteOrder.BIG_ENDIAN)
            bb.put(KspConstants.FRAME_MAGIC)
            bb.put(KspConstants.PROTOCOL_VERSION)
            bb.put(FrameType.FILE_CHUNK.code)
            bb.put(0.toByte())
            bb.putShort((s and 0xFFFF).toShort())
            bb.putInt(payloadLen)
            bb.putInt(itemIndex)
            bb.putLong(offset)
            output.write(chunkHdrBuf)
            output.write(data, 0, length)
        }
    }

    suspend fun flush() {
        writeMutex.withLock {
            output.flush()
        }
    }

    fun recvFrame(): KspFrame = KspProtocol.readFrame(input)

    /**
     * Zero-allocation receive path for high-speed FILE_CHUNK streaming.
     * Reads FILE_CHUNK payload bytes directly into [chunkScratch] with 0 ByteArray allocations
     * and 0 copyOfRange copies. Non-chunk frames return [ReceivedIncoming.ControlFrame].
     */
    fun recvFrameOrChunk(chunkScratch: ByteArray): ReceivedIncoming {
        input.readFully(inHdrBuf)
        val bb = ByteBuffer.wrap(inHdrBuf).order(ByteOrder.BIG_ENDIAN)
        for (i in KspConstants.FRAME_MAGIC.indices) {
            if (bb.get() != KspConstants.FRAME_MAGIC[i]) {
                throw IllegalArgumentException("Invalid frame magic")
            }
        }
        val version = bb.get()
        if (version != KspConstants.PROTOCOL_VERSION) {
            throw IllegalArgumentException("Unsupported protocol version: $version")
        }
        val typeCode = bb.get()
        val type = FrameType.fromCode(typeCode)
        val flags = bb.get()
        val sequence = bb.short.toInt() and 0xFFFF
        val length = bb.int
        if (length < 0 || length > KspConstants.MAX_FRAME_PAYLOAD_BYTES) {
            throw IllegalArgumentException("Payload length $length exceeds limit ${KspConstants.MAX_FRAME_PAYLOAD_BYTES}")
        }
        if (type == FrameType.FILE_CHUNK && length >= KspConstants.CHUNK_HEADER_SIZE) {
            val dataLen = length - KspConstants.CHUNK_HEADER_SIZE
            if (dataLen <= chunkScratch.size) {
                input.readFully(inChunkMetaBuf)
                val mb = ByteBuffer.wrap(inChunkMetaBuf).order(ByteOrder.BIG_ENDIAN)
                val itemIndex = mb.int
                val offset = mb.long
                if (dataLen > 0) {
                    input.readFully(chunkScratch, 0, dataLen)
                }
                return ReceivedIncoming.ChunkData(itemIndex, offset, dataLen, chunkScratch)
            }
        }
        val payload = ByteArray(length)
        if (length > 0) {
            input.readFully(payload)
        }
        return ReceivedIncoming.ControlFrame(KspFrame(type = type, payload = payload, flags = flags.toInt() and 0xFF, sequence = sequence))
    }

    val isClosed: Boolean get() = socket.isClosed

    override fun close() {
        try {
            socket.close()
        } catch (_: Exception) {
        }
    }

    private fun nextSeq(): Int {
        val current = seq
        seq = (seq + 1) and 0xFFFF
        return current
    }

    companion object {
        fun open(host: String, port: Int, timeoutMs: Int = 10_000): KspConnection {
            val ctx = TlsContextFactory.createClientContext()
            val socket = ctx.socketFactory.createSocket() as SSLSocket
            TlsContextFactory.enablePreferredProtocols(socket)
            TlsContextFactory.tuneSocket(socket)
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            socket.soTimeout = 30_000
            socket.startHandshake()
            return KspConnection(socket)
        }

        /**
         * Open an end-to-end TLS 1.3 connection to [targetDeviceId] tunneled transparently
         * through a dual-homed KOY SHARE Bridge Relay at [relayHost]:[relayPort].
         */
        fun openViaRelay(
            relayHost: String,
            relayPort: Int,
            targetDeviceId: String,
            targetHost: String,
            targetPort: Int,
            timeoutMs: Int = 10_000,
        ): KspConnection {
            val raw = java.net.Socket()
            TlsContextFactory.tuneSocket(raw)
            try {
                raw.connect(InetSocketAddress(relayHost, relayPort), timeoutMs)
                raw.soTimeout = timeoutMs
                val out = raw.getOutputStream()
                out.write("KOYRELAY $targetDeviceId\n".toByteArray(Charsets.UTF_8))
                out.flush()
                val inp = raw.getInputStream()
                val respBuf = ByteArray(256)
                var len = 0
                while (len < respBuf.size) {
                    val b = inp.read()
                    if (b < 0) throw java.io.IOException("Bridge relay closed before ready")
                    if (b == '\n'.code) break
                    respBuf[len++] = b.toByte()
                }
                val line = String(respBuf, 0, len, Charsets.UTF_8).trim()
                if (line != "OK") {
                    throw java.io.IOException("Bridge relay refused ($line)")
                }
                val ctx = TlsContextFactory.createClientContext()
                val sslSock = ctx.socketFactory.createSocket(
                    raw,
                    targetHost.ifBlank { relayHost },
                    targetPort,
                    true,
                ) as SSLSocket
                TlsContextFactory.enablePreferredProtocols(sslSock)
                sslSock.soTimeout = 30_000
                sslSock.startHandshake()
                return KspConnection(sslSock)
            } catch (e: Exception) {
                try {
                    raw.close()
                } catch (_: Exception) {
                }
                throw e
            }
        }
    }
}
