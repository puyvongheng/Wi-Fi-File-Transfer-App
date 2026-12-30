package com.koyshare.transfer

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Canonical KSP-UDP-MEDIA v1 wire-compatible encrypted UDP media channel.
 * Identical framing & AES-256-GCM AAD format as Windows `windows/call/udp_media.py`.
 */
data class DecodedUdpPacket(
    val kind: Int,
    val seq: Long,
    val frameId: Int,
    val fragIdx: Int,
    val fragCnt: Int,
    val source: Int,
    val flags: Int,
    val payload: ByteArray,
)

object UdpMediaCodec {
    const val MAGIC_0: Byte = 'K'.code.toByte()
    const val MAGIC_1: Byte = 'M'.code.toByte()
    const val HEADER_SIZE = 14
    const val NONCE_SIZE = 12
    const val GCM_TAG_BITS = 128
    const val GCM_TAG_BYTES = 16
    const val MAX_FRAG_BYTES = 1100
    const val MAX_FRAGS = 250

    const val KIND_AUDIO = 1
    const val KIND_VIDEO = 2
    const val KIND_PROBE_PING = 3
    const val KIND_PROBE_PONG = 4

    fun encrypt(
        key: ByteArray,
        senderSalt: ByteArray,
        kind: Int,
        seq: Long,
        payload: ByteArray,
        frameId: Int = 0,
        fragIdx: Int = 0,
        fragCnt: Int = 1,
        source: Int = 0,
        flags: Int = 0,
    ): ByteArray {
        val header = ByteArray(HEADER_SIZE)
        ByteBuffer.wrap(header).apply {
            put(MAGIC_0)
            put(MAGIC_1)
            put((kind and 0xFF).toByte())
            putInt((seq and 0xFFFFFFFFL).toInt())
            putShort((frameId and 0xFFFF).toShort())
            put((fragIdx and 0xFF).toByte())
            put((fragCnt and 0xFF).toByte())
            put((source and 0xFF).toByte())
            putShort((flags and 0xFFFF).toShort())
        }

        val nonce = ByteArray(NONCE_SIZE)
        ByteBuffer.wrap(nonce).apply {
            put(senderSalt, 0, 4)
            putInt((seq and 0xFFFFFFFFL).toInt())
            putShort((frameId and 0xFFFF).toShort())
            put((fragIdx and 0xFF).toByte())
            put((kind and 0xFF).toByte())
        }

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
        cipher.updateAAD(header)
        val ct = cipher.doFinal(payload)

        return ByteArray(HEADER_SIZE + NONCE_SIZE + ct.size).apply {
            System.arraycopy(header, 0, this, 0, HEADER_SIZE)
            System.arraycopy(nonce, 0, this, HEADER_SIZE, NONCE_SIZE)
            System.arraycopy(ct, 0, this, HEADER_SIZE + NONCE_SIZE, ct.size)
        }
    }

    fun decrypt(key: ByteArray, raw: ByteArray, length: Int = raw.size): DecodedUdpPacket? {
        if (length < HEADER_SIZE + NONCE_SIZE + GCM_TAG_BYTES) return null
        if (raw[0] != MAGIC_0 || raw[1] != MAGIC_1) return null
        val header = raw.copyOfRange(0, HEADER_SIZE)
        val hb = ByteBuffer.wrap(header)
        hb.get(); hb.get()
        val kind = hb.get().toInt() and 0xFF
        val seq = hb.getInt().toLong() and 0xFFFFFFFFL
        val frameId = hb.getShort().toInt() and 0xFFFF
        val fragIdx = hb.get().toInt() and 0xFF
        val fragCnt = hb.get().toInt() and 0xFF
        val source = hb.get().toInt() and 0xFF
        val flags = hb.getShort().toInt() and 0xFFFF
        if (fragCnt <= 0 || fragIdx >= fragCnt) return null

        val nonce = raw.copyOfRange(HEADER_SIZE, HEADER_SIZE + NONCE_SIZE)
        val ctLen = length - HEADER_SIZE - NONCE_SIZE
        val plaintext = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
            cipher.updateAAD(header)
            cipher.doFinal(raw, HEADER_SIZE + NONCE_SIZE, ctLen)
        } catch (_: Exception) {
            return null
        }

        return DecodedUdpPacket(kind, seq, frameId, fragIdx, fragCnt, source, flags, plaintext)
    }
}

class UdpVideoReassembler(
    private val ttlMs: Long = 500L,
    private val maxPending: Int = 8,
) {
    private class PendingFrame(
        val createdAtMs: Long,
        val expectedCount: Int,
        val source: Int,
        val frags: MutableMap<Int, ByteArray> = HashMap(),
    )

    private val pending = ConcurrentHashMap<Int, PendingFrame>()

    data class AssembledFrame(val source: Int, val width: Int, val height: Int, val jpeg: ByteArray)

    fun addFragment(
        frameId: Int,
        fragIdx: Int,
        fragCnt: Int,
        source: Int,
        data: ByteArray,
        nowMs: Long = System.currentTimeMillis(),
    ): AssembledFrame? {
        evictStale(nowMs)
        var entry = pending[frameId]
        if (entry == null) {
            if (pending.size >= maxPending) {
                val oldest = pending.entries.minByOrNull { it.value.createdAtMs }?.key
                if (oldest != null) pending.remove(oldest)
            }
            entry = PendingFrame(nowMs, fragCnt, source)
            pending[frameId] = entry
        }
        if (entry.expectedCount != fragCnt) {
            pending.remove(frameId)
            return null
        }
        entry.frags[fragIdx] = data
        if (entry.frags.size < entry.expectedCount) return null

        pending.remove(frameId)
        var total = 0
        for (i in 0 until entry.expectedCount) {
            val part = entry.frags[i] ?: return null
            total += part.size
        }
        if (total < 4) return null
        val full = ByteArray(total)
        var offset = 0
        for (i in 0 until entry.expectedCount) {
            val part = entry.frags[i]!!
            System.arraycopy(part, 0, full, offset, part.size)
            offset += part.size
        }
        val bb = ByteBuffer.wrap(full)
        val width = bb.getShort().toInt() and 0xFFFF
        val height = bb.getShort().toInt() and 0xFFFF
        val jpeg = full.copyOfRange(4, full.size)
        return AssembledFrame(entry.source, width, height, jpeg)
    }

    private fun evictStale(nowMs: Long) {
        val it = pending.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (nowMs - e.value.createdAtMs > ttlMs) {
                it.remove()
            }
        }
    }
}

class UdpMediaChannel(
    private val key: ByteArray,
    private val preferredPort: Int = 47892,
    var onAudio: ((ByteArray) -> Unit)? = null,
    var onVideo: ((source: Int, width: Int, height: Int, jpeg: ByteArray) -> Unit)? = null,
) {
    private val salt = ByteArray(4).also { SecureRandom().nextBytes(it) }
    private var socket: DatagramSocket? = null
    private var recvThread: Thread? = null
    private val closed = AtomicBoolean(false)
    private val seqGen = AtomicLong(0L)
    private val frameIdGen = AtomicInteger(0)
    private val reassembler = UdpVideoReassembler()

    @Volatile
    private var peerAddress: InetSocketAddress? = null

    @Volatile
    private var lastRxMs: Long = 0L

    @Volatile
    private var rttMs: Double = 0.0

    // Sliding window packet loss tracking
    private val lossWindow = ArrayDeque<Boolean>(128)
    private var lastSeq: Long? = null

    var boundPort: Int = 0
        private set

    init {
        require(key.size == 32) { "UDP media key must be 32 bytes" }
    }

    fun start(): Int {
        val sock = try {
            DatagramSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress("0.0.0.0", preferredPort))
            }
        } catch (_: Exception) {
            DatagramSocket(0)
        }
        socket = sock
        boundPort = sock.localPort
        recvThread = Thread({
            val buf = ByteArray(2048)
            while (!closed.get()) {
                try {
                    val dp = DatagramPacket(buf, buf.size)
                    sock.receive(dp)
                    val pkt = UdpMediaCodec.decrypt(key, dp.data, dp.length) ?: continue
                    // NAT-aware endpoint learning on authenticated packet
                    peerAddress = InetSocketAddress(dp.address, dp.port)
                    lastRxMs = System.currentTimeMillis()
                    handlePacket(pkt)
                } catch (_: Exception) {
                    if (closed.get()) break
                }
            }
        }, "KoyUdpMediaRx").apply { isDaemon = true; start() }
        return boundPort
    }

    fun setPeer(host: String, port: Int) {
        if (host.isNotBlank() && port > 0) {
            try {
                peerAddress = InetSocketAddress(InetAddress.getByName(host), port)
            } catch (_: Exception) {
                peerAddress = InetSocketAddress(host, port)
            }
        }
    }

    val isActive: Boolean
        get() = lastRxMs > 0L && (System.currentTimeMillis() - lastRxMs) < 5_000L

    fun getStats(): Triple<Boolean, Double, Double> {
        val lossPct = synchronized(lossWindow) {
            if (lossWindow.isEmpty()) 0.0 else (lossWindow.count { !it }.toDouble() / lossWindow.size) * 100.0
        }
        return Triple(isActive, rttMs, lossPct)
    }

    private fun recordLoss(seq: Long) {
        synchronized(lossWindow) {
            val prev = lastSeq
            if (prev == null) {
                lastSeq = seq
                if (lossWindow.size >= 128) lossWindow.removeFirst()
                lossWindow.addLast(true)
                return
            }
            val diff = (seq - prev) and 0xFFFFFFFFL
            if (diff == 0L || diff > 0x80000000L) return
            if (diff > 1L) {
                val missing = minOf(diff - 1L, 128L).toInt()
                repeat(missing) {
                    if (lossWindow.size >= 128) lossWindow.removeFirst()
                    lossWindow.addLast(false)
                }
            }
            if (lossWindow.size >= 128) lossWindow.removeFirst()
            lossWindow.addLast(true)
            lastSeq = seq
        }
    }

    private fun handlePacket(pkt: DecodedUdpPacket) {
        when (pkt.kind) {
            UdpMediaCodec.KIND_PROBE_PING -> if (pkt.payload.size == 8) {
                val pong = UdpMediaCodec.encrypt(
                    key, salt, UdpMediaCodec.KIND_PROBE_PONG, nextSeq(), pkt.payload
                )
                sendRaw(pong)
            }
            UdpMediaCodec.KIND_PROBE_PONG -> if (pkt.payload.size == 8) {
                val sentMs = ByteBuffer.wrap(pkt.payload).long
                val nowMs = System.nanoTime() / 1_000_000L
                if (nowMs >= sentMs) {
                    val sample = (nowMs - sentMs).toDouble()
                    rttMs = if (rttMs <= 0.0) sample else (0.3 * sample + 0.7 * rttMs)
                }
            }
            UdpMediaCodec.KIND_AUDIO -> {
                recordLoss(pkt.seq)
                onAudio?.invoke(pkt.payload)
            }
            UdpMediaCodec.KIND_VIDEO -> {
                recordLoss(pkt.seq)
                val frame = reassembler.addFragment(pkt.frameId, pkt.fragIdx, pkt.fragCnt, pkt.source, pkt.payload)
                if (frame != null) {
                    onVideo?.invoke(frame.source, frame.width, frame.height, frame.jpeg)
                }
            }
        }
    }

    private fun nextSeq(): Long = seqGen.incrementAndGet() and 0xFFFFFFFFL

    private fun sendRaw(bytes: ByteArray): Boolean {
        val sock = socket ?: return false
        val target = peerAddress ?: return false
        if (closed.get()) return false
        return try {
            sock.send(DatagramPacket(bytes, bytes.size, target))
            true
        } catch (_: Exception) {
            false
        }
    }

    fun sendProbe(): Boolean {
        val payload = ByteBuffer.allocate(8).putLong(System.nanoTime() / 1_000_000L).array()
        return sendRaw(UdpMediaCodec.encrypt(key, salt, UdpMediaCodec.KIND_PROBE_PING, nextSeq(), payload))
    }

    fun sendAudio(pcm: ByteArray): Boolean {
        if (pcm.isEmpty()) return false
        return sendRaw(UdpMediaCodec.encrypt(key, salt, UdpMediaCodec.KIND_AUDIO, nextSeq(), pcm))
    }

    fun sendVideo(source: Int, width: Int, height: Int, jpeg: ByteArray): Boolean {
        if (jpeg.isEmpty()) return false
        val combined = ByteArray(4 + jpeg.size)
        ByteBuffer.wrap(combined).apply {
            putShort((width and 0xFFFF).toShort())
            putShort((height and 0xFFFF).toShort())
            put(jpeg)
        }
        val fragCnt = (combined.size + UdpMediaCodec.MAX_FRAG_BYTES - 1) / UdpMediaCodec.MAX_FRAG_BYTES
        if (fragCnt <= 0 || fragCnt > UdpMediaCodec.MAX_FRAGS) return false
        val fid = frameIdGen.incrementAndGet() and 0xFFFF
        var ok = true
        for (idx in 0 until fragCnt) {
            val start = idx * UdpMediaCodec.MAX_FRAG_BYTES
            val end = minOf(start + UdpMediaCodec.MAX_FRAG_BYTES, combined.size)
            val chunk = combined.copyOfRange(start, end)
            val pkt = UdpMediaCodec.encrypt(
                key, salt, UdpMediaCodec.KIND_VIDEO, nextSeq(), chunk,
                frameId = fid, fragIdx = idx, fragCnt = fragCnt, source = source,
            )
            if (!sendRaw(pkt)) ok = false
        }
        return ok
    }

    fun close() {
        if (closed.compareAndSet(false, true)) {
            try {
                socket?.close()
            } catch (_: Exception) {
            }
            socket = null
        }
    }
}
