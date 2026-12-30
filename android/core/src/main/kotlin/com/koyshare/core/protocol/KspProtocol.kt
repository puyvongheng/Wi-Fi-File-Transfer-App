package com.koyshare.core.protocol

import org.json.JSONObject
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * KSP/1.0 wire protocol constants and codec.
 * Byte-for-byte compatible with shared/protocol/PROTOCOL_SPEC.md and windows/network/protocol.py.
 */
object KspConstants {
    const val PROTOCOL_LABEL = "KSP/1.0"
    const val PROTOCOL_VERSION: Byte = 0x01
    val FRAME_MAGIC = byteArrayOf(0x4B, 0x53) // "KS"
    const val FRAME_HEADER_SIZE = 11
    const val CHUNK_HEADER_SIZE = 12
    const val MEDIA_AUDIO_HEADER_SIZE = 8
    const val MEDIA_VIDEO_HEADER_SIZE = 13
    const val DEFAULT_AUDIO_RATE_HZ = 16000
    const val DEFAULT_AUDIO_CHANNELS = 1
    const val VIDEO_SOURCE_CAMERA: Int = 1
    const val VIDEO_SOURCE_SCREEN: Int = 2
    const val MAX_FRAME_PAYLOAD_BYTES = 64 * 1024 * 1024
    const val DEFAULT_CHUNK_SIZE_BYTES = 512 * 1024
    const val MIN_CHUNK_SIZE_BYTES = 64 * 1024
    const val MAX_CHUNK_SIZE_BYTES = 4 * 1024 * 1024

    val DISCOVERY_MAGIC = byteArrayOf(0x4B, 0x4F, 0x59, 0x44) // "KOYD"
    const val DISCOVERY_VERSION: Byte = 0x01
    const val DISCOVERY_HEADER_SIZE = 8
    const val DISCOVERY_MULTICAST_IPV4 = "239.255.77.88"
    const val DISCOVERY_BROADCAST_IPV4 = "255.255.255.255"
    const val DEFAULT_TCP_PORT = 47890
    const val DEFAULT_UDP_PORT = 47891
    const val DEFAULT_QUIC_PORT = 47892
    const val MDNS_SERVICE_TYPE_NSD = "_koyshare._tcp."
    const val AUTH_CONTEXT_LABEL = "KSP1-AUTH"
    const val PART_FILE_SUFFIX = ".koypart"
    const val DISCOVERY_ANNOUNCE_INTERVAL_MS = 3_000L
    const val DISCOVERY_STALE_TIMEOUT_MS = 12_000L
}

enum class FrameType(val code: Byte) {
    HELLO(0x01),
    HELLO_ACK(0x02),
    TRANSFER_OFFER(0x03),
    TRANSFER_ACCEPT(0x04),
    TRANSFER_REJECT(0x05),
    FILE_START(0x06),
    FILE_CHUNK(0x07),
    FILE_END(0x08),
    FILE_ACK(0x09),
    TRANSFER_PAUSE(0x0A),
    TRANSFER_RESUME(0x0B),
    TRANSFER_CANCEL(0x0C),
    TRANSFER_COMPLETE(0x0D),
    PING(0x0E),
    PONG(0x0F),
    TEXT_MESSAGE(0x10),
    RESUME_QUERY(0x11),
    RESUME_STATE(0x12),
    GROUP_SYNC(0x13),
    PROFILE_SYNC(0x14),
    MESSAGE_RECEIPT(0x15),
    TYPING_INDICATOR(0x16),
    MESSAGE_DELETE(0x17),
    CALL_INVITE(0x20),
    CALL_ACCEPT(0x21),
    CALL_REJECT(0x22),
    CALL_END(0x23),
    CALL_STATE(0x24),
    MEDIA_AUDIO(0x25),
    MEDIA_VIDEO(0x26),
    ERROR(0x7F);

    companion object {
        fun fromCode(code: Byte): FrameType =
            entries.firstOrNull { it.code == code }
                ?: throw ProtocolException("Unknown frame type: 0x%02x".format(code))
    }
}

enum class BeaconType(val code: Byte) {
    ANNOUNCE(0x01),
    PROBE(0x02),
    BYE(0x03);

    companion object {
        fun fromCode(code: Byte): BeaconType =
            entries.firstOrNull { it.code == code }
                ?: throw ProtocolException("Unknown beacon type: 0x%02x".format(code))
    }
}

class ProtocolException(message: String, cause: Throwable? = null) : IOException(message, cause)

data class KspFrame(
    val type: FrameType,
    val payload: ByteArray,
    val sequence: Int = 0,
    val flags: Int = 0,
) {
    fun asJson(): JSONObject {
        if (payload.isEmpty()) return JSONObject()
        return JSONObject(payload.toString(Charsets.UTF_8))
    }
}

data class ChunkPayload(
    val itemIndex: Int,
    val offset: Long,
    val data: ByteArray,
)

data class MediaAudioPayload(
    val timestampMs: Long,
    val pcmBytes: ByteArray,
)

data class MediaVideoPayload(
    val timestampMs: Long,
    val source: Int,
    val width: Int,
    val height: Int,
    val jpegBytes: ByteArray,
)

object KspProtocol {
    fun encodeFrame(type: FrameType, payload: ByteArray, sequence: Int = 0, flags: Int = 0): ByteArray {
        if (payload.size > KspConstants.MAX_FRAME_PAYLOAD_BYTES) {
            throw ProtocolException("Payload size ${payload.size} exceeds max ${KspConstants.MAX_FRAME_PAYLOAD_BYTES}")
        }
        val buf = ByteBuffer.allocate(KspConstants.FRAME_HEADER_SIZE + payload.size)
            .order(ByteOrder.BIG_ENDIAN)
        buf.put(KspConstants.FRAME_MAGIC)
        buf.put(KspConstants.PROTOCOL_VERSION)
        buf.put(type.code)
        buf.put((flags and 0xFF).toByte())
        buf.putShort((sequence and 0xFFFF).toShort())
        buf.putInt(payload.size)
        buf.put(payload)
        return buf.array()
    }

    fun encodeJsonFrame(type: FrameType, json: JSONObject, sequence: Int = 0, flags: Int = 0): ByteArray =
        encodeFrame(type, json.toString().toByteArray(Charsets.UTF_8), sequence, flags)

    fun encodeChunkPayload(itemIndex: Int, offset: Long, data: ByteArray, dataLength: Int = data.size): ByteArray {
        val buf = ByteBuffer.allocate(KspConstants.CHUNK_HEADER_SIZE + dataLength)
            .order(ByteOrder.BIG_ENDIAN)
        buf.putInt(itemIndex)
        buf.putLong(offset)
        buf.put(data, 0, dataLength)
        return buf.array()
    }

    fun decodeChunkPayload(payload: ByteArray): ChunkPayload {
        if (payload.size < KspConstants.CHUNK_HEADER_SIZE) {
            throw ProtocolException("FILE_CHUNK payload too short: ${payload.size}")
        }
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN)
        val itemIndex = buf.int
        val offset = buf.long
        val data = ByteArray(payload.size - KspConstants.CHUNK_HEADER_SIZE)
        buf.get(data)
        return ChunkPayload(itemIndex, offset, data)
    }

    fun encodeMediaAudio(timestampMs: Long, pcmBytes: ByteArray, length: Int = pcmBytes.size): ByteArray {
        val buf = ByteBuffer.allocate(KspConstants.MEDIA_AUDIO_HEADER_SIZE + length)
            .order(ByteOrder.BIG_ENDIAN)
        buf.putLong(timestampMs)
        buf.put(pcmBytes, 0, length)
        return buf.array()
    }

    fun decodeMediaAudio(payload: ByteArray): MediaAudioPayload {
        if (payload.size < KspConstants.MEDIA_AUDIO_HEADER_SIZE) {
            throw ProtocolException("MEDIA_AUDIO payload too short: ${payload.size}")
        }
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN)
        val ts = buf.long
        val pcm = ByteArray(payload.size - KspConstants.MEDIA_AUDIO_HEADER_SIZE)
        buf.get(pcm)
        return MediaAudioPayload(ts, pcm)
    }

    fun encodeMediaVideo(
        timestampMs: Long,
        source: Int,
        width: Int,
        height: Int,
        jpegBytes: ByteArray,
    ): ByteArray {
        val buf = ByteBuffer.allocate(KspConstants.MEDIA_VIDEO_HEADER_SIZE + jpegBytes.size)
            .order(ByteOrder.BIG_ENDIAN)
        buf.putLong(timestampMs)
        buf.put((source and 0xFF).toByte())
        buf.putShort((width and 0xFFFF).toShort())
        buf.putShort((height and 0xFFFF).toShort())
        buf.put(jpegBytes)
        return buf.array()
    }

    fun decodeMediaVideo(payload: ByteArray): MediaVideoPayload {
        if (payload.size < KspConstants.MEDIA_VIDEO_HEADER_SIZE) {
            throw ProtocolException("MEDIA_VIDEO payload too short: ${payload.size}")
        }
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN)
        val ts = buf.long
        val src = buf.get().toInt() and 0xFF
        val width = buf.short.toInt() and 0xFFFF
        val height = buf.short.toInt() and 0xFFFF
        val jpeg = ByteArray(payload.size - KspConstants.MEDIA_VIDEO_HEADER_SIZE)
        buf.get(jpeg)
        return MediaVideoPayload(ts, src, width, height, jpeg)
    }

    fun decodeFrame(raw: ByteArray): KspFrame {
        if (raw.size < KspConstants.FRAME_HEADER_SIZE) {
            throw ProtocolException("Truncated frame header")
        }
        val header = ByteBuffer.wrap(raw, 0, KspConstants.FRAME_HEADER_SIZE).order(ByteOrder.BIG_ENDIAN)
        val m0 = header.get()
        val m1 = header.get()
        if (m0 != KspConstants.FRAME_MAGIC[0] || m1 != KspConstants.FRAME_MAGIC[1]) {
            throw ProtocolException("Invalid frame magic")
        }
        val version = header.get()
        if (version != KspConstants.PROTOCOL_VERSION) {
            throw ProtocolException("Unsupported protocol version: $version")
        }
        val type = FrameType.fromCode(header.get())
        val flags = header.get().toInt() and 0xFF
        val sequence = header.short.toInt() and 0xFFFF
        val length = header.int
        if (length < 0 || length > KspConstants.MAX_FRAME_PAYLOAD_BYTES) {
            throw ProtocolException("Invalid payload length: $length")
        }
        if (raw.size < KspConstants.FRAME_HEADER_SIZE + length) {
            throw ProtocolException("Truncated frame payload")
        }
        val payload = raw.copyOfRange(KspConstants.FRAME_HEADER_SIZE, KspConstants.FRAME_HEADER_SIZE + length)
        return KspFrame(type, payload, sequence, flags)
    }

    fun readFrame(input: InputStream): KspFrame {
        val din = if (input is DataInputStream) input else DataInputStream(input)
        val headerBytes = ByteArray(KspConstants.FRAME_HEADER_SIZE)
        din.readFully(headerBytes)
        val header = ByteBuffer.wrap(headerBytes).order(ByteOrder.BIG_ENDIAN)
        val m0 = header.get()
        val m1 = header.get()
        if (m0 != KspConstants.FRAME_MAGIC[0] || m1 != KspConstants.FRAME_MAGIC[1]) {
            throw ProtocolException("Invalid frame magic")
        }
        val version = header.get()
        if (version != KspConstants.PROTOCOL_VERSION) {
            throw ProtocolException("Unsupported protocol version: $version")
        }
        val type = FrameType.fromCode(header.get())
        val flags = header.get().toInt() and 0xFF
        val sequence = header.short.toInt() and 0xFFFF
        val length = header.int
        if (length < 0 || length > KspConstants.MAX_FRAME_PAYLOAD_BYTES) {
            throw ProtocolException("Invalid payload length: $length")
        }
        val payload = ByteArray(length)
        if (length > 0) {
            try {
                din.readFully(payload)
            } catch (e: EOFException) {
                throw ProtocolException("Unexpected EOF while reading frame payload", e)
            }
        }
        return KspFrame(type, payload, sequence, flags)
    }

    fun encodeUdpBeacon(type: BeaconType, payload: JSONObject): ByteArray {
        val body = payload.toString().toByteArray(Charsets.UTF_8)
        if (body.size > 65500) {
            throw ProtocolException("UDP beacon too large: ${body.size}")
        }
        val buf = ByteBuffer.allocate(KspConstants.DISCOVERY_HEADER_SIZE + body.size)
            .order(ByteOrder.BIG_ENDIAN)
        buf.put(KspConstants.DISCOVERY_MAGIC)
        buf.put(KspConstants.DISCOVERY_VERSION)
        buf.put(type.code)
        buf.putShort(body.size.toShort())
        buf.put(body)
        return buf.array()
    }

    fun decodeUdpBeacon(packet: ByteArray, length: Int = packet.size): Pair<BeaconType, JSONObject> {
        if (length < KspConstants.DISCOVERY_HEADER_SIZE) {
            throw ProtocolException("UDP beacon too short")
        }
        val buf = ByteBuffer.wrap(packet, 0, length).order(ByteOrder.BIG_ENDIAN)
        for (i in 0 until 4) {
            if (buf.get() != KspConstants.DISCOVERY_MAGIC[i]) {
                throw ProtocolException("Invalid UDP beacon magic")
            }
        }
        val version = buf.get()
        if (version != KspConstants.DISCOVERY_VERSION) {
            throw ProtocolException("Unsupported UDP beacon version: $version")
        }
        val btype = BeaconType.fromCode(buf.get())
        val jsonLen = buf.short.toInt() and 0xFFFF
        if (KspConstants.DISCOVERY_HEADER_SIZE + jsonLen > length) {
            throw ProtocolException("Truncated UDP beacon JSON")
        }
        val jsonText = String(packet, KspConstants.DISCOVERY_HEADER_SIZE, jsonLen, Charsets.UTF_8)
        return btype to JSONObject(jsonText)
    }
}
