"""Right info panel showing device metadata, storage bar, trust controls, active transfers, and shared files."""

from __future__ import annotations

from datetime import datetime

from PySide6.QtCore import QEvent, Qt, Signal
from PySide6.QtGui import QPixmap
from PySide6.QtWidgets import (
    QApplication,
    QDialog,
    QFrame,
    QHBoxLayout,
    QLabel,
    QListWidget,
    QListWidgetItem,
    QProgressBar,
    QPushButton,
    QScrollArea,
    QVBoxLayout,
    QWidget,
)

from windows.app.controller import format_bytes
from windows.database.models import Device, DeviceGroup, Transfer
from windows.network.security import format_fingerprint_short
from windows.ui.icons import create_device_avatar
from windows.ui.media_preview import crop_center_pixmap


def _format_last_seen(last_seen_ms: int, online: bool) -> str:
    if online:
        return "Online now"
    if last_seen_ms and last_seen_ms > 0:
        return f"Last seen: {datetime.fromtimestamp(last_seen_ms / 1000.0).strftime('%Y-%m-%d %H:%M')}"
    return "Offline"


class DeviceInfoPanel(QWidget):
    """Right-hand panel inspired by Telegram Desktop's chat info sidebar."""

    trust_changed = Signal(str, str)  # device_id, new_status
    edit_group_clicked = Signal(str)  # group_id
    delete_group_clicked = Signal(str)  # group_id
    open_transfer_clicked = Signal(str)  # transfer_id
    avatar_clicked = Signal(str)  # device_id
    call_requested = Signal(str, str)  # device_id, mode
    ping_requested = Signal(str)  # device_id

    def __init__(self, parent=None) -> None:
        super().__init__(parent)
        self.setObjectName("InfoPanel")
        self.setMinimumWidth(250)
        self.setMaximumWidth(320)
        self._device_id: str | None = None

        root = QVBoxLayout(self)
        root.setContentsMargins(16, 16, 16, 16)
        root.setSpacing(12)

        header = QLabel("Device Info")
        header.setStyleSheet("font-size: 15px; font-weight: 700;")
        root.addWidget(header)

        # Optional cover banner
        self._cover_banner = QLabel()
        self._cover_banner.setFixedHeight(72)
        self._cover_banner.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self._cover_banner.setVisible(False)
        root.addWidget(self._cover_banner)

        # Avatar & name
        self._avatar = QLabel()
        self._avatar.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self._avatar.setCursor(Qt.CursorShape.PointingHandCursor)
        self._avatar.setToolTip("Click to view profile")
        self._avatar.installEventFilter(self)
        root.addWidget(self._avatar)

        self._name = QLabel("No device selected")
        self._name.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self._name.setStyleSheet("font-size: 16px; font-weight: 700;")
        self._status = QLabel("Select a device to inspect details")
        self._status.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self._status.setObjectName("Muted")
        root.addWidget(self._name)
        root.addWidget(self._status)

        self._bio_lbl = QLabel()
        self._bio_lbl.setWordWrap(True)
        self._bio_lbl.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self._bio_lbl.setStyleSheet(
            "background: rgba(56, 189, 248, 0.14); border: 1px solid rgba(56, 189, 248, 0.35); "
            "border-radius: 10px; padding: 6px 10px; font-size: 12px; font-weight: 500;"
        )
        self._bio_lbl.setVisible(False)
        root.addWidget(self._bio_lbl)

        # Metadata card
        meta_card = QFrame()
        meta_card.setObjectName("Card")
        ml = QVBoxLayout(meta_card)
        ml.setContentsMargins(12, 10, 12, 10)
        ml.setSpacing(5)
        self._os_lbl = QLabel("OS: —")
        self._type_lbl = QLabel("Type: —")
        self._addr_lbl = QLabel("Network: —")
        self._seen_lbl = QLabel("Last seen: —")
        self._fp_lbl = QLabel("Key ID: —")
        self._fp_lbl.setWordWrap(True)
        for lbl in (self._os_lbl, self._type_lbl, self._addr_lbl, self._seen_lbl, self._fp_lbl):
            lbl.setObjectName("Secondary")
            ml.addWidget(lbl)
        root.addWidget(meta_card)

        # Storage bar
        storage_card = QFrame()
        storage_card.setObjectName("Card")
        sl = QVBoxLayout(storage_card)
        sl.setContentsMargins(12, 10, 12, 10)
        sl.setSpacing(6)
        s_title = QLabel("Storage")
        s_title.setObjectName("SectionTitle")
        self._storage_bar = QProgressBar()
        self._storage_bar.setRange(0, 100)
        self._storage_bar.setTextVisible(False)
        self._storage_lbl = QLabel("Unavailable")
        self._storage_lbl.setObjectName("Muted")
        sl.addWidget(s_title)
        sl.addWidget(self._storage_bar)
        sl.addWidget(self._storage_lbl)
        root.addWidget(storage_card)

        # Trust / block / ping buttons
        btn_row = QHBoxLayout()
        self._btn_trust = QPushButton("Trust")
        self._btn_trust.setObjectName("PrimaryButton")
        self._btn_block = QPushButton("Block")
        self._btn_block.setObjectName("DangerButton")
        self._btn_ping = QPushButton("Ping")
        self._btn_trust.clicked.connect(self._toggle_trust)
        self._btn_block.clicked.connect(self._toggle_block)
        self._btn_ping.clicked.connect(self._on_ping_clicked)
        btn_row.addWidget(self._btn_trust)
        btn_row.addWidget(self._btn_block)
        btn_row.addWidget(self._btn_ping)
        root.addLayout(btn_row)

        self._ping_status_lbl = QLabel("")
        self._ping_status_lbl.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self._ping_status_lbl.setWordWrap(True)
        self._ping_status_lbl.setStyleSheet("font-size: 11px; font-weight: 600; color: #34D399;")
        self._ping_status_lbl.setVisible(False)
        root.addWidget(self._ping_status_lbl)

        # Shared files history
        sf_lbl = QLabel("SHARED FILES")
        sf_lbl.setObjectName("Muted")
        sf_lbl.setStyleSheet("font-weight: 700; letter-spacing: 0.7px; padding-top: 4px;")
        root.addWidget(sf_lbl)

        self._shared_list = QListWidget()
        self._shared_list.itemDoubleClicked.connect(self._on_shared_item_activated)
        root.addWidget(self._shared_list, 1)

        self._current_trust = "unknown"
        self._group_id: str | None = None
        self._btn_trust.setEnabled(False)
        self._btn_block.setEnabled(False)
        self._btn_ping.setEnabled(False)

    def show_group(self, group: DeviceGroup, members: list[Device], transfers: list[Transfer]) -> None:
        self._device_id = None
        self._group_id = group.id
        self._cover_banner.setVisible(False)
        self._bio_lbl.setVisible(False)
        self._ping_status_lbl.setVisible(False)
        online_cnt = sum(1 for m in members if m.connection_status == "online")
        self._avatar.setPixmap(create_device_avatar(group.name, "desktop", 72, online=online_cnt > 0))
        self._name.setText(group.name)
        self._status.setText(f"Group • {len(members)} members ({online_cnt} online)")
        self._os_lbl.setText("Mode: Simultaneous fan-out")
        self._type_lbl.setText("Protocol: KSP/1.0 TLS 1.3")
        self._addr_lbl.setText("Shared chunk cache: Enabled")
        self._seen_lbl.setText(f"Active: {online_cnt} online")
        self._fp_lbl.setText("Each member has independent progress & checksum.")
        self._storage_bar.setValue(int(online_cnt / len(members) * 100) if members else 0)
        self._storage_lbl.setText(f"{online_cnt} of {len(members)} member(s) online")

        self._btn_trust.setEnabled(True)
        self._btn_block.setEnabled(True)
        self._btn_ping.setEnabled(False)
        self._btn_trust.setText("Edit Group")
        self._btn_block.setText("Delete Group")

        self._shared_list.clear()
        for m in members:
            dot = "●" if m.connection_status == "online" else "○"
            item = QListWidgetItem(f"{dot} {m.device_name} ({m.operating_system.capitalize()})")
            self._shared_list.addItem(item)
        for tr in transfers[:15]:
            item = QListWidgetItem(f"↑ {tr.file_name} ({format_bytes(tr.file_size)})")
            self._shared_list.addItem(item)

    def show_device(
        self,
        device: Device | None,
        transfers: list[Transfer],
        avatar_path=None,
        cover_path=None,
        bio: str = "",
    ) -> None:
        self._group_id = None
        if device is None:
            self._device_id = None
            self._cover_banner.setVisible(False)
            self._bio_lbl.setVisible(False)
            self._ping_status_lbl.setVisible(False)
            self._name.setText("All Devices")
            self._status.setText("Broadcast group")
            self._os_lbl.setText("OS: Cross-platform (Windows & Android)")
            self._type_lbl.setText("Protocol: KSP/1.0 over TLS 1.3")
            self._addr_lbl.setText("Discovery: mDNS + UDP fallback")
            self._seen_lbl.setText("Last seen: —")
            self._fp_lbl.setText("Key ID: Per-device ECDSA P-256")
            self._storage_lbl.setText("Select a specific device")
            self._storage_bar.setValue(0)
            self._btn_trust.setEnabled(False)
            self._btn_block.setEnabled(False)
            self._btn_ping.setEnabled(False)
            self._shared_list.clear()
            return

        if self._device_id != device.id:
            self._ping_status_lbl.setText("")
            self._ping_status_lbl.setVisible(False)

        self._device_id = device.id
        self._current_trust = device.trust_status
        online = device.connection_status == "online"

        cover_shown = False
        if cover_path:
            cov_pm = QPixmap(str(cover_path))
            if not cov_pm.isNull():
                self._cover_banner.setPixmap(crop_center_pixmap(cov_pm, 280, 72, radius=10))
                cover_shown = True
        self._cover_banner.setVisible(cover_shown)

        self._avatar.setPixmap(
            create_device_avatar(device.device_name, device.device_type, 72, online=online, avatar_path=avatar_path)
        )
        self._name.setText(device.device_name)
        self._status.setText(f"{'Online' if online else 'Offline'} • {device.trust_status.capitalize()}")
        clean_bio = (bio or "").strip()
        if clean_bio:
            self._bio_lbl.setText(f"✨ {clean_bio}")
            self._bio_lbl.setVisible(True)
        else:
            self._bio_lbl.setVisible(False)
        self._os_lbl.setText(f"OS: {device.operating_system.capitalize()} {device.os_version}".strip())
        self._type_lbl.setText(f"Type: {device.device_type.capitalize()}")
        self._addr_lbl.setText(f"Endpoint: {device.network_address}:{device.port}")
        self._seen_lbl.setText(_format_last_seen(device.last_seen, online))
        fp_text = format_fingerprint_short(device.public_identity) if device.public_identity else "Pending TLS handshake"
        self._fp_lbl.setText(f"Key ID: {fp_text}")

        if device.storage_total_bytes > 0:
            used = max(0, device.storage_total_bytes - device.storage_free_bytes)
            pct = int(used / device.storage_total_bytes * 100)
            self._storage_bar.setValue(pct)
            self._storage_lbl.setText(
                f"{format_bytes(device.storage_free_bytes)} free of {format_bytes(device.storage_total_bytes)}"
            )
        else:
            self._storage_bar.setValue(0)
            self._storage_lbl.setText("Storage info unavailable")

        self._btn_trust.setEnabled(True)
        self._btn_block.setEnabled(True)
        self._btn_ping.setEnabled(True)
        self._btn_trust.setText("Untrust" if device.trust_status == "trusted" else "Trust Device")
        self._btn_block.setText("Unblock" if device.trust_status == "blocked" else "Block")

        self._shared_list.clear()
        for tr in transfers[:25]:
            arrow = "↑" if tr.direction == "outgoing" else "↓"
            item = QListWidgetItem(f"{arrow} {tr.file_name}  ({format_bytes(tr.file_size)})")
            item.setData(Qt.ItemDataRole.UserRole, tr.transfer_id)
            item.setToolTip(f"{tr.status} • Double-click to open")
            self._shared_list.addItem(item)

    def eventFilter(self, watched, event) -> bool:
        if watched is self._avatar and self._device_id:
            if event.type() == QEvent.Type.MouseButtonRelease and event.button() == Qt.MouseButton.LeftButton:
                self.avatar_clicked.emit(self._device_id)
                return True
        return super().eventFilter(watched, event)

    def _on_shared_item_activated(self, item: QListWidgetItem) -> None:
        tid = item.data(Qt.ItemDataRole.UserRole)
        if tid:
            self.open_transfer_clicked.emit(str(tid))

    def _toggle_trust(self) -> None:
        if self._group_id:
            self.edit_group_clicked.emit(self._group_id)
            return
        if not self._device_id:
            return
        new_status = "unknown" if self._current_trust == "trusted" else "trusted"
        self.trust_changed.emit(self._device_id, new_status)

    def _toggle_block(self) -> None:
        if self._group_id:
            self.delete_group_clicked.emit(self._group_id)
            return
        if not self._device_id:
            return
        new_status = "unknown" if self._current_trust == "blocked" else "blocked"
        self.trust_changed.emit(self._device_id, new_status)

    def _on_ping_clicked(self) -> None:
        if not self._device_id:
            return
        self._ping_status_lbl.setText("Pinging...")
        self._ping_status_lbl.setStyleSheet("font-size: 11px; font-weight: 600; color: #38BDF8;")
        self._ping_status_lbl.setVisible(True)
        self.ping_requested.emit(self._device_id)

    def set_ping_result(self, device_id: str, ok: bool, message: str) -> None:
        if device_id != self._device_id:
            return
        color = "#34D399" if ok else "#FB7185"
        self._ping_status_lbl.setText(message)
        self._ping_status_lbl.setStyleSheet(f"font-size: 11px; font-weight: 600; color: {color};")
        self._ping_status_lbl.setVisible(True)


class DeviceProfileDialog(QDialog):
    """Telegram-style full device profile popup showing metadata, storage, actions, and shared files."""

    call_requested = Signal(str, str)  # device_id, mode
    trust_changed = Signal(str, str)  # device_id, new_status
    open_transfer_clicked = Signal(str)  # transfer_id
    ping_requested = Signal(str)  # device_id

    def __init__(
        self,
        device: Device,
        transfers: list[Transfer],
        avatar_path=None,
        cover_path=None,
        bio: str = "",
        parent=None,
    ) -> None:
        super().__init__(parent)
        self._device = device
        self.setWindowTitle(f"{device.device_name} — Device Profile")
        self.resize(440, 660)
        self.setMinimumWidth(380)

        outer = QVBoxLayout(self)
        outer.setContentsMargins(0, 0, 0, 12)
        outer.setSpacing(8)

        scroll = QScrollArea()
        scroll.setWidgetResizable(True)
        scroll.setFrameShape(QFrame.Shape.NoFrame)
        body = QWidget()
        layout = QVBoxLayout(body)
        layout.setContentsMargins(18, 16, 18, 12)
        layout.setSpacing(12)

        online = device.connection_status == "online"

        # Cover banner (if peer uploaded one)
        if cover_path:
            cov_pm = QPixmap(str(cover_path))
            if not cov_pm.isNull():
                cov_lbl = QLabel()
                cov_lbl.setFixedHeight(110)
                cov_lbl.setAlignment(Qt.AlignmentFlag.AlignCenter)
                cov_lbl.setPixmap(crop_center_pixmap(cov_pm, 396, 110, radius=14))
                layout.addWidget(cov_lbl)

        # Hero avatar
        av_lbl = QLabel()
        av_lbl.setAlignment(Qt.AlignmentFlag.AlignCenter)
        av_lbl.setPixmap(
            create_device_avatar(device.device_name, device.device_type, 108, online=online, avatar_path=avatar_path)
        )
        layout.addWidget(av_lbl)

        name_lbl = QLabel(device.device_name)
        name_lbl.setAlignment(Qt.AlignmentFlag.AlignCenter)
        name_lbl.setStyleSheet("font-size: 19px; font-weight: 800;")
        layout.addWidget(name_lbl)

        clean_bio = (bio or "").strip()
        if clean_bio:
            bio_lbl = QLabel(f"✨ {clean_bio}")
            bio_lbl.setWordWrap(True)
            bio_lbl.setAlignment(Qt.AlignmentFlag.AlignCenter)
            bio_lbl.setStyleSheet(
                "background: rgba(56, 189, 248, 0.14); border: 1px solid rgba(56, 189, 248, 0.35); "
                "border-radius: 12px; padding: 8px 12px; font-size: 13px; font-weight: 500;"
            )
            layout.addWidget(bio_lbl)

        status_lbl = QLabel(
            f"{_format_last_seen(device.last_seen, online)}  •  {device.trust_status.capitalize()}"
        )
        status_lbl.setAlignment(Qt.AlignmentFlag.AlignCenter)
        status_lbl.setStyleSheet(f"color: {'#4ADE80' if online else '#94A3B8'}; font-size: 12px;")
        layout.addWidget(status_lbl)

        # Quick action buttons
        actions = QHBoxLayout()
        actions.setSpacing(8)
        for label, mode in (("Call", "audio"), ("Video", "video"), ("Screen", "screen")):
            btn = QPushButton(label)
            btn.setEnabled(online)
            btn.clicked.connect(lambda _=False, m=mode: (self.call_requested.emit(device.id, m), self.accept()))
            actions.addWidget(btn)
        btn_ping = QPushButton("Ping")
        btn_ping.clicked.connect(self._on_ping_clicked)
        actions.addWidget(btn_ping)
        layout.addLayout(actions)

        self._ping_status_lbl = QLabel("")
        self._ping_status_lbl.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self._ping_status_lbl.setWordWrap(True)
        self._ping_status_lbl.setStyleSheet("font-size: 12px; font-weight: 600;")
        self._ping_status_lbl.setVisible(False)
        layout.addWidget(self._ping_status_lbl)

        # Device details card
        details = QFrame()
        details.setObjectName("Card")
        dl = QVBoxLayout(details)
        dl.setContentsMargins(14, 12, 14, 12)
        dl.setSpacing(7)
        d_title = QLabel("DEVICE DETAILS")
        d_title.setObjectName("SectionTitle")
        dl.addWidget(d_title)

        endpoint = f"{device.network_address}:{device.port}" if device.network_address else "Unavailable"
        fp_short = format_fingerprint_short(device.public_identity) if device.public_identity else "Pending TLS handshake"

        def _info_row(label: str, value: str, copy_value: str | None = None) -> None:
            row = QHBoxLayout()
            col = QVBoxLayout()
            col.setSpacing(1)
            k = QLabel(label)
            k.setObjectName("Muted")
            v = QLabel(value)
            v.setWordWrap(True)
            v.setTextInteractionFlags(Qt.TextInteractionFlag.TextSelectableByMouse)
            col.addWidget(k)
            col.addWidget(v)
            row.addLayout(col, 1)
            if copy_value:
                cp = QPushButton("Copy")
                cp.setFixedWidth(56)
                cp.clicked.connect(lambda _=False, txt=copy_value: QApplication.clipboard().setText(txt))
                row.addWidget(cp)
            dl.addLayout(row)

        _info_row("Operating System", f"{device.operating_system.capitalize()} {device.os_version}".strip())
        _info_row("Device Type", device.device_type.capitalize())
        _info_row("Network Endpoint", endpoint, copy_value=endpoint if device.network_address else None)
        _info_row("Security Key ID", fp_short, copy_value=device.public_identity or None)
        _info_row("Device ID", device.id, copy_value=device.id)
        layout.addWidget(details)

        # Storage card
        storage = QFrame()
        storage.setObjectName("Card")
        sl = QVBoxLayout(storage)
        sl.setContentsMargins(14, 12, 14, 12)
        sl.setSpacing(6)
        s_hdr = QLabel("STORAGE")
        s_hdr.setObjectName("SectionTitle")
        bar = QProgressBar()
        bar.setRange(0, 100)
        bar.setTextVisible(False)
        if device.storage_total_bytes > 0:
            used = max(0, device.storage_total_bytes - device.storage_free_bytes)
            bar.setValue(int(used / device.storage_total_bytes * 100))
            s_txt = QLabel(f"{format_bytes(device.storage_free_bytes)} free of {format_bytes(device.storage_total_bytes)}")
        else:
            bar.setValue(0)
            s_txt = QLabel("Storage information unavailable")
        s_txt.setObjectName("Muted")
        sl.addWidget(s_hdr)
        sl.addWidget(bar)
        sl.addWidget(s_txt)
        layout.addWidget(storage)

        # Shared files card
        sf_hdr = QLabel(f"SHARED FILES ({len(transfers)})")
        sf_hdr.setObjectName("SectionTitle")
        layout.addWidget(sf_hdr)
        sf_list = QListWidget()
        sf_list.setMaximumHeight(180)
        for tr in transfers[:20]:
            arrow = "↑" if tr.direction == "outgoing" else "↓"
            item = QListWidgetItem(f"{arrow} {tr.file_name}  ({format_bytes(tr.file_size)})")
            item.setData(Qt.ItemDataRole.UserRole, tr.transfer_id)
            item.setToolTip(f"{tr.status} • Double-click to open")
            sf_list.addItem(item)
        sf_list.itemDoubleClicked.connect(
            lambda it: self.open_transfer_clicked.emit(str(it.data(Qt.ItemDataRole.UserRole)))
            if it.data(Qt.ItemDataRole.UserRole)
            else None
        )
        layout.addWidget(sf_list)

        scroll.setWidget(body)
        outer.addWidget(scroll, 1)

        # Footer trust / block / close buttons
        footer = QHBoxLayout()
        footer.setContentsMargins(18, 0, 18, 0)
        footer.setSpacing(8)
        btn_trust = QPushButton("Untrust" if device.trust_status == "trusted" else "Trust Device")
        btn_trust.setObjectName("PrimaryButton")
        btn_trust.clicked.connect(
            lambda: (
                self.trust_changed.emit(device.id, "unknown" if device.trust_status == "trusted" else "trusted"),
                self.accept(),
            )
        )
        btn_block = QPushButton("Unblock" if device.trust_status == "blocked" else "Block Device")
        btn_block.setObjectName("DangerButton")
        btn_block.clicked.connect(
            lambda: (
                self.trust_changed.emit(device.id, "unknown" if device.trust_status == "blocked" else "blocked"),
                self.accept(),
            )
        )
        btn_close = QPushButton("Close")
        btn_close.clicked.connect(self.accept)
        footer.addWidget(btn_trust)
        footer.addWidget(btn_block)
        footer.addStretch()
        footer.addWidget(btn_close)
        outer.addLayout(footer)

    def _on_ping_clicked(self) -> None:
        self._ping_status_lbl.setText("Pinging...")
        self._ping_status_lbl.setStyleSheet("font-size: 12px; font-weight: 600; color: #38BDF8;")
        self._ping_status_lbl.setVisible(True)
        self.ping_requested.emit(self._device.id)

    def set_ping_result(self, ok: bool, message: str) -> None:
        color = "#34D399" if ok else "#FB7185"
        self._ping_status_lbl.setText(message)
        self._ping_status_lbl.setStyleSheet(f"font-size: 12px; font-weight: 600; color: {color};")
        self._ping_status_lbl.setVisible(True)
