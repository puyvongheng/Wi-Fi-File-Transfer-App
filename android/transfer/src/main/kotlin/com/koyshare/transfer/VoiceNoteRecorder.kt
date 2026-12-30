package com.koyshare.transfer

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.koyshare.core.protocol.KspConstants
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Records 16 kHz 16-bit mono PCM voice notes into standard RIFF/WAVE (.wav) files.
 */
class VoiceNoteRecorder(private val context: Context) {
    private val recording = AtomicBoolean(false)
    private var thread: Thread? = null
    private var pcmOut: ByteArrayOutputStream? = null

    val isRecording: Boolean get() = recording.get()

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (!recording.compareAndSet(false, true)) return true
        val sampleRate = KspConstants.DEFAULT_AUDIO_RATE_HZ
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(3200)

        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf,
            )
        } catch (_: Exception) {
            recording.set(false)
            return false
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            recording.set(false)
            return false
        }

        val out = ByteArrayOutputStream()
        pcmOut = out
        thread = Thread {
            val buf = ByteArray(1280)
            try {
                recorder.startRecording()
                while (recording.get()) {
                    val read = recorder.read(buf, 0, buf.size)
                    if (read > 0) {
                        synchronized(out) { out.write(buf, 0, read) }
                    }
                }
            } catch (_: Exception) {
            } finally {
                try {
                    recorder.stop()
                } catch (_: Exception) {
                }
                recorder.release()
            }
        }.apply { start() }
        return true
    }

    fun stopAndSave(): File? {
        if (!recording.compareAndSet(true, false)) return null
        try {
            thread?.join(1500)
        } catch (_: Exception) {
        }
        thread = null
        val raw = pcmOut?.let { synchronized(it) { it.toByteArray() } } ?: return null
        pcmOut = null
        if (raw.size < 1600) return null

        val dir = File(context.cacheDir, "voice_notes").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outFile = File(dir, "voice_$stamp.wav")
        writeWavFile(outFile, raw, KspConstants.DEFAULT_AUDIO_RATE_HZ)
        return outFile
    }

    private fun writeWavFile(file: File, pcmData: ByteArray, sampleRate: Int) {
        val totalDataLen = pcmData.size + 36
        val byteRate = sampleRate * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(totalDataLen)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM chunk size
            putShort(1) // PCM format
            putShort(1) // mono
            putInt(sampleRate)
            putInt(byteRate)
            putShort(2) // block align
            putShort(16) // bits per sample
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcmData.size)
        }.array()
        FileOutputStream(file).use {
            it.write(header)
            it.write(pcmData)
        }
    }
}
