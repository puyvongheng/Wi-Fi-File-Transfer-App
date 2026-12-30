"""Incoming call dialog and Telegram-style active call/screen-share window for Windows."""

from __future__ import annotations

from PySide6.QtCore import Qt, QTimer
from PySide6.QtGui import QImage, QPixmap
from PySide6.QtWidgets import QComboBox, QDialog, QHBoxLayout, QLabel, QPushButton, QVBoxLayout, QWidget

from windows.call.adaptive import CallTelemetry, VideoProfile
from windows.call.media_io import LiveAudioIO, LiveCameraCapture, LiveScreenCapture
from windows.database.models import Device
from windows.network.protocol import VIDEO_SOURCE_CAMERA, VIDEO_SOURCE_SCREEN
from windows.ui.icons import create_device_avatar


class IncomingCallDialog(QDialog):
    """Accept or decline an incoming KOY SHARE voice/video/screen call."""

    def __init__(self, sender: Device, mode: str, parent=None) -> None:
        super().__init__(parent)
        self.setWindowTitle("Incoming Call — KOY SHARE")
        self.setFixedSize(360, 260)
        self.setStyleSheet(
            "QDialog { background: #121A24; color: #F5F7FA; } "
            "QLabel { color: #F5F7FA; } "
            "QPushButton { border-radius: 18px; padding: 10px 22px; font-weight: 700; color: #FFF; border: none; }"
        )
        label_mode = {
            "audio": "Incoming Voice Call",
            "video": "Incoming Video Call",
            "screen": "Incoming Screen Share",
        }.get(mode, "Incoming Call")

        layout = QVBoxLayout(self)
        layout.setContentsMargins(24, 24, 24, 22)
        layout.setSpacing(10)

        avatar = QLabel()
        avatar.setAlignment(Qt.AlignmentFlag.AlignCenter)
        avatar.setPixmap(create_device_avatar(sender.device_name, sender.device_type, 76, online=True))
        layout.addWidget(avatar)

        name = QLabel(sender.device_name)
        name.setAlignment(Qt.AlignmentFlag.AlignCenter)
        name.setStyleSheet("font-size: 18px; font-weight: 700;")
        layout.addWidget(name)

        sub = QLabel(label_mode)
        sub.setAlignment(Qt.AlignmentFlag.AlignCenter)
        sub.setStyleSheet("color: #A8B5C4; font-size: 13px;")
        layout.addWidget(sub)

        btns = QHBoxLayout()
        btn_decline = QPushButton("Decline")
        btn_decline.setStyleSheet("background: #E53935;")
        btn_accept = QPushButton("Accept")
        btn_accept.setStyleSheet("background: #4DCD5E;")
        btn_decline.clicked.connect(self.reject)
        btn_accept.clicked.connect(self.accept)
        btns.addWidget(btn_decline)
        btns.addWidget(btn_accept)
        layout.addLayout(btns)


class ActiveCallWindow(QWidget):
    """Dark Telegram-style call window with remote video/screen canvas, PiP preview, and controls."""

    def __init__(self, controller, peer_name: str, initial_mode: str = "audio", parent=None) -> None:
        super().__init__(parent)
        self.controller = controller
        self.peer_name = peer_name
        self.setWindowTitle(f"KOY SHARE Call — {peer_name}")
        self.resize(900, 620)
        self.setStyleSheet(
            "QWidget { background: #0B1118; color: #F5F7FA; font-family: 'Segoe UI', sans-serif; } "
            "QPushButton { background: #1F2C3A; border: 1px solid #2F4052; border-radius: 22px; padding: 10px 18px; font-weight: 600; color: #FFF; } "
            "QPushButton:hover { background: #2D3F52; } "
            "QPushButton#EndBtn { background: #E53935; border: none; } "
            "QPushButton#ActiveBtn { background: #6B5CE7; border: none; }"
        )

        self._elapsed = 0
        self._muted = False
        self._cam_on = False
        self._screen_on = False
        self._closed = False

        self._audio_io = LiveAudioIO(on_mic_pcm=self._on_local_pcm, parent=self)
        self._cam = LiveCameraCapture(on_frame=self._on_local_cam, parent=self)
        self._screen = LiveScreenCapture(on_frame=self._on_local_screen, parent=self)

        root = QVBoxLayout(self)
        root.setContentsMargins(16, 12, 16, 16)
        root.setSpacing(10)

        # Top header
        top = QHBoxLayout()
        self._title_lbl = QLabel(peer_name)
        self._title_lbl.setStyleSheet("font-size: 18px; font-weight: 700;")
        self._telemetry_lbl = QLabel("TLS • Connecting...")
        self._telemetry_lbl.setStyleSheet(
            "background: #172434; color: #94A3B8; border: 1px solid #2A3B4F; "
            "border-radius: 10px; padding: 3px 10px; font-size: 11px; font-weight: 600;"
        )
        self._timer_lbl = QLabel("Connecting...")
        self._timer_lbl.setStyleSheet("color: #4DCD5E; font-size: 14px; font-weight: 600;")
        top.addWidget(self._title_lbl)
        top.addSpacing(10)
        top.addWidget(self._telemetry_lbl)
        top.addStretch()
        top.addWidget(self._timer_lbl)
        root.addLayout(top)

        # Main video / screen area
        stage = QHBoxLayout()
        self._remote_lbl = QLabel(f"Waiting for {peer_name}...")
        self._remote_lbl.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self._remote_lbl.setStyleSheet("background: #121B26; border-radius: 14px; font-size: 16px; color: #A8B5C4;")
        stage.addWidget(self._remote_lbl, 1)

        self._local_lbl = QLabel("Camera / Screen Off")
        self._local_lbl.setFixedSize(210, 150)
        self._local_lbl.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self._local_lbl.setStyleSheet("background: #182330; border-radius: 12px; color: #6C7883; font-size: 11px;")
        stage.addWidget(self._local_lbl, alignment=Qt.AlignmentFlag.AlignBottom)
        root.addLayout(stage, 1)

        # Control bar
        controls = QHBoxLayout()
        controls.setSpacing(12)
        controls.addStretch()
        self._btn_mute = QPushButton("Mic On")
        self._btn_cam = QPushButton("Camera Off")
        self._btn_screen = QPushButton("Share Screen")
        self._quality_combo = QComboBox()
        self._quality_combo.setStyleSheet(
            "QComboBox { background: #1F2C3A; border: 1px solid #2F4052; border-radius: 16px; padding: 8px 12px; color: #FFF; font-weight: 600; }"
        )
        for label, key in (
            ("Auto (Adaptive)", "auto"),
            ("720p @ 30fps", "720p30"),
            ("480p @ 20fps", "480p20"),
            ("360p @ 12fps", "360p12"),
            ("Audio Only", "audio_only"),
        ):
            self._quality_combo.addItem(label, key)
        cur_q = getattr(controller.config, "call_quality_mode", "auto")
        qi = self._quality_combo.findData(cur_q)
        if qi >= 0:
            self._quality_combo.setCurrentIndex(qi)
        self._quality_combo.currentIndexChanged.connect(self._on_quality_changed)

        self._btn_end = QPushButton("End Call")
        self._btn_end.setObjectName("EndBtn")
        for b in (self._btn_mute, self._btn_cam, self._btn_screen, self._quality_combo, self._btn_end):
            controls.addWidget(b)
        controls.addStretch()
        root.addLayout(controls)

        self._btn_mute.clicked.connect(self._toggle_mute)
        self._btn_cam.clicked.connect(self._toggle_camera)
        self._btn_screen.clicked.connect(self._toggle_screen)
        self._btn_end.clicked.connect(self.end_call)

        self._timer = QTimer(self)
        self._timer.setInterval(1000)
        self._timer.timeout.connect(self._tick)

        self._initial_mode = initial_mode

    def on_connected(self) -> None:
        self._timer.start()
        self._timer_lbl.setText("00:00")
        self._remote_lbl.setText(f"Connected with {self.peer_name}")
        self._audio_io.start()
        if self._initial_mode == "video":
            self._toggle_camera()
        elif self._initial_mode == "screen":
            self._toggle_screen()

    def on_remote_audio(self, pcm: bytes) -> None:
        self._audio_io.play_pcm(pcm)

    def on_remote_video(self, source: int, width: int, height: int, jpeg: bytes) -> None:
        img = QImage.fromData(jpeg, "JPEG")
        if not img.isNull():
            pm = QPixmap.fromImage(img).scaled(
                self._remote_lbl.size(),
                Qt.AspectRatioMode.KeepAspectRatio,
                Qt.TransformationMode.SmoothTransformation,
            )
            self._remote_lbl.setPixmap(pm)

    def on_remote_state(self, mic_muted: bool, video_source: str) -> None:
        state_bits = ["Muted" if mic_muted else "Speaking"]
        if video_source != "none":
            state_bits.append(f"Sharing {video_source}")
        self._title_lbl.setText(f"{self.peer_name}  ({' • '.join(state_bits)})")

    def on_telemetry(self, tel: CallTelemetry, profile: VideoProfile) -> None:
        self._cam.apply_profile(profile)
        self._screen.apply_profile(profile)
        if not profile.video_enabled and self._cam_on:
            self._local_lbl.setText("Audio Only Mode")
        if tel.rtt_ms > 220 or tel.loss_pct > 10.0:
            fg, border = "#F87171", "#7F1D1D"
        elif tel.rtt_ms > 90 or tel.loss_pct > 3.0:
            fg, border = "#FBBF24", "#78350F"
        else:
            fg, border = "#4ADE80", "#14532D"
        mode_tag = "WAN" if tel.network_mode == "online" else "LAN"
        self._telemetry_lbl.setText(f"{mode_tag} • {tel.summary_text}")
        self._telemetry_lbl.setStyleSheet(
            f"background: #172434; color: {fg}; border: 1px solid {border}; "
            "border-radius: 10px; padding: 3px 10px; font-size: 11px; font-weight: 600;"
        )

    def _on_quality_changed(self) -> None:
        mode = str(self._quality_combo.currentData() or "auto")
        self.controller.runtime.set_call_quality(mode)

    def _on_local_pcm(self, pcm: bytes) -> None:
        self.controller.runtime.send_call_audio(pcm)

    def _on_local_cam(self, w: int, h: int, jpeg: bytes, img: QImage) -> None:
        self.controller.runtime.send_call_video(VIDEO_SOURCE_CAMERA, w, h, jpeg)
        self._local_lbl.setPixmap(QPixmap.fromImage(img).scaled(self._local_lbl.size(), Qt.AspectRatioMode.KeepAspectRatio))

    def _on_local_screen(self, w: int, h: int, jpeg: bytes, img: QImage) -> None:
        self.controller.runtime.send_call_video(VIDEO_SOURCE_SCREEN, w, h, jpeg)
        self._local_lbl.setPixmap(QPixmap.fromImage(img).scaled(self._local_lbl.size(), Qt.AspectRatioMode.KeepAspectRatio))

    def _toggle_mute(self) -> None:
        self._muted = not self._muted
        self._audio_io.muted = self._muted
        self._btn_mute.setText("Muted" if self._muted else "Mic On")
        self._btn_mute.setObjectName("ActiveBtn" if self._muted else "")
        self._btn_mute.style().unpolish(self._btn_mute)
        self._btn_mute.style().polish(self._btn_mute)
        self.controller.runtime.update_call_state(self._muted, self._active_video_source())

    def _toggle_camera(self) -> None:
        if self._cam_on:
            self._cam.stop()
            self._cam_on = False
            self._btn_cam.setText("Camera Off")
            self._local_lbl.setText("Camera / Screen Off")
        else:
            if self._screen_on:
                self._toggle_screen()
            if self._cam.start():
                self._cam_on = True
                self._btn_cam.setText("Camera On")
        self.controller.runtime.update_call_state(self._muted, self._active_video_source())

    def _toggle_screen(self) -> None:
        if self._screen_on:
            self._screen.stop()
            self._screen_on = False
            self._btn_screen.setText("Share Screen")
            self._local_lbl.setText("Camera / Screen Off")
        else:
            if self._cam_on:
                self._toggle_camera()
            if self._screen.start():
                self._screen_on = True
                self._btn_screen.setText("Stop Share")
        self.controller.runtime.update_call_state(self._muted, self._active_video_source())

    def _active_video_source(self) -> str:
        if self._screen_on:
            return "screen"
        if self._cam_on:
            return "camera"
        return "none"

    def _tick(self) -> None:
        self._elapsed += 1
        m, s = divmod(self._elapsed, 60)
        self._timer_lbl.setText(f"{m:02d}:{s:02d}")

    def stop_media(self) -> None:
        self._timer.stop()
        self._audio_io.stop()
        self._cam.stop()
        self._screen.stop()

    def end_call(self) -> None:
        if self._closed:
            return
        self._closed = True
        self.stop_media()
        self.controller.runtime.end_call("Ended by user")
        self.close()

    def closeEvent(self, event) -> None:
        if not self._closed:
            self._closed = True
            self.stop_media()
            self.controller.runtime.end_call("Window closed")
        super().closeEvent(event)
