"""Unified Telegram-style in-app Image, GIF, Video Player & Album Gallery Lightbox."""

from __future__ import annotations

import os
import subprocess
import sys
from pathlib import Path

from PySide6.QtCore import Qt, QUrl
from PySide6.QtGui import QImage, QKeySequence, QMovie, QPixmap, QShortcut
from PySide6.QtWidgets import (
    QApplication,
    QDialog,
    QHBoxLayout,
    QLabel,
    QPushButton,
    QSlider,
    QStackedWidget,
    QVBoxLayout,
    QWidget,
)

from windows.ui.media_preview import (
    format_media_duration,
    is_gif_path,
    is_image_path,
    is_video_path,
)


def _open_external(path: Path) -> None:
    if sys.platform == "win32":
        os.startfile(str(path))
    elif sys.platform == "darwin":
        subprocess.Popen(["open", str(path)])
    else:
        subprocess.Popen(["xdg-open", str(path)])


class MediaLightboxDialog(QDialog):
    """Plays videos in-app with controls, animates GIFs, and browses image/video albums."""

    def __init__(self, items: list[Path], start_index: int = 0, parent=None) -> None:
        super().__init__(parent)
        self._items = [Path(p) for p in items if Path(p).exists()]
        if not self._items:
            self._items = [Path(p) for p in items]
        self._index = max(0, min(start_index, len(self._items) - 1)) if self._items else 0
        self._seeking = False
        self._muted = False
        self._loop = False
        self._speeds = [0.5, 0.75, 1.0, 1.25, 1.5, 2.0]
        self._speed_idx = 2
        self._movie: QMovie | None = None
        self._player = None
        self._audio = None
        self._video_widget = None
        self._current_pixmap = QPixmap()

        self.resize(1040, 720)
        self.setMinimumSize(640, 480)
        self.setStyleSheet(
            """
            QDialog { background-color: #080B10; color: #F1F5F9; }
            QLabel { color: #F1F5F9; }
            QPushButton {
                background-color: #162236; color: #F1F5F9; border: 1px solid #23324D;
                border-radius: 10px; padding: 6px 12px; font-weight: 600;
            }
            QPushButton:hover { background-color: #1F304A; border-color: #38BDF8; }
            QPushButton:checked { background-color: #FF0033; border-color: #FF0033; color: #FFFFFF; }
            QPushButton:disabled { color: #64748B; background-color: #101827; }
            QSlider#YouTubeSeek::groove:horizontal {
                height: 5px; background: rgba(255, 255, 255, 0.25); border-radius: 2px;
            }
            QSlider#YouTubeSeek::sub-page:horizontal {
                background: #FF0033; border-radius: 2px;
            }
            QSlider#YouTubeSeek::handle:horizontal {
                background: #FF0033; width: 14px; height: 14px; margin: -5px 0; border-radius: 7px;
            }
            """
        )

        root = QVBoxLayout(self)
        root.setContentsMargins(14, 10, 14, 12)
        root.setSpacing(10)

        # Viewer stack: 0 = Image/GIF, 1 = Video, 2 = Fallback message
        self._stack = QStackedWidget()
        self._img_label = QLabel()
        self._img_label.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self._img_label.setStyleSheet("background: #070B10; border-radius: 10px;")
        self._stack.addWidget(self._img_label)

        self._video_container = QWidget()
        self._video_container.setStyleSheet("background: #000000; border-radius: 10px;")
        self._video_layout = QVBoxLayout(self._video_container)
        self._video_layout.setContentsMargins(0, 0, 0, 0)
        self._stack.addWidget(self._video_container)

        self._fallback_lbl = QLabel("Preview unavailable in-app.\nUse Open in Default App.")
        self._fallback_lbl.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self._fallback_lbl.setStyleSheet("color: #94A3B8; font-size: 14px; background: #070B10; border-radius: 10px;")
        self._stack.addWidget(self._fallback_lbl)
        root.addWidget(self._stack, 1)

        # YouTube-style video transport controls (shown only for video items)
        self._video_controls = QWidget()
        vc_root = QVBoxLayout(self._video_controls)
        vc_root.setContentsMargins(4, 2, 4, 2)
        vc_root.setSpacing(6)

        self._seek_slider = QSlider(Qt.Orientation.Horizontal)
        self._seek_slider.setObjectName("YouTubeSeek")
        self._seek_slider.setRange(0, 0)
        self._seek_slider.sliderPressed.connect(lambda: setattr(self, "_seeking", True))
        self._seek_slider.sliderReleased.connect(self._on_seek_released)
        vc_root.addWidget(self._seek_slider)

        vc = QHBoxLayout()
        vc.setContentsMargins(0, 0, 0, 0)
        vc.setSpacing(8)
        self._btn_rw10 = QPushButton("⏪ -10s")
        self._btn_rw10.setToolTip("Rewind 10 seconds (J)")
        self._btn_rw10.clicked.connect(lambda: self._seek_relative(-10_000))
        self._btn_play = QPushButton("⏸ Pause")
        self._btn_play.setFixedWidth(90)
        self._btn_play.setStyleSheet("background-color: #FF0033; border-color: #FF0033; color: #FFFFFF; font-weight: 700;")
        self._btn_play.clicked.connect(self._toggle_play)
        self._btn_fw10 = QPushButton("+10s ⏩")
        self._btn_fw10.setToolTip("Forward 10 seconds (L)")
        self._btn_fw10.clicked.connect(lambda: self._seek_relative(10_000))
        self._clock_lbl = QLabel("0:00 / 0:00")
        self._clock_lbl.setStyleSheet("color: #E2E8F0; font-size: 12px; font-weight: 600; min-width: 90px;")
        self._btn_mute = QPushButton("🔊 Mute")
        self._btn_mute.clicked.connect(self._toggle_mute)
        self._vol_slider = QSlider(Qt.Orientation.Horizontal)
        self._vol_slider.setRange(0, 100)
        self._vol_slider.setValue(90)
        self._vol_slider.setFixedWidth(86)
        self._vol_slider.valueChanged.connect(self._on_volume_changed)
        self._btn_speed = QPushButton("1x")
        self._btn_speed.setToolTip("Playback speed (0.5x – 2x)")
        self._btn_speed.setFixedWidth(54)
        self._btn_speed.clicked.connect(self._cycle_speed)
        self._btn_loop = QPushButton("Loop")
        self._btn_loop.setCheckable(True)
        self._btn_loop.toggled.connect(lambda v: setattr(self, "_loop", bool(v)))
        self._btn_fs = QPushButton("⛶ Fullscreen")
        self._btn_fs.setToolTip("Toggle Fullscreen (F)")
        self._btn_fs.clicked.connect(self._toggle_fullscreen)

        for w in (self._btn_rw10, self._btn_play, self._btn_fw10, self._clock_lbl):
            vc.addWidget(w)
        vc.addStretch(1)
        for w in (self._btn_mute, self._vol_slider, self._btn_speed, self._btn_loop, self._btn_fs):
            vc.addWidget(w)
        vc_root.addLayout(vc)
        self._video_controls.setVisible(False)
        root.addWidget(self._video_controls)

        # Bottom album & action bar
        bar = QHBoxLayout()
        bar.setSpacing(8)
        self._name_lbl = QLabel()
        self._name_lbl.setStyleSheet("font-size: 13px; font-weight: 600;")
        self._counter_lbl = QLabel()
        self._counter_lbl.setStyleSheet("color: #7DD3FC; font-size: 12px; font-weight: 700;")
        bar.addWidget(self._name_lbl, 1)
        bar.addWidget(self._counter_lbl)

        self._btn_prev = QPushButton("◀ Prev")
        self._btn_next = QPushButton("Next ▶")
        self._btn_prev.clicked.connect(lambda: self._step(-1))
        self._btn_next.clicked.connect(lambda: self._step(1))
        bar.addWidget(self._btn_prev)
        bar.addWidget(self._btn_next)

        self._btn_copy = QPushButton("Copy Image")
        self._btn_copy.clicked.connect(self._copy_current_image)
        bar.addWidget(self._btn_copy)

        self._btn_ext = QPushButton("Open in Default App")
        self._btn_ext.clicked.connect(self._open_current_external)
        bar.addWidget(self._btn_ext)

        btn_close = QPushButton("Close")
        btn_close.clicked.connect(self.accept)
        bar.addWidget(btn_close)
        root.addLayout(bar)

        QShortcut(QKeySequence(Qt.Key.Key_Space), self, self._toggle_play)
        QShortcut(QKeySequence(Qt.Key.Key_K), self, self._toggle_play)
        QShortcut(QKeySequence(Qt.Key.Key_J), self, lambda: self._seek_relative(-10_000))
        QShortcut(QKeySequence(Qt.Key.Key_L), self, lambda: self._seek_relative(10_000))
        QShortcut(QKeySequence(Qt.Key.Key_M), self, self._toggle_mute)
        QShortcut(QKeySequence(Qt.Key.Key_F), self, self._toggle_fullscreen)
        QShortcut(QKeySequence(Qt.Key.Key_Left), self, lambda: self._seek_relative(-5_000) if self._stack.currentIndex() == 1 else self._step(-1))
        QShortcut(QKeySequence(Qt.Key.Key_Right), self, lambda: self._seek_relative(5_000) if self._stack.currentIndex() == 1 else self._step(1))

        self._show_current()

    def _init_video_backend(self) -> bool:
        if self._player is not None:
            return True
        if os.environ.get("QT_QPA_PLATFORM", "").lower() == "offscreen":
            return False
        try:
            from PySide6.QtMultimedia import QAudioOutput, QMediaPlayer
            from PySide6.QtMultimediaWidgets import QVideoWidget

            vw = QVideoWidget(self._video_container)
            self._video_layout.addWidget(vw, 1)
            audio = QAudioOutput(self)
            audio.setVolume(self._vol_slider.value() / 100.0)
            audio.setMuted(self._muted)
            player = QMediaPlayer(self)
            player.setAudioOutput(audio)
            player.setVideoOutput(vw)
            player.positionChanged.connect(self._on_pos_changed)
            player.durationChanged.connect(self._on_dur_changed)
            player.playbackStateChanged.connect(self._on_state_changed)
            player.mediaStatusChanged.connect(self._on_media_status)
            player.errorOccurred.connect(self._on_video_error)
            self._video_widget = vw
            self._audio = audio
            self._player = player
            return True
        except Exception:
            return False

    def _stop_active_media(self) -> None:
        if self._movie is not None:
            self._movie.stop()
            self._img_label.setMovie(None)
            self._movie.deleteLater()
            self._movie = None
        if self._player is not None:
            try:
                self._player.stop()
                self._player.setSource(QUrl())
            except Exception:
                pass
        self._current_pixmap = QPixmap()

    def _show_current(self) -> None:
        self._stop_active_media()
        if not self._items:
            self._stack.setCurrentIndex(2)
            return
        path = self._items[self._index]
        self.setWindowTitle(path.name)
        self._name_lbl.setText(path.name)
        multi = len(self._items) > 1
        self._btn_prev.setVisible(multi)
        self._btn_next.setVisible(multi)
        self._counter_lbl.setVisible(multi)
        self._counter_lbl.setText(f"{self._index + 1} / {len(self._items)}" if multi else "")
        self._btn_prev.setEnabled(self._index > 0)
        self._btn_next.setEnabled(self._index < len(self._items) - 1)

        if is_video_path(path):
            self._btn_copy.setVisible(False)
            self._video_controls.setVisible(True)
            if path.is_file() and self._init_video_backend():
                self._stack.setCurrentIndex(1)
                self._seek_slider.setValue(0)
                self._clock_lbl.setText("0:00 / 0:00")
                self._player.setSource(QUrl.fromLocalFile(str(path)))
                self._player.play()
            else:
                self._fallback_lbl.setText(
                    f"Video preview unavailable in-app for {path.name}.\nClick 'Open in Default App' to play."
                )
                self._stack.setCurrentIndex(2)
        elif is_gif_path(path) and path.is_file():
            self._video_controls.setVisible(False)
            self._btn_copy.setVisible(True)
            self._stack.setCurrentIndex(0)
            movie = QMovie(str(path), parent=self)
            movie.setCacheMode(QMovie.CacheMode.CacheAll)
            self._img_label.setMovie(movie)
            movie.start()
            self._movie = movie
        elif is_image_path(path) and path.is_file():
            self._video_controls.setVisible(False)
            self._btn_copy.setVisible(True)
            self._stack.setCurrentIndex(0)
            pm = QPixmap(str(path))
            self._current_pixmap = pm
            self._rescale_current_image()
        else:
            self._video_controls.setVisible(False)
            self._btn_copy.setVisible(False)
            self._fallback_lbl.setText(f"Cannot preview {path.name} in-app.\nClick 'Open in Default App'.")
            self._stack.setCurrentIndex(2)

    def _rescale_current_image(self) -> None:
        if self._current_pixmap.isNull():
            self._img_label.setText("Preview unavailable")
            return
        w = max(200, self._img_label.width() - 12)
        h = max(200, self._img_label.height() - 12)
        self._img_label.setPixmap(
            self._current_pixmap.scaled(
                w,
                h,
                Qt.AspectRatioMode.KeepAspectRatio,
                Qt.TransformationMode.SmoothTransformation,
            )
        )

    def resizeEvent(self, event) -> None:  # noqa: N802
        super().resizeEvent(event)
        if self._stack.currentIndex() == 0 and self._movie is None and not self._current_pixmap.isNull():
            self._rescale_current_image()

    def _step(self, delta: int) -> None:
        if len(self._items) <= 1:
            return
        nxt = max(0, min(len(self._items) - 1, self._index + delta))
        if nxt != self._index:
            self._index = nxt
            self._show_current()

    def _toggle_play(self) -> None:
        if self._player is None or self._stack.currentIndex() != 1:
            return
        from PySide6.QtMultimedia import QMediaPlayer

        if self._player.playbackState() == QMediaPlayer.PlaybackState.PlayingState:
            self._player.pause()
        else:
            self._player.play()

    def _on_seek_released(self) -> None:
        self._seeking = False
        if self._player is not None:
            self._player.setPosition(int(self._seek_slider.value()))

    def _on_pos_changed(self, pos_ms: int) -> None:
        if not self._seeking:
            self._seek_slider.setValue(int(pos_ms))
        dur = self._player.duration() if self._player is not None else 0
        self._clock_lbl.setText(f"{format_media_duration(pos_ms)} / {format_media_duration(dur)}")

    def _on_dur_changed(self, dur_ms: int) -> None:
        self._seek_slider.setRange(0, max(0, int(dur_ms)))
        pos = self._player.position() if self._player is not None else 0
        self._clock_lbl.setText(f"{format_media_duration(pos)} / {format_media_duration(dur_ms)}")

    def _seek_relative(self, delta_ms: int) -> None:
        if self._player is None or self._stack.currentIndex() != 1:
            return
        dur = max(0, int(self._player.duration()))
        target = max(0, min(dur, int(self._player.position()) + delta_ms)) if dur > 0 else max(0, int(self._player.position()) + delta_ms)
        self._player.setPosition(target)

    def _cycle_speed(self) -> None:
        self._speed_idx = (self._speed_idx + 1) % len(self._speeds)
        rate = self._speeds[self._speed_idx]
        self._btn_speed.setText("1x" if rate == 1.0 else f"{rate}x")
        if self._player is not None:
            try:
                self._player.setPlaybackRate(rate)
            except Exception:
                pass

    def _toggle_fullscreen(self) -> None:
        if self.isFullScreen():
            self.showNormal()
            self._btn_fs.setText("⛶ Fullscreen")
        else:
            self.showFullScreen()
            self._btn_fs.setText("⤢ Exit Full")

    def _on_state_changed(self, state) -> None:
        from PySide6.QtMultimedia import QMediaPlayer

        self._btn_play.setText("⏸ Pause" if state == QMediaPlayer.PlaybackState.PlayingState else "▶ Play")

    def _on_media_status(self, status) -> None:
        from PySide6.QtMultimedia import QMediaPlayer

        if status == QMediaPlayer.MediaStatus.EndOfMedia and self._loop and self._player is not None:
            self._player.setPosition(0)
            self._player.play()

    def _on_video_error(self, *_args) -> None:
        if not self._items:
            return
        path = self._items[self._index]
        err = self._player.errorString() if self._player is not None else "Codec unsupported"
        self._fallback_lbl.setText(f"Could not play {path.name} in-app ({err}).\nClick 'Open in Default App'.")
        self._stack.setCurrentIndex(2)

    def _toggle_mute(self) -> None:
        self._muted = not self._muted
        self._btn_mute.setText("🔇 Unmute" if self._muted else "🔊 Mute")
        if self._audio is not None:
            self._audio.setMuted(self._muted)

    def _on_volume_changed(self, value: int) -> None:
        if self._audio is not None:
            self._audio.setVolume(max(0.0, min(1.0, value / 100.0)))

    def _copy_current_image(self) -> None:
        if not self._items:
            return
        img = QImage(str(self._items[self._index]))
        if not img.isNull():
            QApplication.clipboard().setImage(img)

    def _open_current_external(self) -> None:
        if self._items and self._items[self._index].exists():
            if self._player is not None:
                self._player.pause()
            _open_external(self._items[self._index])

    def done(self, result: int) -> None:
        self._stop_active_media()
        super().done(result)

    def closeEvent(self, event) -> None:  # noqa: N802
        self._stop_active_media()
        super().closeEvent(event)
