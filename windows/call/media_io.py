"""QtMultimedia voice note recorder/player, live call audio IO, camera capture, and screen capture."""

from __future__ import annotations

import logging
import wave
from datetime import datetime
from pathlib import Path
from typing import Callable

from PySide6.QtCore import QBuffer, QByteArray, QIODevice, QObject, Qt, QTimer, QUrl, Signal
from PySide6.QtGui import QGuiApplication, QImage
from PySide6.QtMultimedia import (
    QAudioFormat,
    QAudioOutput,
    QAudioSink,
    QAudioSource,
    QCamera,
    QMediaCaptureSession,
    QMediaDevices,
    QMediaPlayer,
    QVideoFrame,
    QVideoSink,
)

from windows.network.protocol import DEFAULT_AUDIO_CHANNELS, DEFAULT_AUDIO_RATE_HZ

logger = logging.getLogger("koyshare.call.media")


def make_pcm16_format(
    sample_rate: int = DEFAULT_AUDIO_RATE_HZ,
    channels: int = DEFAULT_AUDIO_CHANNELS,
) -> QAudioFormat:
    fmt = QAudioFormat()
    fmt.setSampleRate(sample_rate)
    fmt.setChannelCount(channels)
    fmt.setSampleFormat(QAudioFormat.SampleFormat.Int16)
    return fmt


def write_wav_pcm16(path: Path, pcm_bytes: bytes, sample_rate: int = DEFAULT_AUDIO_RATE_HZ) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    with wave.open(str(path), "wb") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(sample_rate)
        wf.writeframes(pcm_bytes)
    return path


def get_wav_duration_seconds(path: Path) -> float:
    try:
        with wave.open(str(path), "rb") as wf:
            frames = wf.getnframes()
            rate = wf.getframerate() or 1
            return frames / float(rate)
    except Exception:
        return 0.0


class VoiceRecorder(QObject):
    """Records a 16 kHz 16-bit mono PCM voice note into a standard .wav file."""

    def __init__(self, out_dir: Path, parent=None) -> None:
        super().__init__(parent)
        self.out_dir = out_dir
        self._source: QAudioSource | None = None
        self._io: QIODevice | None = None
        self._buf = bytearray()
        self.is_recording = False

    def start(self) -> bool:
        if self.is_recording:
            return True
        device = QMediaDevices.defaultAudioInput()
        if device.isNull():
            logger.warning("No microphone device found.")
            return False
        self._buf.clear()
        fmt = make_pcm16_format()
        self._source = QAudioSource(device, fmt, self)
        self._io = self._source.start()
        if self._io is None:
            self._source = None
            return False
        self._io.readyRead.connect(self._drain)
        self.is_recording = True
        return True

    def _drain(self) -> None:
        if self._io is not None:
            data = self._io.readAll()
            if data.size() > 0:
                self._buf.extend(bytes(data))

    def stop_and_save(self) -> Path | None:
        if not self.is_recording:
            return None
        self._drain()
        self.is_recording = False
        if self._source is not None:
            self._source.stop()
            self._source.deleteLater()
            self._source = None
        self._io = None
        if len(self._buf) < 1600:  # < 50 ms
            return None
        stamp = datetime.now().strftime("%Y%m%d_%H%M%S")
        out_path = self.out_dir / f"voice_{stamp}.wav"
        return write_wav_pcm16(out_path, bytes(self._buf))


class VoicePlayer(QObject):
    """Plays .wav voice notes inline using QAudioSink."""

    def __init__(self, parent=None) -> None:
        super().__init__(parent)
        self._sink: QAudioSink | None = None
        self._qbuf: QBuffer | None = None
        self._data = QByteArray()
        self.current_path: str = ""

    def toggle_play(self, wav_path: Path, on_finished: Callable[[], None] | None = None) -> bool:
        if self.current_path == str(wav_path) and self._sink is not None:
            self.stop()
            return False
        self.stop()
        try:
            with wave.open(str(wav_path), "rb") as wf:
                fmt = QAudioFormat()
                fmt.setSampleRate(wf.getframerate())
                fmt.setChannelCount(wf.getnchannels())
                fmt.setSampleFormat(QAudioFormat.SampleFormat.Int16)
                raw = wf.readframes(wf.getnframes())
        except Exception as exc:
            logger.warning("Failed to open WAV %s: %s", wav_path, exc)
            return False

        out_dev = QMediaDevices.defaultAudioOutput()
        if out_dev.isNull():
            return False
        self._data = QByteArray(raw)
        self._qbuf = QBuffer(self)
        self._qbuf.setData(self._data)
        self._qbuf.open(QIODevice.OpenModeFlag.ReadOnly)
        self._sink = QAudioSink(out_dev, fmt, self)
        self._sink.stateChanged.connect(
            lambda st: (self.stop(), on_finished() if on_finished else None)
            if st == QAudioSink.State.IdleState
            else None
        )
        self._sink.start(self._qbuf)
        self.current_path = str(wav_path)
        return True

    def stop(self) -> None:
        if self._sink is not None:
            self._sink.stop()
            self._sink.deleteLater()
            self._sink = None
        if self._qbuf is not None:
            self._qbuf.close()
            self._qbuf.deleteLater()
            self._qbuf = None
        self.current_path = ""


class InlineAudioPlayer(QObject):
    """Inline media player for MP3, M4A, AAC, FLAC, OGG, and WAV files inside chat & folder browser."""

    position_changed = Signal(str, int, int)  # file_path, pos_ms, dur_ms
    playback_changed = Signal(str, bool)  # file_path, is_playing

    def __init__(self, parent=None) -> None:
        super().__init__(parent)
        self._player: QMediaPlayer | None = None
        self._output: QAudioOutput | None = None
        self.current_path: str = ""
        self._duration_ms: int = 0

    def _ensure_player(self) -> QMediaPlayer | None:
        if self._player is not None:
            return self._player
        try:
            self._output = QAudioOutput(self)
            self._output.setVolume(1.0)
            player = QMediaPlayer(self)
            player.setAudioOutput(self._output)
            player.positionChanged.connect(
                lambda pos: self.position_changed.emit(self.current_path, int(pos), self._duration_ms)
                if self.current_path
                else None
            )
            player.durationChanged.connect(self._on_duration)
            player.playbackStateChanged.connect(self._on_state)
            self._player = player
            return player
        except Exception as exc:
            logger.warning("Could not initialize QMediaPlayer: %s", exc)
            return None

    def _on_duration(self, dur: int) -> None:
        self._duration_ms = max(0, int(dur))
        if self.current_path and self._player is not None:
            self.position_changed.emit(self.current_path, int(self._player.position()), self._duration_ms)

    def _on_state(self, state: QMediaPlayer.PlaybackState) -> None:
        if not self.current_path:
            return
        playing = state == QMediaPlayer.PlaybackState.PlayingState
        self.playback_changed.emit(self.current_path, playing)

    def toggle_play(self, path: Path) -> bool:
        player = self._ensure_player()
        if player is None:
            return False
        target = str(path)
        if self.current_path == target:
            if player.playbackState() == QMediaPlayer.PlaybackState.PlayingState:
                player.pause()
                return False
            player.play()
            return True
        self.current_path = target
        self._duration_ms = 0
        player.setSource(QUrl.fromLocalFile(target))
        player.play()
        return True

    def seek(self, path: Path, pos_ms: int) -> None:
        if self._player is not None and self.current_path == str(path):
            self._player.setPosition(max(0, int(pos_ms)))

    def stop(self) -> None:
        if self._player is not None:
            self._player.stop()
        old = self.current_path
        self.current_path = ""
        if old:
            self.playback_changed.emit(old, False)


class LiveAudioIO(QObject):
    """Full-duplex 16 kHz mono PCM microphone capture and speaker playback for live calls."""

    def __init__(self, on_mic_pcm: Callable[[bytes], None], parent=None) -> None:
        super().__init__(parent)
        self.on_mic_pcm = on_mic_pcm
        self._src: QAudioSource | None = None
        self._src_io: QIODevice | None = None
        self._sink: QAudioSink | None = None
        self._sink_io: QIODevice | None = None
        self.muted = False

    def start(self) -> None:
        fmt = make_pcm16_format()
        try:
            in_dev = QMediaDevices.defaultAudioInput()
            if not in_dev.isNull():
                self._src = QAudioSource(in_dev, fmt, self)
                self._src.setBufferSize(3200)
                self._src_io = self._src.start()
                if self._src_io is not None:
                    self._src_io.readyRead.connect(self._read_mic)
        except Exception as exc:
            logger.warning("Failed to start microphone input: %s", exc)
            self._src = None
            self._src_io = None

        try:
            out_dev = QMediaDevices.defaultAudioOutput()
            if not out_dev.isNull():
                self._sink = QAudioSink(out_dev, fmt, self)
                self._sink.setBufferSize(6400)
                self._sink_io = self._sink.start()
        except Exception as exc:
            logger.warning("Failed to start speaker output: %s", exc)
            self._sink = None
            self._sink_io = None

    def _read_mic(self) -> None:
        if self._src_io is None:
            return
        data = bytes(self._src_io.readAll())
        if data and not self.muted:
            # Slice into ~40ms packets (1280 bytes) for responsive latency
            for i in range(0, len(data), 1280):
                self.on_mic_pcm(data[i : i + 1280])

    def play_pcm(self, pcm: bytes) -> None:
        if self._sink_io is not None and pcm:
            self._sink_io.write(pcm)

    def stop(self) -> None:
        if self._src is not None:
            self._src.stop()
            self._src.deleteLater()
            self._src = None
        if self._sink is not None:
            self._sink.stop()
            self._sink.deleteLater()
            self._sink = None
        self._src_io = None
        self._sink_io = None


def encode_qimage_jpeg(image: QImage, max_w: int, max_h: int, quality: int = 60) -> tuple[int, int, bytes]:
    scaled = image
    if image.width() > max_w or image.height() > max_h:
        scaled = image.scaled(max_w, max_h, Qt.AspectRatioMode.KeepAspectRatio, Qt.TransformationMode.FastTransformation)
    qba = QByteArray()
    buf = QBuffer(qba)
    buf.open(QIODevice.OpenModeFlag.WriteOnly)
    scaled.save(buf, "JPEG", quality)
    buf.close()
    return scaled.width(), scaled.height(), bytes(qba)


class LiveCameraCapture(QObject):
    """Captures webcam frames via QCamera and encodes JPEG chunks with adaptive resolution/FPS/quality."""

    def __init__(self, on_frame: Callable[[int, int, bytes, QImage], None], parent=None) -> None:
        super().__init__(parent)
        self.on_frame = on_frame
        self._camera: QCamera | None = None
        self._session: QMediaCaptureSession | None = None
        self._sink: QVideoSink | None = None
        self._last_ms = 0
        self._max_w = 854
        self._max_h = 480
        self._quality = 58
        self._min_interval_ms = 50
        self._video_enabled = True

    def apply_profile(self, profile) -> None:
        self._video_enabled = bool(profile.video_enabled)
        if profile.video_enabled:
            self._max_w = max(160, int(profile.cam_w))
            self._max_h = max(120, int(profile.cam_h))
            self._quality = max(25, min(90, int(profile.cam_quality)))
            fps = max(1, int(profile.cam_fps))
            self._min_interval_ms = max(25, int(1000 / fps))

    def start(self) -> bool:
        try:
            cam_info = QMediaDevices.defaultVideoInput()
            if cam_info.isNull():
                logger.warning("No camera found.")
                return False
            self._camera = QCamera(cam_info, self)
            self._sink = QVideoSink(self)
            self._sink.videoFrameChanged.connect(self._on_video_frame)
            self._session = QMediaCaptureSession(self)
            self._session.setCamera(self._camera)
            self._session.setVideoSink(self._sink)
            self._camera.start()
            return True
        except Exception as exc:
            logger.warning("Failed to start camera: %s", exc)
            self._camera = None
            self._session = None
            self._sink = None
            return False

    def _on_video_frame(self, frame: QVideoFrame) -> None:
        if not frame.isValid() or not self._video_enabled:
            return
        now = int(datetime.now().timestamp() * 1000)
        if now - self._last_ms < self._min_interval_ms:
            return
        self._last_ms = now
        img = frame.toImage()
        if img.isNull():
            return
        w, h, jpeg = encode_qimage_jpeg(img, self._max_w, self._max_h, quality=self._quality)
        if jpeg:
            self.on_frame(w, h, jpeg, img)

    def stop(self) -> None:
        if self._camera is not None:
            self._camera.stop()
            self._camera.deleteLater()
            self._camera = None
        self._session = None
        self._sink = None


class LiveScreenCapture(QObject):
    """Captures primary display frames via QScreen with adaptive resolution/FPS/quality."""

    def __init__(self, on_frame: Callable[[int, int, bytes, QImage], None], parent=None) -> None:
        super().__init__(parent)
        self.on_frame = on_frame
        self._timer = QTimer(self)
        self._timer.setInterval(100)  # 10 FPS default
        self._timer.timeout.connect(self._grab)
        self._max_w = 1280
        self._max_h = 720
        self._quality = 58
        self._video_enabled = True

    def apply_profile(self, profile) -> None:
        self._video_enabled = bool(profile.video_enabled)
        if profile.video_enabled:
            self._max_w = max(320, int(profile.screen_w))
            self._max_h = max(180, int(profile.screen_h))
            self._quality = max(25, min(90, int(profile.screen_quality)))
            fps = max(1, int(profile.screen_fps))
            self._timer.setInterval(max(50, int(1000 / fps)))

    def start(self) -> bool:
        screen = QGuiApplication.primaryScreen()
        if screen is None:
            return False
        self._timer.start()
        return True

    def _grab(self) -> None:
        if not self._video_enabled:
            return
        screen = QGuiApplication.primaryScreen()
        if screen is None:
            return
        pm = screen.grabWindow(0)
        if pm.isNull():
            return
        img = pm.toImage()
        w, h, jpeg = encode_qimage_jpeg(img, self._max_w, self._max_h, quality=self._quality)
        if jpeg:
            self.on_frame(w, h, jpeg, img)

    def stop(self) -> None:
        self._timer.stop()
