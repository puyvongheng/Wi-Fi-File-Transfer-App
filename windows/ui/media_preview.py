"""Shared media preview helpers and async video thumbnail extractor for Windows UI."""

from __future__ import annotations

import hashlib
import os
import tempfile
import zipfile
from collections import deque
from pathlib import Path
from typing import Callable

from PySide6.QtCore import QObject, QRectF, Qt, QTimer, QUrl
from PySide6.QtGui import QColor, QImage, QPainter, QPainterPath, QPixmap

IMAGE_EXTS = {".png", ".jpg", ".jpeg", ".webp", ".bmp", ".gif"}
GIF_EXTS = {".gif"}
VIDEO_EXTS = {".mp4", ".mkv", ".mov", ".avi", ".webm", ".m4v", ".3gp"}
MEDIA_EXTS = IMAGE_EXTS | VIDEO_EXTS
AUDIO_EXTS = {".mp3", ".m4a", ".aac", ".ogg", ".opus", ".flac", ".wav", ".wma"}
APK_EXTS = {".apk"}

_APK_ICON_CACHE: dict[str, QPixmap] = {}
_AUDIO_COVER_CACHE: dict[str, QPixmap] = {}


def _syncsafe_to_int(b: bytes) -> int:
    return ((b[0] & 0x7F) << 21) | ((b[1] & 0x7F) << 14) | ((b[2] & 0x7F) << 7) | (b[3] & 0x7F)


def _skip_terminated(buf: bytes, start: int, encoding: int) -> int:
    """Return index right after the null terminator for an ID3v2 encoded string."""
    if encoding in (1, 2):  # UTF-16 with/without BOM (double-null aligned to 2 bytes)
        i = start
        while i + 1 < len(buf):
            if buf[i] == 0 and buf[i + 1] == 0:
                return i + 2
            i += 2
        return len(buf)
    idx = buf.find(b"\x00", start)
    return idx + 1 if idx >= 0 else len(buf)


def extract_audio_cover_art(audio_path: Path | str, size: int = 42) -> QPixmap:
    """Extract embedded ID3v2.3/v2.4 APIC album cover art from an MP3 file without external deps."""
    p = Path(audio_path)
    if not p.is_file() or p.suffix.lower() != ".mp3":
        return QPixmap()
    try:
        st = p.stat()
        key = f"{p.resolve()}|{st.st_size}|{st.st_mtime_ns}|{size}"
    except OSError:
        return QPixmap()
    cached = _AUDIO_COVER_CACHE.get(key)
    if cached is not None:
        return cached

    raw_img = b""
    try:
        with p.open("rb") as fh:
            hdr = fh.read(10)
            if len(hdr) == 10 and hdr[:3] == b"ID3" and hdr[3] in (3, 4):
                version = hdr[3]
                flags = hdr[5]
                tag_size = min(_syncsafe_to_int(hdr[6:10]), 2 * 1024 * 1024)
                tag_data = fh.read(tag_size)
                pos = 0
                if flags & 0x40 and len(tag_data) >= 4:  # extended header
                    ext_size = _syncsafe_to_int(tag_data[:4]) if version == 4 else int.from_bytes(tag_data[:4], "big")
                    pos = ext_size if version == 4 else ext_size + 4
                while pos + 10 <= len(tag_data):
                    frame_id = tag_data[pos : pos + 4]
                    if frame_id == b"\x00\x00\x00\x00":
                        break
                    size_bytes = tag_data[pos + 4 : pos + 8]
                    frame_size = _syncsafe_to_int(size_bytes) if version == 4 else int.from_bytes(size_bytes, "big")
                    if frame_size <= 0 or pos + 10 + frame_size > len(tag_data):
                        break
                    if frame_id == b"APIC":
                        frame = tag_data[pos + 10 : pos + 10 + frame_size]
                        if len(frame) > 4:
                            enc = frame[0]
                            mime_end = frame.find(b"\x00", 1)
                            if mime_end >= 0 and mime_end + 2 < len(frame):
                                # mime_end + 1 is picture type byte
                                desc_start = mime_end + 2
                                img_start = _skip_terminated(frame, desc_start, enc)
                                if img_start < len(frame):
                                    raw_img = frame[img_start:]
                        break
                    pos += 10 + frame_size
    except Exception:
        raw_img = b""

    if raw_img:
        pm = QPixmap()
        if pm.loadFromData(raw_img):
            cropped = crop_center_pixmap(pm, size, size, radius=10)
            if len(_AUDIO_COVER_CACHE) > 64:
                _AUDIO_COVER_CACHE.clear()
            _AUDIO_COVER_CACHE[key] = cropped
            return cropped

    _AUDIO_COVER_CACHE[key] = QPixmap()
    return QPixmap()


def is_apk_path(path: Path | str) -> bool:
    return Path(path).suffix.lower() in APK_EXTS


def extract_apk_icon(apk_path: Path | str, size: int = 44) -> QPixmap:
    """Extract the highest-resolution launcher icon PNG/WEBP from an Android APK (ZIP archive)."""
    p = Path(apk_path)
    if not p.is_file() or p.suffix.lower() != ".apk":
        return QPixmap()
    try:
        st = p.stat()
        key = f"{p.resolve()}|{st.st_size}|{st.st_mtime_ns}|{size}"
    except OSError:
        return QPixmap()
    cached = _APK_ICON_CACHE.get(key)
    if cached is not None:
        return cached

    best_name = ""
    best_score = -1
    try:
        with zipfile.ZipFile(p, "r") as zf:
            for info in zf.infolist():
                name = info.filename
                low = name.lower()
                if not low.startswith("res/") or not (low.endswith(".png") or low.endswith(".webp")):
                    continue
                if "ic_launcher" in low or "app_icon" in low or "launcher" in low:
                    score = 1000
                elif "icon" in low:
                    score = 500
                else:
                    continue
                if "xxxhdpi" in low:
                    score += 400
                elif "xxhdpi" in low:
                    score += 300
                elif "xhdpi" in low:
                    score += 200
                elif "hdpi" in low:
                    score += 100
                if "foreground" in low:
                    score += 50
                if "round" in low:
                    score -= 10
                score += min(info.file_size // 256, 200)
                if score > best_score:
                    best_score = score
                    best_name = name
            if not best_name:
                _APK_ICON_CACHE[key] = QPixmap()
                return QPixmap()
            raw = zf.read(best_name)
    except Exception:
        _APK_ICON_CACHE[key] = QPixmap()
        return QPixmap()

    pm = QPixmap()
    if pm.loadFromData(raw):
        cropped = crop_center_pixmap(pm, size, size, radius=10)
        if len(_APK_ICON_CACHE) > 64:
            _APK_ICON_CACHE.clear()
        _APK_ICON_CACHE[key] = cropped
        return cropped
    _APK_ICON_CACHE[key] = QPixmap()
    return QPixmap()

ThumbCallback = Callable[[QPixmap, int], None]


def is_image_path(path: Path | str) -> bool:
    return Path(path).suffix.lower() in IMAGE_EXTS


def is_gif_path(path: Path | str) -> bool:
    return Path(path).suffix.lower() in GIF_EXTS


def is_video_path(path: Path | str) -> bool:
    return Path(path).suffix.lower() in VIDEO_EXTS


def is_media_path(path: Path | str) -> bool:
    return Path(path).suffix.lower() in MEDIA_EXTS


def format_media_duration(ms: int) -> str:
    sec = max(0, int(ms // 1000))
    h, rem = divmod(sec, 3600)
    m, s = divmod(rem, 60)
    if h > 0:
        return f"{h}:{m:02d}:{s:02d}"
    return f"{m}:{s:02d}"


def crop_center_pixmap(pixmap: QPixmap, width: int, height: int, radius: int = 8) -> QPixmap:
    """Scale pixmap with aspect fill, center-crop, and clip to rounded corners."""
    if pixmap.isNull() or width <= 0 or height <= 0:
        return QPixmap()
    scaled = pixmap.scaled(
        width,
        height,
        Qt.AspectRatioMode.KeepAspectRatioByExpanding,
        Qt.TransformationMode.SmoothTransformation,
    )
    sx = max(0, (scaled.width() - width) // 2)
    sy = max(0, (scaled.height() - height) // 2)
    cropped = scaled.copy(sx, sy, width, height)

    out = QPixmap(width, height)
    out.fill(Qt.GlobalColor.transparent)
    painter = QPainter(out)
    painter.setRenderHint(QPainter.RenderHint.Antialiasing, True)
    painter.setRenderHint(QPainter.RenderHint.SmoothPixmapTransform, True)
    if radius > 0:
        path = QPainterPath()
        path.addRoundedRect(QRectF(0.0, 0.0, float(width), float(height)), float(radius), float(radius))
        painter.setClipPath(path)
    painter.drawPixmap(0, 0, cropped)
    painter.end()
    return out


def make_video_placeholder(width: int = 320, height: int = 180) -> QPixmap:
    pm = QPixmap(width, height)
    pm.fill(QColor("#111923"))
    return pm


class VideoThumbnailExtractor(QObject):
    """Sequential async video frame & duration extractor using QtMultimedia QVideoSink."""

    _instance: VideoThumbnailExtractor | None = None

    @classmethod
    def instance(cls) -> VideoThumbnailExtractor:
        if cls._instance is None:
            cls._instance = cls()
        return cls._instance

    def __init__(self, parent=None) -> None:
        super().__init__(parent)
        self._cache_dir = Path(tempfile.gettempdir()) / "koy_share_vthumbs"
        self._cache_dir.mkdir(parents=True, exist_ok=True)
        self._durations: dict[str, int] = {}
        self._queue: deque[tuple[Path, str]] = deque()
        self._callbacks: dict[str, list[ThumbCallback]] = {}
        self._active_key: str | None = None
        self._captured = False
        self._player = None
        self._sink = None
        self._audio = None
        self._timeout = QTimer(self)
        self._timeout.setSingleShot(True)
        self._timeout.setInterval(4000)
        self._timeout.timeout.connect(self._finish_current)
        self._disabled = os.environ.get("QT_QPA_PLATFORM", "").lower() == "offscreen"

    def _cache_key(self, video_path: Path) -> tuple[str, Path]:
        try:
            st = video_path.stat()
            sig = f"{video_path.resolve()}|{st.st_size}|{st.st_mtime_ns}"
        except OSError:
            sig = str(video_path)
        digest = hashlib.sha256(sig.encode("utf-8", errors="replace")).hexdigest()[:24]
        return digest, self._cache_dir / f"{digest}.jpg"

    def request_thumbnail(self, video_path: Path, callback: ThumbCallback) -> None:
        if not video_path.is_file():
            return
        key, cache_file = self._cache_key(video_path)
        if cache_file.is_file():
            pm = QPixmap(str(cache_file))
            if not pm.isNull():
                callback(pm, self._durations.get(key, 0))
                return
        if self._disabled:
            return
        if key in self._callbacks:
            self._callbacks[key].append(callback)
            return
        self._callbacks[key] = [callback]
        self._queue.append((video_path, key))
        if self._active_key is None:
            self._start_next()

    def _ensure_player(self) -> bool:
        if self._player is not None:
            return True
        try:
            from PySide6.QtMultimedia import QAudioOutput, QMediaPlayer, QVideoSink

            self._sink = QVideoSink(self)
            self._sink.videoFrameChanged.connect(self._on_frame)
            self._audio = QAudioOutput(self)
            self._audio.setMuted(True)
            self._audio.setVolume(0.0)
            self._player = QMediaPlayer(self)
            self._player.setAudioOutput(self._audio)
            self._player.setVideoOutput(self._sink)
            self._player.durationChanged.connect(self._on_duration)
            self._player.errorOccurred.connect(lambda *_: self._finish_current())
            self._player.mediaStatusChanged.connect(self._on_media_status)
            return True
        except Exception:
            self._disabled = True
            return False

    def _start_next(self) -> None:
        if not self._queue:
            self._active_key = None
            return
        if not self._ensure_player():
            self._callbacks.clear()
            self._queue.clear()
            self._active_key = None
            return
        video_path, key = self._queue.popleft()
        self._active_key = key
        self._captured = False
        self._timeout.start()
        try:
            self._player.setSource(QUrl.fromLocalFile(str(video_path)))
            self._player.play()
        except Exception:
            self._finish_current()

    def _on_duration(self, dur_ms: int) -> None:
        if self._active_key and dur_ms > 0:
            self._durations[self._active_key] = int(dur_ms)

    def _on_media_status(self, status) -> None:
        try:
            from PySide6.QtMultimedia import QMediaPlayer

            if status == QMediaPlayer.MediaStatus.InvalidMedia:
                self._finish_current()
            elif status == QMediaPlayer.MediaStatus.LoadedMedia and self._player is not None:
                dur = self._player.duration()
                if dur > 1500:
                    self._player.setPosition(min(1000, dur // 4))
        except Exception:
            pass

    def _on_frame(self, frame) -> None:
        if self._captured or self._active_key is None or frame is None:
            return
        try:
            if not frame.isValid():
                return
            img: QImage = frame.toImage()
            if img.isNull():
                return
            self._captured = True
            scaled = img.scaled(
                480,
                320,
                Qt.AspectRatioMode.KeepAspectRatio,
                Qt.TransformationMode.SmoothTransformation,
            )
            key = self._active_key
            cache_file = self._cache_dir / f"{key}.jpg"
            scaled.save(str(cache_file), "JPEG", 82)
            pm = QPixmap.fromImage(scaled)
            dur = self._durations.get(key, 0)
            cbs = self._callbacks.pop(key, [])
            for cb in cbs:
                try:
                    cb(pm, dur)
                except Exception:
                    pass
            QTimer.singleShot(0, self._finish_current)
        except Exception:
            self._finish_current()

    def _finish_current(self) -> None:
        self._timeout.stop()
        if self._player is not None:
            try:
                self._player.stop()
                self._player.setSource(QUrl())
            except Exception:
                pass
        if self._active_key is not None:
            self._callbacks.pop(self._active_key, None)
            self._active_key = None
        if self._queue:
            QTimer.singleShot(20, self._start_next)
