package com.koyshare.transfer

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.Image
import android.media.ImageReader
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.util.Base64
import android.util.Log
import android.util.Size
import androidx.core.content.ContextCompat
import com.koyshare.core.config.AppSettings
import com.koyshare.core.model.DiscoveredDevice
import com.koyshare.core.protocol.FrameType
import com.koyshare.core.protocol.KspConstants
import com.koyshare.core.protocol.KspProtocol
import com.koyshare.database.DeviceEntity
import com.koyshare.network.KspConnection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

enum class CallPhase { IDLE, OUTGOING, INCOMING, ACTIVE }

data class CallUiState(
    val phase: CallPhase = CallPhase.IDLE,
    val callId: String = "",
    val peerName: String = "",
    val mode: String = "audio", // audio | video | screen
    val micMuted: Boolean = false,
    val videoSource: String = "none", // none | camera | screen
    val remoteVideoSource: String = "none",
    val remoteMuted: Boolean = false,
    val durationSec: Int = 0,
    val remoteFrame: Bitmap? = null,
    val localFrame: Bitmap? = null,
    val useFrontCamera: Boolean = true,
    val transportMode: String = "TLS", // "UDP" | "TLS"
    val qualityMode: String = "auto", // "auto" | "720p30" | "480p20" | "360p12" | "audio_only"
    val activeProfileLabel: String = "480p@20",
    val rttMs: Int = 0,
    val packetLossPct: Float = 0f,
    val networkMode: String = "local",
)

/**
 * Full-duplex TLS 1.3 / AES-256-GCM UDP voice call, video call (Camera2), and screen share (MediaProjection) engine
 * with adaptive resolution/FPS/quality for both LAN and WAN/Overlay VPN calls.
 */
class CallEngine(
    context: Context,
    private val settings: AppSettings,
    private val connectAndHello: suspend (DiscoveredDevice) -> KspConnection,
    private val onCallFinished: ((peerId: String, direction: String, mode: String, durationSec: Int) -> Unit)? = null,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(CallUiState())
    val state: StateFlow<CallUiState> = _state.asStateFlow()

    private var activePeerId: String = ""
    private var activeDirection: String = "outgoing"
    private var activeConn: KspConnection? = null
    private var udpChannel: UdpMediaChannel? = null
    private var adaptive: AdaptiveCallController = AdaptiveCallController(settings.networkMode, settings.callQualityMode)
    @Volatile
    private var queueDrops = 0
    @Volatile
    private var tlsRttMs = 0.0
    private var incomingDecision: CompletableDeferred<Boolean>? = null
    private var sendJob: Job? = null
    private var recvJob: Job? = null
    private var timerJob: Job? = null
    private var probeJob: Job? = null
    private val active = AtomicBoolean(false)

    private val audioOut = Channel<ByteArray>(capacity = 8)
    private val videoOut = Channel<Triple<Int, Pair<Int, Int>, ByteArray>>(capacity = 2)

    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var audioRecThread: Thread? = null

    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var cameraSession: CameraCaptureSession? = null
    private var cameraReader: ImageReader? = null

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var screenReader: ImageReader? = null
    private var lastFrameEmitMs = 0L

    private fun maybeStartUdp(key: ByteArray): UdpMediaChannel? {
        if (!settings.preferUdpMedia) return null
        return try {
            UdpMediaChannel(key = key, preferredPort = settings.udpMediaPort).also { it.start() }
        } catch (e: Exception) {
            Log.w(TAG, "UDP media bind failed; falling back to TLS", e)
            null
        }
    }

    private fun pushTelemetry() {
        val udp = udpChannel
        val (udpActive, udpRtt, lossPct) = udp?.getStats() ?: Triple(false, 0.0, 0.0)
        val prof = adaptive.currentProfile
        val rtt = if (udpActive && udpRtt > 0.0) udpRtt else tlsRttMs
        _state.value = _state.value.copy(
            transportMode = if (udpActive) "UDP" else "TLS",
            qualityMode = adaptive.qualityMode,
            activeProfileLabel = prof.shortLabel,
            rttMs = rtt.toInt().coerceAtLeast(0),
            packetLossPct = lossPct.toFloat().coerceIn(0f, 100f),
            networkMode = adaptive.networkMode,
        )
    }

    fun setCallQualityMode(mode: String) {
        settings.callQualityMode = mode
        val prof = adaptive.setQualityMode(mode)
        _state.value = _state.value.copy(
            qualityMode = adaptive.qualityMode,
            activeProfileLabel = prof.shortLabel,
        )
    }

    fun startCall(peer: DiscoveredDevice, mode: String = "audio") {
        if (active.get()) endCall("Replaced")
        val callId = UUID.randomUUID().toString()
        val netMode = settings.networkMode
        val qMode = settings.callQualityMode
        adaptive = AdaptiveCallController(netMode, qMode)
        activePeerId = peer.id
        activeDirection = "outgoing"
        _state.value = CallUiState(
            phase = CallPhase.OUTGOING,
            callId = callId,
            peerName = peer.name,
            mode = mode,
            networkMode = netMode,
            qualityMode = qMode,
            activeProfileLabel = adaptive.currentProfile.shortLabel,
        )
        CallForegroundService.start(appContext, includeProjection = (mode == "screen"))

        scope.launch {
            var conn: KspConnection? = null
            var udp: UdpMediaChannel? = null
            try {
                conn = connectAndHello(peer)
                activeConn = conn
                val udpKey = ByteArray(32).also { SecureRandom().nextBytes(it) }
                udp = maybeStartUdp(udpKey)
                val invite = JSONObject().apply {
                    put("call_id", callId)
                    put("mode", mode)
                    put("audio_rate", KspConstants.DEFAULT_AUDIO_RATE_HZ)
                    put("audio_channels", KspConstants.DEFAULT_AUDIO_CHANNELS)
                    put("network_mode", netMode)
                    put("quality_profile", qMode)
                    if (udp != null && udp.boundPort > 0) {
                        put("udp_port", udp.boundPort)
                        put("udp_key_b64", Base64.encodeToString(udpKey, Base64.NO_WRAP))
                    }
                }
                conn.sendJson(FrameType.CALL_INVITE, invite)
                val resp = conn.recvFrame()
                if (resp.type != FrameType.CALL_ACCEPT) {
                    udp?.close()
                    cleanup("Declined")
                    return@launch
                }
                val acc = resp.asJson()
                val peerUdpPort = acc.optInt("udp_port", 0)
                if (udp != null && peerUdpPort > 0) {
                    udp.setPeer(peer.host, peerUdpPort)
                    udpChannel = udp
                } else {
                    udp?.close()
                }
                startActiveSession(conn, callId, peer.name, mode)
            } catch (e: Exception) {
                udp?.close()
                Log.w(TAG, "Outgoing call failed", e)
                cleanup(e.message ?: "Call failed")
            }
        }
    }

    suspend fun handleIncomingCall(conn: KspConnection, sender: DeviceEntity, invite: JSONObject) {
        val callId = invite.optString("call_id", UUID.randomUUID().toString())
        val mode = invite.optString("mode", "audio")
        if (active.get()) {
            conn.sendJson(FrameType.CALL_REJECT, JSONObject().put("call_id", callId).put("reason", "Busy"))
            return
        }

        val netMode = if (invite.optString("network_mode") == "online") "online" else settings.networkMode
        adaptive = AdaptiveCallController(netMode, settings.callQualityMode)
        val decision = CompletableDeferred<Boolean>()
        incomingDecision = decision
        activePeerId = sender.id
        activeDirection = "incoming"
        _state.value = CallUiState(
            phase = CallPhase.INCOMING,
            callId = callId,
            peerName = sender.deviceName,
            mode = mode,
            networkMode = netMode,
            qualityMode = settings.callQualityMode,
            activeProfileLabel = adaptive.currentProfile.shortLabel,
        )

        val accepted = decision.await()
        incomingDecision = null
        if (!accepted) {
            conn.sendJson(FrameType.CALL_REJECT, JSONObject().put("call_id", callId).put("reason", "Declined"))
            cleanup("Declined")
            return
        }

        var udp: UdpMediaChannel? = null
        val callerUdpPort = invite.optInt("udp_port", 0)
        val callerKeyB64 = invite.optString("udp_key_b64", "")
        if (callerUdpPort > 0 && callerKeyB64.isNotBlank() && settings.preferUdpMedia) {
            try {
                val keyBytes = Base64.decode(callerKeyB64, Base64.DEFAULT)
                if (keyBytes.size == 32) {
                    udp = maybeStartUdp(keyBytes)
                    udp?.setPeer(sender.networkAddress, callerUdpPort)
                    udpChannel = udp
                }
            } catch (_: Exception) {
                udp?.close()
                udp = null
            }
        }

        CallForegroundService.start(appContext, includeProjection = false)
        conn.sendJson(
            FrameType.CALL_ACCEPT,
            JSONObject().apply {
                put("call_id", callId)
                put("mode", mode)
                put("audio_rate", KspConstants.DEFAULT_AUDIO_RATE_HZ)
                put("audio_channels", KspConstants.DEFAULT_AUDIO_CHANNELS)
                put("network_mode", netMode)
                if (udp != null && udp.boundPort > 0) {
                    put("udp_port", udp.boundPort)
                }
            },
        )
        activeConn = conn
        startActiveSession(conn, callId, sender.deviceName, mode)
    }

    fun acceptIncoming() {
        incomingDecision?.complete(true)
    }

    fun rejectIncoming() {
        incomingDecision?.complete(false)
    }

    private suspend fun startActiveSession(conn: KspConnection, callId: String, peerName: String, mode: String) {
        active.set(true)
        udpChannel?.let { udp ->
            udp.onAudio = { pcm ->
                try {
                    audioTrack?.write(pcm, 0, pcm.size)
                } catch (_: Exception) {
                }
            }
            udp.onVideo = { src, _, _, jpeg ->
                val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
                if (bmp != null) {
                    _state.value = _state.value.copy(
                        remoteFrame = bmp,
                        remoteVideoSource = if (src == KspConstants.VIDEO_SOURCE_SCREEN) "screen" else "camera",
                    )
                }
            }
            udp.sendProbe()
        }
        _state.value = _state.value.copy(
            phase = CallPhase.ACTIVE,
            callId = callId,
            peerName = peerName,
            mode = mode,
            durationSec = 0,
        )
        pushTelemetry()
        startAudioIO()
        if (mode == "video") startCamera()

        timerJob = scope.launch {
            while (isActive && active.get()) {
                delay(1000)
                _state.value = _state.value.copy(durationSec = _state.value.durationSec + 1)
            }
        }

        probeJob = scope.launch {
            var tick = 0
            while (isActive && active.get() && !conn.isClosed) {
                delay(1000)
                tick += 1
                udpChannel?.sendProbe()
                if (tick % 2 == 0) {
                    try {
                        conn.sendJson(FrameType.PING, JSONObject().put("ts_mono_ms", System.nanoTime() / 1_000_000L))
                    } catch (_: Exception) {
                    }
                    val (udpActive, udpRtt, lossPct) = udpChannel?.getStats() ?: Triple(false, 0.0, 0.0)
                    val rtt = if (udpActive && udpRtt > 0.0) udpRtt else tlsRttMs
                    val drops = queueDrops
                    queueDrops = 0
                    adaptive.updateMetrics(rtt, lossPct, drops)
                    pushTelemetry()
                }
            }
        }

        sendJob = scope.launch {
            while (isActive && active.get() && !conn.isClosed) {
                var didWork = false
                audioOut.tryReceive().getOrNull()?.let { pcm ->
                    val udp = udpChannel
                    if (udp != null && udp.isActive) {
                        udp.sendAudio(pcm)
                    } else {
                        conn.sendRaw(
                            FrameType.MEDIA_AUDIO,
                            KspProtocol.encodeMediaAudio(System.currentTimeMillis(), pcm),
                        )
                    }
                    didWork = true
                }
                videoOut.tryReceive().getOrNull()?.let { (src, wh, jpeg) ->
                    val udp = udpChannel
                    if (udp != null && udp.isActive) {
                        udp.sendVideo(src, wh.first, wh.second, jpeg)
                    } else {
                        conn.sendRaw(
                            FrameType.MEDIA_VIDEO,
                            KspProtocol.encodeMediaVideo(System.currentTimeMillis(), src, wh.first, wh.second, jpeg),
                        )
                    }
                    didWork = true
                }
                if (!didWork) delay(10)
            }
        }

        recvJob = scope.launch {
            try {
                while (isActive && active.get() && !conn.isClosed) {
                    val frame = conn.recvFrame()
                    when (frame.type) {
                        FrameType.MEDIA_AUDIO -> {
                            val audio = KspProtocol.decodeMediaAudio(frame.payload)
                            try {
                                audioTrack?.write(audio.pcmBytes, 0, audio.pcmBytes.size)
                            } catch (_: Exception) {
                            }
                        }
                        FrameType.MEDIA_VIDEO -> {
                            val video = KspProtocol.decodeMediaVideo(frame.payload)
                            val bmp = BitmapFactory.decodeByteArray(video.jpegBytes, 0, video.jpegBytes.size)
                            if (bmp != null) {
                                _state.value = _state.value.copy(
                                    remoteFrame = bmp,
                                    remoteVideoSource = if (video.source == KspConstants.VIDEO_SOURCE_SCREEN) "screen" else "camera",
                                )
                            }
                        }
                        FrameType.CALL_STATE -> {
                            val obj = frame.asJson()
                            _state.value = _state.value.copy(
                                remoteMuted = obj.optBoolean("mic_muted", false),
                                remoteVideoSource = obj.optString("video_source", "none"),
                            )
                        }
                        FrameType.CALL_END, FrameType.CALL_REJECT -> break
                        FrameType.PING -> conn.sendJson(FrameType.PONG, frame.asJson())
                        FrameType.PONG -> {
                            val sent = frame.asJson().optLong("ts_mono_ms", 0L)
                            val now = System.nanoTime() / 1_000_000L
                            if (sent > 0L && now >= sent) {
                                val sample = (now - sent).toDouble()
                                tlsRttMs = if (tlsRttMs <= 0.0) sample else (0.3 * sample + 0.7 * tlsRttMs)
                            }
                        }
                        else -> Unit
                    }
                }
            } catch (_: Exception) {
            } finally {
                cleanup("Ended")
            }
        }
        recvJob?.join()
    }

    fun toggleMute() {
        val next = !_state.value.micMuted
        _state.value = _state.value.copy(micMuted = next)
        pushCallState()
    }

    fun toggleCamera() {
        if (_state.value.videoSource == "camera") {
            stopCamera()
            _state.value = _state.value.copy(videoSource = "none", localFrame = null)
        } else {
            stopScreenShare()
            startCamera()
        }
        pushCallState()
    }

    fun flipCamera() {
        val nextFront = !_state.value.useFrontCamera
        _state.value = _state.value.copy(useFrontCamera = nextFront)
        if (_state.value.videoSource == "camera") {
            stopCamera()
            startCamera()
        }
    }

    fun startScreenShare(resultCode: Int, data: Intent) {
        if (!active.get()) return
        stopCamera()
        CallForegroundService.start(appContext, includeProjection = true)
        try {
            val mpm = appContext.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val proj = mpm.getMediaProjection(resultCode, data) ?: return
            projection = proj
            val metrics = appContext.resources.displayMetrics
            val w = 720
            val h = ((metrics.heightPixels.toFloat() / metrics.widthPixels.coerceAtLeast(1)) * w).toInt().coerceIn(480, 1440)
            val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
            screenReader = reader
            ensureCameraThread()
            reader.setOnImageAvailableListener({ r ->
                val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val prof = adaptive.currentProfile
                    if (!prof.videoEnabled) return@setOnImageAvailableListener
                    val minInterval = (1000L / prof.screenFps.coerceAtLeast(1)).coerceAtLeast(50L)
                    val now = System.currentTimeMillis()
                    if (now - lastFrameEmitMs < minInterval) return@setOnImageAvailableListener
                    lastFrameEmitMs = now
                    val plane = img.planes[0]
                    val rowStride = plane.rowStride
                    val pixelStride = plane.pixelStride
                    val rowPadding = rowStride - pixelStride * w
                    val rawBmp = Bitmap.createBitmap(w + rowPadding / pixelStride, h, Bitmap.Config.ARGB_8888)
                    rawBmp.copyPixelsFromBuffer(plane.buffer)
                    val cropped = Bitmap.createBitmap(rawBmp, 0, 0, w, h)
                    rawBmp.recycle()
                    val jpeg = ByteArrayOutputStream().use {
                        cropped.compress(Bitmap.CompressFormat.JPEG, prof.screenQuality.coerceIn(28, 85), it)
                        it.toByteArray()
                    }
                    _state.value = _state.value.copy(localFrame = cropped, videoSource = "screen")
                    if (!videoOut.trySend(Triple(KspConstants.VIDEO_SOURCE_SCREEN, w to h, jpeg)).isSuccess) {
                        queueDrops += 1
                    }
                } catch (_: Exception) {
                } finally {
                    img.close()
                }
            }, cameraHandler)

            virtualDisplay = proj.createVirtualDisplay(
                "KoyShareScreen",
                w,
                h,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                cameraHandler,
            )
            _state.value = _state.value.copy(videoSource = "screen")
            pushCallState()
        } catch (e: Exception) {
            Log.w(TAG, "Screen share failed", e)
        }
    }

    fun stopScreenShare() {
        try {
            virtualDisplay?.release()
        } catch (_: Exception) {
        }
        virtualDisplay = null
        try {
            screenReader?.close()
        } catch (_: Exception) {
        }
        screenReader = null
        try {
            projection?.stop()
        } catch (_: Exception) {
        }
        projection = null
        if (_state.value.videoSource == "screen") {
            _state.value = _state.value.copy(videoSource = "none", localFrame = null)
            pushCallState()
        }
    }

    fun endCall(reason: String = "Ended by user") {
        val conn = activeConn
        val cid = _state.value.callId
        scope.launch {
            try {
                conn?.sendJson(FrameType.CALL_END, JSONObject().put("call_id", cid).put("reason", reason))
            } catch (_: Exception) {
            }
            cleanup(reason)
        }
    }

    private fun pushCallState() {
        val conn = activeConn ?: return
        val st = _state.value
        scope.launch {
            try {
                conn.sendJson(
                    FrameType.CALL_STATE,
                    JSONObject().apply {
                        put("call_id", st.callId)
                        put("mic_muted", st.micMuted)
                        put("video_source", st.videoSource)
                    },
                )
            } catch (_: Exception) {
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startAudioIO() {
        val rate = KspConstants.DEFAULT_AUDIO_RATE_HZ
        val inBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(3200)
        val outBuf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(3200)
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            try {
                val rec = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    rate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    inBuf,
                )
                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    try {
                        if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(rec.audioSessionId)?.enabled = true
                        if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId)?.enabled = true
                    } catch (_: Throwable) {
                    }
                    audioRecord = rec
                    rec.startRecording()
                    audioRecThread = Thread {
                        val buf = ByteArray(1280)
                        while (active.get()) {
                            val n = rec.read(buf, 0, buf.size)
                            if (n > 0 && !_state.value.micMuted) {
                                audioOut.trySend(buf.copyOf(n))
                            }
                        }
                    }.apply { start() }
                }
            } catch (e: Throwable) {
                Log.w(TAG, "AudioRecord failed", e)
            }
        } else {
            Log.w(TAG, "RECORD_AUDIO permission not granted; starting playback-only")
        }

        try {
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(rate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(outBuf)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            audioTrack = track
            track.play()
        } catch (e: Throwable) {
            Log.w(TAG, "AudioTrack failed", e)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startCamera() {
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "CAMERA permission not granted; skipping camera start")
            return
        }
        ensureCameraThread()
        val cm = appContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val wantedLens = if (_state.value.useFrontCamera) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        val camId = cm.cameraIdList.firstOrNull { id ->
            cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == wantedLens
        } ?: cm.cameraIdList.firstOrNull() ?: return

        val chars = cm.getCameraCharacteristics(camId)
        val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION)
            ?: if (_state.value.useFrontCamera) 270 else 90
        val capSize = selectCameraSize(chars)

        val reader = ImageReader.newInstance(capSize.width, capSize.height, ImageFormat.YUV_420_888, 2)
        cameraReader = reader
        reader.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val prof = adaptive.currentProfile
                if (!prof.videoEnabled) return@setOnImageAvailableListener
                val minInterval = (1000L / prof.camFps.coerceAtLeast(1)).coerceAtLeast(30L)
                val now = System.currentTimeMillis()
                if (now - lastFrameEmitMs < minInterval) return@setOnImageAvailableListener
                lastFrameEmitMs = now
                val jpeg = yuvToJpeg(img, prof.camQuality.coerceIn(28, 85)) ?: return@setOnImageAvailableListener
                val rawBmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
                val bmp = if (rawBmp != null) {
                    val scale = minOf(
                        1f,
                        prof.camW.toFloat() / rawBmp.width.coerceAtLeast(1),
                        prof.camH.toFloat() / rawBmp.height.coerceAtLeast(1),
                    )
                    val m = Matrix().apply {
                        if (scale < 0.99f) postScale(scale, scale)
                        if (sensorOrientation != 0) postRotate(sensorOrientation.toFloat())
                        if (_state.value.useFrontCamera) postScale(-1f, 1f)
                    }
                    Bitmap.createBitmap(rawBmp, 0, 0, rawBmp.width, rawBmp.height, m, true).also {
                        if (it !== rawBmp) rawBmp.recycle()
                    }
                } else null
                val finalJpeg = if (bmp != null) {
                    ByteArrayOutputStream().use {
                        bmp.compress(Bitmap.CompressFormat.JPEG, prof.camQuality.coerceIn(28, 85), it)
                        it.toByteArray()
                    }
                } else jpeg
                val fw = bmp?.width ?: prof.camW
                val fh = bmp?.height ?: prof.camH
                _state.value = _state.value.copy(localFrame = bmp, videoSource = "camera")
                if (!videoOut.trySend(Triple(KspConstants.VIDEO_SOURCE_CAMERA, fw to fh, finalJpeg)).isSuccess) {
                    queueDrops += 1
                }
            } catch (_: Exception) {
            } finally {
                img.close()
            }
        }, cameraHandler)

        try {
            cm.openCamera(
                camId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        cameraDevice = camera
                        val surface = reader.surface
                        @Suppress("DEPRECATION")
                        camera.createCaptureSession(
                            listOf(surface),
                            object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(session: CameraCaptureSession) {
                                    cameraSession = session
                                    try {
                                        val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                            addTarget(surface)
                                        }.build()
                                        session.setRepeatingRequest(req, null, cameraHandler)
                                        _state.value = _state.value.copy(videoSource = "camera")
                                        pushCallState()
                                    } catch (_: Exception) {
                                    }
                                }

                                override fun onConfigureFailed(session: CameraCaptureSession) {}
                            },
                            cameraHandler,
                        )
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                    }
                },
                cameraHandler,
            )
        } catch (e: Throwable) {
            Log.w(TAG, "Camera open failed", e)
        }
    }

    private fun stopCamera() {
        try {
            cameraSession?.close()
        } catch (_: Exception) {
        }
        cameraSession = null
        try {
            cameraDevice?.close()
        } catch (_: Exception) {
        }
        cameraDevice = null
        try {
            cameraReader?.close()
        } catch (_: Exception) {
        }
        cameraReader = null
    }

    private fun ensureCameraThread() {
        if (cameraThread == null) {
            val t = HandlerThread("KoyCallMedia").apply { start() }
            cameraThread = t
            cameraHandler = Handler(t.looper)
        }
    }

    private fun selectCameraSize(chars: CameraCharacteristics): Size {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val sizes = map?.getOutputSizes(ImageFormat.YUV_420_888)
        if (sizes.isNullOrEmpty()) return Size(640, 480)
        val within720p = sizes.filter { it.width <= 1280 && it.height <= 720 }
        return if (within720p.isNotEmpty()) {
            within720p.maxBy { it.width * it.height }
        } else {
            sizes.minBy { it.width * it.height }
        }
    }

    private fun yuvToJpeg(image: Image, quality: Int): ByteArray? {
        val width = image.width
        val height = image.height
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val nv21 = convertYuv420ToNv21(
            width = width,
            height = height,
            yBuf = yPlane.buffer,
            yRowStride = yPlane.rowStride,
            yPixelStride = yPlane.pixelStride,
            uBuf = uPlane.buffer,
            uRowStride = uPlane.rowStride,
            uPixelStride = uPlane.pixelStride,
            vBuf = vPlane.buffer,
            vRowStride = vPlane.rowStride,
            vPixelStride = vPlane.pixelStride,
        )
        return ByteArrayOutputStream().use {
            val yuv = YuvImage(nv21, ImageFormat.NV21, width, height, null)
            yuv.compressToJpeg(Rect(0, 0, width, height), quality, it)
            it.toByteArray()
        }
    }

    private fun cleanup(reason: String) {
        val lastState = _state.value
        val pid = activePeerId
        val dir = activeDirection
        if (pid.isNotBlank() && lastState.durationSec > 0) {
            onCallFinished?.invoke(pid, dir, lastState.mode, lastState.durationSec)
        }
        activePeerId = ""
        active.set(false)
        timerJob?.cancel()
        probeJob?.cancel()
        sendJob?.cancel()
        recvJob?.cancel()
        udpChannel?.close()
        udpChannel = null
        stopCamera()
        stopScreenShare()
        try {
            audioRecord?.stop()
        } catch (_: Exception) {
        }
        audioRecord?.release()
        audioRecord = null
        try {
            audioTrack?.stop()
        } catch (_: Exception) {
        }
        audioTrack?.release()
        audioTrack = null
        audioRecThread = null
        cameraThread?.quitSafely()
        cameraThread = null
        cameraHandler = null
        try {
            activeConn?.close()
        } catch (_: Exception) {
        }
        activeConn = null
        incomingDecision?.complete(false)
        incomingDecision = null
        _state.value = CallUiState()
        CallForegroundService.stop(appContext)
        Log.i(TAG, "Call cleaned up: $reason")
    }

    companion object {
        private const val TAG = "KoyCall"

        /**
         * Stride-accurate YUV_420_888 -> NV21 conversion handling padded rowStride and
         * semi-planar (pixelStride=2) or planar (pixelStride=1) chroma layouts.
         */
        fun convertYuv420ToNv21(
            width: Int,
            height: Int,
            yBuf: java.nio.ByteBuffer,
            yRowStride: Int,
            yPixelStride: Int,
            uBuf: java.nio.ByteBuffer,
            uRowStride: Int,
            uPixelStride: Int,
            vBuf: java.nio.ByteBuffer,
            vRowStride: Int,
            vPixelStride: Int,
        ): ByteArray {
            val nv21 = ByteArray(width * height * 3 / 2)
            var pos = 0

            // Y plane
            if (yPixelStride == 1 && yRowStride == width) {
                yBuf.duplicate().apply {
                    rewind()
                    get(nv21, 0, width * height)
                }
                pos = width * height
            } else {
                val yLimit = yBuf.limit()
                for (row in 0 until height) {
                    val rowStart = row * yRowStride
                    for (col in 0 until width) {
                        val idx = rowStart + col * yPixelStride
                        nv21[pos++] = if (idx < yLimit) yBuf.get(idx) else 0
                    }
                }
            }

            // Interleaved VU chroma planes (NV21)
            val chromaH = height / 2
            val chromaW = width / 2
            val vLimit = vBuf.limit()
            val uLimit = uBuf.limit()
            for (row in 0 until chromaH) {
                val vRow = row * vRowStride
                val uRow = row * uRowStride
                for (col in 0 until chromaW) {
                    val vIdx = vRow + col * vPixelStride
                    val uIdx = uRow + col * uPixelStride
                    nv21[pos++] = if (vIdx < vLimit) vBuf.get(vIdx) else 128.toByte()
                    nv21[pos++] = if (uIdx < uLimit) uBuf.get(uIdx) else 128.toByte()
                }
            }
            return nv21
        }
    }
}
