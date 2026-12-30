package com.koyshare.core

import com.koyshare.core.protocol.BeaconType
import com.koyshare.core.protocol.FrameType
import com.koyshare.core.protocol.KspProtocol
import com.koyshare.core.security.DeviceIdentity
import com.koyshare.core.security.PathSanitizer
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File

class ProtocolVectorTest {
    private fun loadVectors(): JSONObject {
        val candidates = listOf(
            File("../../shared/protocol/test_vectors.json"),
            File("../shared/protocol/test_vectors.json"),
            File("shared/protocol/test_vectors.json"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate shared/protocol/test_vectors.json from ${File(".").absolutePath}")
        return JSONObject(file.readText(Charsets.UTF_8))
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    @Test
    fun goldenFramesDecodeAndMatchBytes() {
        val vectors = loadVectors()
        val frames = vectors.getJSONArray("frames")
        for (i in 0 until frames.length()) {
            val v = frames.getJSONObject(i)
            val name = v.getString("name")
            val hex = v.getString("frame_hex")
            val raw = DeviceIdentity.hexToBytes(hex)
            val decoded = KspProtocol.decodeFrame(raw)
            val streamDecoded = KspProtocol.readFrame(ByteArrayInputStream(raw))

            assertEquals("$name type", v.getInt("frame_type"), decoded.type.code.toInt())
            assertEquals("$name flags", v.getInt("flags"), decoded.flags)
            assertEquals("$name seq", v.getInt("sequence"), decoded.sequence)
            assertEquals("$name stream seq", decoded.sequence, streamDecoded.sequence)

            when (decoded.type) {
                FrameType.FILE_CHUNK -> {
                    val chunk = KspProtocol.decodeChunkPayload(decoded.payload)
                    assertEquals("$name itemIndex", v.getInt("item_index"), chunk.itemIndex)
                    assertEquals("$name offset", v.getLong("offset"), chunk.offset)
                    assertEquals("$name data", v.getString("data_hex"), chunk.data.toHex())
                    val reEncodedPayload = KspProtocol.encodeChunkPayload(chunk.itemIndex, chunk.offset, chunk.data)
                    val reEncoded = KspProtocol.encodeFrame(decoded.type, reEncodedPayload, decoded.sequence, decoded.flags)
                    assertEquals("$name roundtrip", hex, reEncoded.toHex())
                }
                FrameType.MEDIA_AUDIO -> {
                    val audio = KspProtocol.decodeMediaAudio(decoded.payload)
                    assertEquals("$name ts", v.getLong("timestamp_ms"), audio.timestampMs)
                    assertEquals("$name pcm", v.getString("pcm_hex"), audio.pcmBytes.toHex())
                    val reEncoded = KspProtocol.encodeFrame(
                        decoded.type,
                        KspProtocol.encodeMediaAudio(audio.timestampMs, audio.pcmBytes),
                        decoded.sequence,
                        decoded.flags,
                    )
                    assertEquals("$name roundtrip", hex, reEncoded.toHex())
                }
                FrameType.MEDIA_VIDEO -> {
                    val video = KspProtocol.decodeMediaVideo(decoded.payload)
                    assertEquals("$name ts", v.getLong("timestamp_ms"), video.timestampMs)
                    assertEquals("$name src", v.getInt("source"), video.source)
                    assertEquals("$name width", v.getInt("width"), video.width)
                    assertEquals("$name height", v.getInt("height"), video.height)
                    assertEquals("$name jpeg", v.getString("jpeg_hex"), video.jpegBytes.toHex())
                    val reEncoded = KspProtocol.encodeFrame(
                        decoded.type,
                        KspProtocol.encodeMediaVideo(video.timestampMs, video.source, video.width, video.height, video.jpegBytes),
                        decoded.sequence,
                        decoded.flags,
                    )
                    assertEquals("$name roundtrip", hex, reEncoded.toHex())
                }
                else -> {
                    val expectedUtf8 = v.getString("payload_utf8")
                    assertEquals("$name utf8", expectedUtf8, decoded.payload.toString(Charsets.UTF_8))
                    val reEncoded = KspProtocol.encodeFrame(decoded.type, decoded.payload, decoded.sequence, decoded.flags)
                    assertEquals("$name roundtrip", hex, reEncoded.toHex())
                }
            }
        }
    }

    @Test
    fun goldenUdpBeaconDecodes() {
        val vectors = loadVectors()
        val beacons = vectors.getJSONArray("udp_beacons")
        for (i in 0 until beacons.length()) {
            val v = beacons.getJSONObject(i)
            val raw = DeviceIdentity.hexToBytes(v.getString("packet_hex"))
            val (btype, payload) = KspProtocol.decodeUdpBeacon(raw)
            assertEquals(BeaconType.ANNOUNCE, btype)
            assertEquals("Studio-PC", payload.getString("name"))
            assertEquals(47890, payload.getInt("port"))
        }
    }

    @Test
    fun pathValidationMatchesVectors() {
        val vectors = loadVectors().getJSONObject("path_validation")
        val valid = vectors.getJSONArray("valid")
        for (i in 0 until valid.length()) {
            val p = valid.getString(i)
            assertEquals(p, PathSanitizer.sanitizeRelativePath(p))
        }
        val invalid = vectors.getJSONArray("invalid")
        for (i in 0 until invalid.length()) {
            val p = invalid.getString(i)
            try {
                PathSanitizer.sanitizeRelativePath(p)
                fail("Expected SecurityException for invalid path: $p")
            } catch (_: SecurityException) {
                // Expected
            }
        }
    }

    @Test
    fun selfSignedEcdsaIdentityAndMutualAuthWork() {
        val server = DeviceIdentity.generate("server-001")
        val client = DeviceIdentity.generate("client-001")
        val nonce = DeviceIdentity.generateNonce(32)
        val sig = client.signClientAuth(server.certDer, nonce)
        val nonceHex = nonce.toHex()

        val verifiedFp = DeviceIdentity.verifyClientAuth(
            serverCertDer = server.certDer,
            clientCertDerB64 = client.certDerBase64,
            clientNonceHex = nonceHex,
            authSignatureB64 = sig,
            claimedFingerprint = client.fingerprint,
        )
        assertEquals(64, verifiedFp.length)
        assertEquals(client.fingerprint, verifiedFp)

        // Tampered server cert must fail verification
        val otherServer = DeviceIdentity.generate("server-002")
        try {
            DeviceIdentity.verifyClientAuth(
                otherServer.certDer,
                client.certDerBase64,
                nonceHex,
                sig,
                client.fingerprint,
            )
            fail("Expected SecurityException on mismatched server cert binding")
        } catch (_: SecurityException) {
            assertTrue(true)
        }
    }

    @Test
    fun uniqueFilenameNeverOverwrites() {
        val tmp = File(System.getProperty("java.io.tmpdir"), "koy_test_dup_${System.nanoTime()}").apply { mkdirs() }
        try {
            val orig = File(tmp, "report.pdf").apply { writeText("v0") }
            val u1 = PathSanitizer.uniqueDestinationFile(orig)
            assertEquals("report (1).pdf", u1.name)
            u1.writeText("v1")
            val u2 = PathSanitizer.uniqueDestinationFile(orig)
            assertEquals("report (2).pdf", u2.name)
            assertArrayEquals("v0".toByteArray(), orig.readBytes())
        } finally {
            tmp.deleteRecursively()
        }
    }
}
