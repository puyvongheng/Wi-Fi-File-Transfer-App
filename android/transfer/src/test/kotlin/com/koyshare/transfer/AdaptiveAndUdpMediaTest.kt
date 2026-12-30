package com.koyshare.transfer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.security.SecureRandom

class AdaptiveAndUdpMediaTest {

    @Test
    fun adaptiveControllerDowngradesAndAppliesHysteresis() {
        val ctrl = AdaptiveCallController(networkMode = "online", qualityMode = "auto")
        assertEquals("480p20", ctrl.currentProfile.name)

        // Fast downgrade
        assertEquals("360p12", ctrl.updateMetrics(rttMs = 190.0, lossPct = 1.0).name)
        assertEquals("240p6", ctrl.updateMetrics(rttMs = 420.0, lossPct = 2.0).name)

        // Upgrade requires 3 consecutive healthy windows
        assertEquals("240p6", ctrl.updateMetrics(rttMs = 20.0, lossPct = 0.0).name)
        assertEquals("240p6", ctrl.updateMetrics(rttMs = 20.0, lossPct = 0.0).name)
        assertEquals("360p12", ctrl.updateMetrics(rttMs = 20.0, lossPct = 0.0).name)

        // Manual lock
        ctrl.setQualityMode("720p30")
        assertEquals("720p30", ctrl.updateMetrics(rttMs = 500.0, lossPct = 30.0).name)
        ctrl.setQualityMode("audio_only")
        assertEquals(false, ctrl.currentProfile.videoEnabled)
    }

    @Test
    fun udpCodecEncryptDecryptAndTamperReject() {
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val salt = ByteArray(4).also { SecureRandom().nextBytes(it) }
        val payload = "koy-audio-pcm".toByteArray()

        val raw = UdpMediaCodec.encrypt(key, salt, UdpMediaCodec.KIND_AUDIO, 42L, payload)
        val dec = UdpMediaCodec.decrypt(key, raw)
        assertNotNull(dec)
        assertEquals(UdpMediaCodec.KIND_AUDIO, dec!!.kind)
        assertEquals(42L, dec.seq)
        assertArrayEquals(payload, dec.payload)

        // Flip header bit -> AAD check rejects packet
        val tampered = raw.copyOf()
        tampered[2] = (tampered[2].toInt() xor 0x01).toByte()
        assertNull(UdpMediaCodec.decrypt(key, tampered))

        // Wrong key -> rejects packet
        val wrongKey = ByteArray(32).also { SecureRandom().nextBytes(it) }
        assertNull(UdpMediaCodec.decrypt(wrongKey, raw))
    }

    @Test
    fun videoReassemblerHandlesOutOfOrderFragments() {
        val reassembler = UdpVideoReassembler()
        val f0 = byteArrayOf(0x05, 0x00, 0x02, 0xD0.toByte(), 0xAA.toByte(), 0xBB.toByte()) // 1280x720 + 2B
        val f1 = byteArrayOf(0xCC.toByte(), 0xDD.toByte(), 0xEE.toByte())

        assertNull(reassembler.addFragment(frameId = 9, fragIdx = 1, fragCnt = 2, source = 1, data = f1, nowMs = 100L))
        val out = reassembler.addFragment(frameId = 9, fragIdx = 0, fragCnt = 2, source = 1, data = f0, nowMs = 120L)
        assertNotNull(out)
        assertEquals(1, out!!.source)
        assertEquals(1280, out.width)
        assertEquals(720, out.height)
        assertArrayEquals(byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0xDD.toByte(), 0xEE.toByte()), out.jpeg)
    }

    @Test
    fun yuv420ToNv21HandlesPaddedRowStrideAndSemiPlanarChroma() {
        val w = 4
        val h = 4
        val yRowStride = 6 // 2 bytes row padding per row
        val yArr = ByteArray(h * yRowStride)
        for (r in 0 until h) {
            for (c in 0 until w) {
                yArr[r * yRowStride + c] = (r * 10 + c).toByte()
            }
            yArr[r * yRowStride + 4] = 0x7F.toByte() // padding
            yArr[r * yRowStride + 5] = 0x7F.toByte() // padding
        }
        // Semi-planar UV (pixelStride = 2) with padded rowStride = 6
        val uvRowStride = 6
        val uArr = ByteArray(2 * uvRowStride)
        val vArr = ByteArray(2 * uvRowStride)
        for (r in 0 until 2) {
            for (c in 0 until 2) {
                uArr[r * uvRowStride + c * 2] = (100 + r * 2 + c).toByte()
                vArr[r * uvRowStride + c * 2] = (200 + r * 2 + c).toByte()
            }
        }

        val nv21 = CallEngine.convertYuv420ToNv21(
            width = w,
            height = h,
            yBuf = java.nio.ByteBuffer.wrap(yArr),
            yRowStride = yRowStride,
            yPixelStride = 1,
            uBuf = java.nio.ByteBuffer.wrap(uArr),
            uRowStride = uvRowStride,
            uPixelStride = 2,
            vBuf = java.nio.ByteBuffer.wrap(vArr),
            vRowStride = uvRowStride,
            vPixelStride = 2,
        )

        assertEquals(w * h * 3 / 2, nv21.size)
        // First row Y and last row Y have no padding bytes mixed in
        assertEquals(0.toByte(), nv21[0])
        assertEquals(3.toByte(), nv21[3])
        assertEquals(10.toByte(), nv21[4])
        assertEquals(33.toByte(), nv21[15])
        // Chroma plane is V,U interleaved (NV21)
        assertEquals(200.toByte(), nv21[16])
        assertEquals(100.toByte(), nv21[17])
        assertEquals(201.toByte(), nv21[18])
        assertEquals(101.toByte(), nv21[19])
        assertEquals(202.toByte(), nv21[20])
        assertEquals(102.toByte(), nv21[21])
        assertEquals(203.toByte(), nv21[22])
        assertEquals(103.toByte(), nv21[23])
    }

    @Test
    fun yuv420ToNv21HandlesPlanarChroma() {
        val w = 2
        val h = 2
        val yBuf = java.nio.ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4))
        val uBuf = java.nio.ByteBuffer.wrap(byteArrayOf(50.toByte()))
        val vBuf = java.nio.ByteBuffer.wrap(byteArrayOf(90.toByte()))

        val nv21 = CallEngine.convertYuv420ToNv21(
            width = w,
            height = h,
            yBuf = yBuf,
            yRowStride = 2,
            yPixelStride = 1,
            uBuf = uBuf,
            uRowStride = 1,
            uPixelStride = 1,
            vBuf = vBuf,
            vRowStride = 1,
            vPixelStride = 1,
        )
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 90.toByte(), 50.toByte()), nv21)
    }
}
