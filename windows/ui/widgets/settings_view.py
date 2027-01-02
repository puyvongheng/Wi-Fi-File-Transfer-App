"""Comprehensive Settings view covering all Section 11 requirements."""

from __future__ import annotations

import copy

from PySide6.QtCore import Qt, Signal
from PySide6.QtGui import QPixmap
from PySide6.QtWidgets import (
    QApplication,
    QCheckBox,
    QComboBox,
    QFileDialog,
    QFormLayout,
    QFrame,
    QHBoxLayout,
    QLabel,
    QLineEdit,
    QListWidget,
    QListWidgetItem,
    QPushButton,
    QScrollArea,
    QSpinBox,
    QVBoxLayout,
    QWidget,
)

from windows.app.config import APP_VERSION, AppConfig, request_windows_firewall_rules
from windows.app.controller import format_bytes, format_speed
from windows.app.i18n import LANGUAGES
from windows.discovery.interfaces import get_storage_stats, list_active_interfaces, list_reachable_endpoints
from windows.network.security import format_fingerprint_short
from windows.network.transport import QuicTransportAvailability
from windows.ui.icons import create_device_avatar
from windows.ui.media_preview import crop_center_pixmap


class SettingsView(QWidget):
    save_requested = Signal(object)  # AppConfig
    clear_history_requested = Signal()
    avatar_changed = Signal(str)  # image file path, or "" to clear
    cover_changed = Signal(str)  # image file path, or "" to clear
    connect_remote_requested = Signal(str, int)  # host, port
    remove_remote_requested = Signal(str, int)  # host, port
    back_clicked = Signal()

    def __init__(
        self,
        config: AppConfig,
        fingerprint: str,
        avatar_path=None,
        cover_path=None,
        parent=None,
    ) -> None:
        super().__init__(parent)
        self.setObjectName("ChatPane")
        self._base_config = copy.deepcopy(config)
        self._fingerprint = fingerprint
        self._avatar_path = avatar_path
        self._cover_path = cover_path

        root = QVBoxLayout(self)
        root.setContentsMargins(0, 0, 0, 0)

        header = QWidget()
        header.setObjectName("HeaderBar")
        header.setFixedHeight(64)
        hl = QHBoxLayout(header)
        hl.setContentsMargins(14, 8, 14, 8)
        self._btn_back = QPushButton("←")
        self._btn_back.setFixedSize(36, 36)
        self._btn_back.setVisible(False)
        self._btn_back.clicked.connect(self.back_clicked.emit)
        hl.addWidget(self._btn_back)
        title = QLabel("Settings")
        title.setObjectName("Title")
        hl.addWidget(title, 1)
        btn_save = QPushButton("Save Settings")
        btn_save.setObjectName("PrimaryButton")
        btn_save.clicked.connect(self._on_save)
        hl.addWidget(btn_save)
        root.addWidget(header)

        scroll = QScrollArea()
        scroll.setWidgetResizable(True)
        body = QWidget()
        bl = QVBoxLayout(body)
        bl.setContentsMargins(24, 18, 24, 24)
        bl.setSpacing(14)

        # Profile, Avatar & Cover Photo card
        prof_card = QFrame()
        prof_card.setObjectName("Card")
        prof_outer = QVBoxLayout(prof_card)
        prof_outer.setContentsMargins(16, 14, 16, 14)
        prof_outer.setSpacing(10)

        self._cover_preview = QLabel("Cover Banner (optional)")
        self._cover_preview.setFixedHeight(80)
        self._cover_preview.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self._cover_preview.setScaledContents(False)
        self._cover_preview.setStyleSheet(
            "border-radius: 12px; background: qlineargradient(x1:0,y1:0,x2:1,y2:1,"
            "stop:0 #2563EB, stop:0.55 #6366F1, stop:1 #38BDF8); "
            "color: rgba(255,255,255,0.88); font-weight: 600; font-size: 12px;"
        )
        prof_outer.addWidget(self._cover_preview)

        pl = QHBoxLayout()
        pl.setSpacing(14)

        self._avatar_preview = QLabel()
        self._avatar_preview.setFixedSize(72, 72)
        self._avatar_preview.setAlignment(Qt.AlignmentFlag.AlignCenter)
        pl.addWidget(self._avatar_preview)

        pcol = QVBoxLayout()
        pcol.setSpacing(6)
        ptitle = QLabel("Profile, Avatar & Cover")
        ptitle.setObjectName("SectionTitle")
        pcol.addWidget(ptitle)
        psub = QLabel("Your photo, cover banner, nickname, and bio sync automatically to online devices.")
        psub.setObjectName("Muted")
        pcol.addWidget(psub)
        pbtns = QHBoxLayout()
        btn_pick_av = QPushButton("Change Avatar...")
        btn_pick_av.setObjectName("PrimaryButton")
        btn_pick_av.clicked.connect(self._pick_avatar)
        btn_clear_av = QPushButton("Remove Avatar")
        btn_clear_av.clicked.connect(self._clear_avatar)
        btn_pick_cov = QPushButton("Change Cover...")
        btn_pick_cov.clicked.connect(self._pick_cover)
        btn_clear_cov = QPushButton("Remove Cover")
        btn_clear_cov.clicked.connect(self._clear_cover)
        pbtns.addWidget(btn_pick_av)
        pbtns.addWidget(btn_clear_av)
        pbtns.addWidget(btn_pick_cov)
        pbtns.addWidget(btn_clear_cov)
        pbtns.addStretch()
        pcol.addLayout(pbtns)
        pl.addLayout(pcol, 1)
        prof_outer.addLayout(pl)
        bl.addWidget(prof_card)

        # General card
        gen_card = QFrame()
        gen_card.setObjectName("Card")
        gf = QFormLayout(gen_card)
        gf.setContentsMargins(16, 14, 16, 14)
        gf.setSpacing(10)

        self._device_name = QLineEdit(config.device_name)
        gf.addRow("Nickname / Device name:", self._device_name)

        self._user_bio = QLineEdit(config.user_bio)
        self._user_bio.setMaxLength(160)
        self._user_bio.setPlaceholderText("e.g. Designer • Phnom Penh • Wi-Fi 6")
        gf.addRow("Bio / About:", self._user_bio)

        self._theme = QComboBox()
        self._theme.addItems(["dark", "light", "system"])
        self._theme.setCurrentText(config.theme)
        gf.addRow("Theme:", self._theme)

        self._lang = QComboBox()
        for code, label in LANGUAGES.items():
            self._lang.addItem(label, code)
        idx = self._lang.findData(config.language)
        if idx >= 0:
            self._lang.setCurrentIndex(idx)
        gf.addRow("Language:", self._lang)

        dl_row = QHBoxLayout()
        self._download_dir = QLineEdit(config.download_dir)
        btn_browse = QPushButton("Browse")
        btn_browse.clicked.connect(self._pick_download_dir)
        dl_row.addWidget(self._download_dir, 1)
        dl_row.addWidget(btn_browse)
        gf.addRow("Download destination:", dl_row)

        self._iface = QComboBox()
        self._iface.addItem("Auto (best LAN interface)", "auto")
        for iface in list_active_interfaces(include_loopback=False):
            label = f"{iface.name} ({', '.join(iface.ipv4_addresses)})"
            self._iface.addItem(label, iface.name)
        i_idx = self._iface.findData(config.preferred_interface)
        if i_idx >= 0:
            self._iface.setCurrentIndex(i_idx)
        gf.addRow("Network interface:", self._iface)

        self._max_transfers = QSpinBox()
        self._max_transfers.setRange(1, 16)
        self._max_transfers.setValue(config.max_simultaneous_transfers)
        gf.addRow("Max simultaneous transfers:", self._max_transfers)

        bl.addWidget(gen_card)

        # Behavior & Security card
        sec_card = QFrame()
        sec_card.setObjectName("Card")
        sl = QVBoxLayout(sec_card)
        sl.setContentsMargins(16, 14, 16, 14)
        sl.setSpacing(8)
        sec_title = QLabel("Discovery, Security & Notifications")
        sec_title.setObjectName("SectionTitle")
        sl.addWidget(sec_title)

        self._chk_discovery = QCheckBox("Automatic local network discovery (mDNS + UDP fallback)")
        self._chk_discovery.setChecked(config.auto_discovery)
        self._chk_autostart = QCheckBox("Launch KOY SHARE automatically when Windows starts")
        self._chk_autostart.setChecked(config.auto_start)
        self._chk_auto_trust = QCheckBox("Automatically accept transfers from trusted devices")
        self._chk_auto_trust.setChecked(config.auto_accept_trusted)
        self._chk_ask = QCheckBox("Ask before receiving from untrusted devices")
        self._chk_ask.setChecked(config.ask_before_receiving)
        self._chk_sha256 = QCheckBox("Verify SHA-256 file checksum (turn OFF for maximum Wi-Fi 6 / LAN speed)")
        self._chk_sha256.setChecked(config.verify_sha256)
        self._chk_notify = QCheckBox("Enable desktop notifications")
        self._chk_notify.setChecked(config.notifications_enabled)
        self._chk_n_start = QCheckBox("Notify when transfer starts")
        self._chk_n_start.setChecked(config.notify_on_start)
        self._chk_n_done = QCheckBox("Notify when transfer completes")
        self._chk_n_done.setChecked(config.notify_on_complete)
        self._chk_n_err = QCheckBox("Notify on failure or cancellation")
        self._chk_n_err.setChecked(config.notify_on_error)

        for chk in (
            self._chk_discovery,
            self._chk_autostart,
            self._chk_auto_trust,
            self._chk_ask,
            self._chk_sha256,
            self._chk_notify,
            self._chk_n_start,
            self._chk_n_done,
            self._chk_n_err,
        ):
            sl.addWidget(chk)

        btn_fw = QPushButton("Allow Windows Firewall (TCP 47890 + UDP 47891/47892)")
        btn_fw.setObjectName("PrimaryButton")
        btn_fw.clicked.connect(request_windows_firewall_rules)
        sl.addWidget(btn_fw)

        btn_clear = QPushButton("Clear Completed Transfer History")
        btn_clear.clicked.connect(self.clear_history_requested.emit)
        sl.addWidget(btn_clear)
        bl.addWidget(sec_card)

        # Online / Outside Local Network (WAN & Overlay VPN) card
        wan_card = QFrame()
        wan_card.setObjectName("Card")
        wl = QVBoxLayout(wan_card)
        wl.setContentsMargins(16, 14, 16, 14)
        wl.setSpacing(10)
        wan_title = QLabel("Online / Outside Local Network (WAN & Overlay VPN)")
        wan_title.setObjectName("SectionTitle")
        wl.addWidget(wan_title)
        wan_note = QLabel(
            "For video calls & transfers outside your Wi-Fi/LAN, connect both devices via an Overlay VPN "
            "(Tailscale, ZeroTier, or WireGuard) or port-forward TCP 47890 & UDP 47892. "
            "UDP media uses AES-256-GCM with automatic TLS fallback and adaptive resolution/FPS (720p@30 → 240p@6)."
        )
        wan_note.setObjectName("Muted")
        wan_note.setWordWrap(True)
        wl.addWidget(wan_note)

        wf = QFormLayout()
        wf.setSpacing(8)
        self._net_mode = QComboBox()
        self._net_mode.addItem("Local Network (LAN)", "local")
        self._net_mode.addItem("Online / Overlay VPN (WAN)", "online")
        ni = self._net_mode.findData(config.network_mode)
        if ni >= 0:
            self._net_mode.setCurrentIndex(ni)
        wf.addRow("Network mode:", self._net_mode)

        self._call_quality = QComboBox()
        for label, key in (
            ("Auto (Adaptive 720p@30 → 240p@6)", "auto"),
            ("720p @ 30fps (High)", "720p30"),
            ("480p @ 20fps (Balanced)", "480p20"),
            ("360p @ 12fps (Low Bandwidth)", "360p12"),
            ("Audio Only", "audio_only"),
        ):
            self._call_quality.addItem(label, key)
        qi = self._call_quality.findData(config.call_quality_mode)
        if qi >= 0:
            self._call_quality.setCurrentIndex(qi)
        wf.addRow("Video call quality:", self._call_quality)
        wl.addLayout(wf)

        self._chk_udp_media = QCheckBox(
            "Use Low-Latency Encrypted UDP Media for Calls (Port 47892, auto-fallback to TLS)"
        )
        self._chk_udp_media.setChecked(config.prefer_udp_media)
        wl.addWidget(self._chk_udp_media)

        # My reachable endpoints
        ep_hdr = QLabel("My Reachable Addresses (share with remote device):")
        ep_hdr.setStyleSheet("font-weight: 600; padding-top: 4px;")
        wl.addWidget(ep_hdr)
        endpoints = list_reachable_endpoints(config.tcp_port)
        if endpoints:
            for lbl_txt, ep_val in endpoints[:5]:
                erow = QHBoxLayout()
                erow.addWidget(QLabel(f"{lbl_txt}:  {ep_val}"), 1)
                cp = QPushButton("Copy")
                cp.setFixedWidth(64)
                cp.clicked.connect(lambda _=False, v=ep_val: QApplication.clipboard().setText(v))
                erow.addWidget(cp)
                wl.addLayout(erow)
        else:
            wl.addWidget(QLabel("No active network addresses detected."))

        # Connect remote peer inline
        rp_hdr = QLabel("Connect Remote Device (Virtual IP / Public IP:Port):")
        rp_hdr.setStyleSheet("font-weight: 600; padding-top: 6px;")
        wl.addWidget(rp_hdr)
        rp_row = QHBoxLayout()
        self._remote_host = QLineEdit()
        self._remote_host.setPlaceholderText("e.g. 100.x.y.z or remote IP / hostname")
        self._remote_port = QSpinBox()
        self._remote_port.setRange(1, 65535)
        self._remote_port.setValue(config.tcp_port)
        btn_connect_rp = QPushButton("Connect")
        btn_connect_rp.setObjectName("PrimaryButton")
        btn_connect_rp.clicked.connect(self._on_connect_remote)
        rp_row.addWidget(self._remote_host, 1)
        rp_row.addWidget(self._remote_port)
        rp_row.addWidget(btn_connect_rp)
        wl.addLayout(rp_row)

        self._remote_list = QListWidget()
        self._remote_list.setMaximumHeight(110)
        wl.addWidget(self._remote_list)
        rp_btns = QHBoxLayout()
        btn_rm_rp = QPushButton("Remove Selected Remote Peer")
        btn_rm_rp.clicked.connect(self._on_remove_remote)
        rp_btns.addWidget(btn_rm_rp)
        rp_btns.addStretch()
        wl.addLayout(rp_btns)
        self.set_remote_peers(config.remote_peers)

        bl.addWidget(wan_card)

        # Transfer Statistics card
        stats_card = QFrame()
        stats_card.setObjectName("Card")
        stl = QVBoxLayout(stats_card)
        stl.setContentsMargins(16, 14, 16, 14)
        stl.setSpacing(6)
        stats_title = QLabel("Transfer Statistics")
        stats_title.setObjectName("SectionTitle")
        stl.addWidget(stats_title)
        self._stat_completed = QLabel("Completed transfers: 0")
        self._stat_sent = QLabel("Total sent: 0 B")
        self._stat_recv = QLabel("Total received: 0 B")
        self._stat_avg = QLabel("Average speed: 0 B/s")
        self._stat_peak = QLabel("Peak speed: 0 B/s")
        for lbl in (self._stat_completed, self._stat_sent, self._stat_recv, self._stat_avg, self._stat_peak):
            lbl.setObjectName("Secondary")
            stl.addWidget(lbl)
        bl.addWidget(stats_card)

        # Storage & About card
        about_card = QFrame()
        about_card.setObjectName("Card")
        al = QVBoxLayout(about_card)
        al.setContentsMargins(16, 14, 16, 14)
        al.setSpacing(5)
        about_title = QLabel(f"About KOY SHARE v{APP_VERSION}")
        about_title.setStyleSheet("font-size: 15px; font-weight: 700;")
        al.addWidget(about_title)

        free_b, total_b = get_storage_stats(config.download_dir)
        al.addWidget(QLabel(f"Protocol: KSP/1.0 over TLS 1.3 (ECDSA P-256)"))
        al.addWidget(QLabel(f"Device Key ID: {format_fingerprint_short(self._fingerprint)}"))
        al.addWidget(QLabel(f"Transport: {QuicTransportAvailability.status_message()}"))
        al.addWidget(
            QLabel(
                f"Download disk space: {format_bytes(free_b)} free of {format_bytes(total_b)}"
                if total_b > 0
                else "Download disk space: unavailable"
            )
        )
        al.addWidget(QLabel("Offline local-network sharing — no cloud, no accounts, no tracking."))
        bl.addWidget(about_card)
        bl.addStretch()

        scroll.setWidget(body)
        root.addWidget(scroll, 1)
        self.set_avatar_path(self._avatar_path)
        self.set_cover_path(self._cover_path)

    def set_compact_mode(self, compact: bool) -> None:
        self._btn_back.setVisible(compact)

    def set_avatar_path(self, avatar_path) -> None:
        self._avatar_path = avatar_path
        self._avatar_preview.setPixmap(
            create_device_avatar(
                self._device_name.text().strip() or self._base_config.device_name,
                self._base_config.device_type,
                size=72,
                online=False,
                avatar_path=avatar_path,
            )
        )

    def set_transfer_stats(self, stats: dict[str, int | float]) -> None:
        self._stat_completed.setText(f"Completed transfers: {int(stats.get('completed_count', 0))}")
        self._stat_sent.setText(f"Total sent: {format_bytes(int(stats.get('total_sent_bytes', 0)))}")
        self._stat_recv.setText(f"Total received: {format_bytes(int(stats.get('total_received_bytes', 0)))}")
        self._stat_avg.setText(f"Average speed: {format_speed(float(stats.get('avg_speed_bps', 0.0)))}")
        self._stat_peak.setText(f"Peak speed: {format_speed(float(stats.get('peak_speed_bps', 0.0)))}")

    def set_cover_path(self, cover_path) -> None:
        self._cover_path = cover_path
        if cover_path:
            pm = QPixmap(str(cover_path))
            if not pm.isNull():
                cropped = crop_center_pixmap(pm, 640, 80, radius=12)
                self._cover_preview.setPixmap(cropped)
                self._cover_preview.setText("")
                self._cover_preview.setStyleSheet("border-radius: 12px; background: transparent;")
                return
        self._cover_preview.clear()
        self._cover_preview.setText("Cover Banner (optional)")
        self._cover_preview.setStyleSheet(
            "border-radius: 12px; background: qlineargradient(x1:0,y1:0,x2:1,y2:1,"
            "stop:0 #2563EB, stop:0.55 #6366F1, stop:1 #38BDF8); "
            "color: rgba(255,255,255,0.88); font-weight: 600; font-size: 12px;"
        )

    def _pick_avatar(self) -> None:
        path, _ = QFileDialog.getOpenFileName(
            self,
            "Choose Profile Avatar",
            "",
            "Images (*.png *.jpg *.jpeg *.webp *.bmp)",
        )
        if path:
            self.avatar_changed.emit(path)

    def _clear_avatar(self) -> None:
        self.avatar_changed.emit("")

    def _pick_cover(self) -> None:
        path, _ = QFileDialog.getOpenFileName(
            self,
            "Choose Cover Banner",
            "",
            "Images (*.png *.jpg *.jpeg *.webp *.bmp)",
        )
        if path:
            self.cover_changed.emit(path)

    def _clear_cover(self) -> None:
        self.cover_changed.emit("")

    def _pick_download_dir(self) -> None:
        folder = QFileDialog.getExistingDirectory(self, "Choose Download Destination", self._download_dir.text())
        if folder:
            self._download_dir.setText(folder)

    def set_remote_peers(self, peers: list[dict]) -> None:
        self._remote_list.clear()
        for entry in peers or []:
            host = str(entry.get("host") or "")
            port = int(entry.get("port") or 47890)
            name = str(entry.get("name") or host)
            item = QListWidgetItem(f"{name}  —  {host}:{port}")
            item.setData(Qt.ItemDataRole.UserRole, (host, port))
            self._remote_list.addItem(item)

    def _on_connect_remote(self) -> None:
        raw = self._remote_host.text().strip()
        if not raw:
            return
        port = int(self._remote_port.value())
        if ":" in raw and raw.count(":") == 1:
            h, p = raw.rsplit(":", 1)
            raw = h.strip()
            if p.isdigit():
                port = max(1, min(65535, int(p)))
        self.connect_remote_requested.emit(raw, port)

    def _on_remove_remote(self) -> None:
        item = self._remote_list.currentItem()
        if item is None:
            return
        data = item.data(Qt.ItemDataRole.UserRole)
        if data:
            self.remove_remote_requested.emit(str(data[0]), int(data[1]))

    def _on_save(self) -> None:
        cfg = copy.deepcopy(self._base_config)
        cfg.device_name = self._device_name.text().strip() or cfg.device_name
        cfg.user_bio = self._user_bio.text().strip()[:160]
        cfg.theme = self._theme.currentText()
        cfg.language = str(self._lang.currentData() or "en")
        cfg.download_dir = self._download_dir.text().strip() or cfg.download_dir
        cfg.preferred_interface = str(self._iface.currentData() or "auto")
        cfg.max_simultaneous_transfers = int(self._max_transfers.value())
        cfg.auto_discovery = self._chk_discovery.isChecked()
        cfg.auto_start = self._chk_autostart.isChecked()
        cfg.auto_accept_trusted = self._chk_auto_trust.isChecked()
        cfg.ask_before_receiving = self._chk_ask.isChecked()
        cfg.verify_sha256 = self._chk_sha256.isChecked()
        cfg.notifications_enabled = self._chk_notify.isChecked()
        cfg.notify_on_start = self._chk_n_start.isChecked()
        cfg.notify_on_complete = self._chk_n_done.isChecked()
        cfg.notify_on_error = self._chk_n_err.isChecked()
        cfg.network_mode = str(self._net_mode.currentData() or "local")
        cfg.call_quality_mode = str(self._call_quality.currentData() or "auto")
        cfg.prefer_udp_media = self._chk_udp_media.isChecked()
        self._base_config = copy.deepcopy(cfg)
        self.save_requested.emit(cfg)
