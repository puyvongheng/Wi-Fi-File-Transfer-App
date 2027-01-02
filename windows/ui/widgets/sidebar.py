"""Left Telegram-style sidebar with search, groups, multi-select, and right-click context menus."""

from __future__ import annotations

from datetime import datetime
from pathlib import Path
from typing import Callable

from PySide6.QtCore import QPoint, QSize, Qt, QTimer, Signal
from PySide6.QtWidgets import (
    QCheckBox,
    QHBoxLayout,
    QLabel,
    QLineEdit,
    QListWidget,
    QListWidgetItem,
    QMenu,
    QPushButton,
    QVBoxLayout,
    QWidget,
)

from windows.database.models import Device, DeviceGroup
from windows.ui.icons import create_app_logo_pixmap, create_device_avatar, create_ui_icon

ALL_DEVICES_ID = "__all_devices__"
GROUP_ID_PREFIX = "group:"


class _DeviceRowWidget(QWidget):
    toggled = Signal(str, bool)

    def __init__(
        self,
        device: Device,
        select_mode: bool = False,
        checked: bool = False,
        avatar_path: Path | None = None,
        last_preview: str = "",
        last_ts: int = 0,
        unread_count: int = 0,
        parent=None,
    ) -> None:
        super().__init__(parent)
        self.device_id = device.id
        row = QHBoxLayout(self)
        row.setContentsMargins(6, 5, 6, 5)
        row.setSpacing(8)

        self._checkbox: QCheckBox | None = None
        if select_mode:
            cb = QCheckBox()
            cb.setChecked(checked)
            cb.toggled.connect(lambda val, did=device.id: self.toggled.emit(did, val))
            row.addWidget(cb)
            self._checkbox = cb

        avatar = QLabel()
        avatar.setPixmap(
            create_device_avatar(
                device.device_name,
                device.device_type,
                size=40,
                online=(device.connection_status == "online"),
                avatar_path=avatar_path,
            )
        )
        avatar.setFixedSize(40, 40)
        row.addWidget(avatar)

        text_col = QVBoxLayout()
        text_col.setSpacing(2)
        top = QHBoxLayout()
        top.setSpacing(5)
        name_lbl = QLabel(device.device_name)
        name_lbl.setStyleSheet("font-weight: 600; font-size: 13px;")
        top.addWidget(name_lbl, 1)

        if device.trust_status == "trusted":
            badge = QLabel("TRUSTED")
            badge.setStyleSheet(
                "color: #4DCD5E; font-size: 9px; font-weight: 700; padding: 1px 4px; "
                "border: 1px solid #4DCD5E; border-radius: 4px;"
            )
            top.addWidget(badge)
        elif device.trust_status == "blocked":
            badge = QLabel("BLOCKED")
            badge.setStyleSheet(
                "color: #E53935; font-size: 9px; font-weight: 700; padding: 1px 4px; "
                "border: 1px solid #E53935; border-radius: 4px;"
            )
            top.addWidget(badge)

        if last_ts > 0:
            time_str = datetime.fromtimestamp(last_ts / 1000.0).strftime("%H:%M")
            time_lbl = QLabel(time_str)
            time_lbl.setObjectName("Muted")
            time_lbl.setStyleSheet("font-size: 10px;")
            top.addWidget(time_lbl)

        text_col.addLayout(top)

        bottom = QHBoxLayout()
        bottom.setSpacing(5)
        os_label = device.operating_system.capitalize()
        if last_preview:
            sub = last_preview
        elif device.connection_status == "online":
            sub = f"Online • {os_label} {device.os_version}".strip()
        else:
            ts = datetime.fromtimestamp(device.last_seen / 1000.0).strftime("%H:%M") if device.last_seen else ""
            sub = f"Last seen {ts} • {os_label}" if ts else f"Offline • {os_label}"
        sub_lbl = QLabel(sub)
        sub_lbl.setObjectName("Muted")
        sub_lbl.setMaximumWidth(175)
        bottom.addWidget(sub_lbl, 1)

        if unread_count > 0:
            u_lbl = QLabel(str(unread_count))
            u_lbl.setAlignment(Qt.AlignmentFlag.AlignCenter)
            u_lbl.setMinimumWidth(20)
            u_lbl.setStyleSheet(
                "background-color: #3390EC; color: #FFFFFF; font-size: 10px; font-weight: 700; "
                "border-radius: 9px; padding: 1px 6px;"
            )
            bottom.addWidget(u_lbl)

        text_col.addLayout(bottom)
        row.addLayout(text_col, 1)


class _GroupRowWidget(QWidget):
    def __init__(
        self,
        group: DeviceGroup,
        total_members: int,
        online_members: int,
        unread_count: int = 0,
        parent=None,
    ) -> None:
        super().__init__(parent)
        row = QHBoxLayout(self)
        row.setContentsMargins(6, 5, 6, 5)
        row.setSpacing(10)

        avatar = QLabel()
        avatar.setPixmap(create_device_avatar(group.name, "desktop", size=38, online=(online_members > 0)))
        avatar.setFixedSize(38, 38)
        row.addWidget(avatar)

        col = QVBoxLayout()
        col.setSpacing(1)
        name_lbl = QLabel(group.name)
        name_lbl.setStyleSheet("font-weight: 700; font-size: 13px;")
        sub_lbl = QLabel(f"{total_members} members • {online_members} online")
        sub_lbl.setObjectName("Muted")
        col.addWidget(name_lbl)
        col.addWidget(sub_lbl)
        row.addLayout(col, 1)

        if unread_count > 0:
            u_lbl = QLabel(str(unread_count))
            u_lbl.setAlignment(Qt.AlignmentFlag.AlignCenter)
            u_lbl.setMinimumWidth(20)
            u_lbl.setStyleSheet(
                "background-color: #3390EC; color: #FFFFFF; font-size: 10px; font-weight: 700; "
                "border-radius: 9px; padding: 1px 6px;"
            )
            row.addWidget(u_lbl)


class SidebarWidget(QWidget):
    """Left column with logo, device search, broadcast entry, groups, device list, and navigation."""

    device_selected = Signal(str)  # device_id, ALL_DEVICES_ID, or "group:<id>"
    nav_selected = Signal(str)  # "chat" | "history" | "settings" | "notifications"
    refresh_clicked = Signal()
    scan_clicked = Signal()
    window_size_toggled = Signal()
    multi_send_clicked = Signal()
    connect_remote_clicked = Signal()
    new_group_clicked = Signal()

    # Right-click / Multi-select actions
    edit_group_requested = Signal(str)  # group_id
    delete_group_requested = Signal(str)  # group_id
    send_files_to_group_requested = Signal(str)  # group_id
    rename_device_requested = Signal(str)  # device_id
    view_profile_requested = Signal(str)  # device_id
    delete_devices_requested = Signal(list)  # list[str]
    trust_device_requested = Signal(str, str)  # device_id, trust_status
    clear_chat_requested = Signal(str)  # device_id
    create_group_from_devices_requested = Signal(list)  # list[str]
    send_files_to_devices_requested = Signal(list)  # list[str]

    def __init__(
        self,
        local_device_name: str,
        avatar_lookup: Callable[[str], Path | None] | None = None,
        self_avatar_lookup: Callable[[], Path | None] | None = None,
        parent=None,
    ) -> None:
        super().__init__(parent)
        self.setObjectName("Sidebar")
        self.setMinimumWidth(210)
        self.setMaximumWidth(290)
        self._devices: list[Device] = []
        self._groups: list[DeviceGroup] = []
        self._summaries: dict[str, tuple[str, int, int]] = {}
        self._unread_groups: dict[str, int] = {}
        self._last_device_sig: tuple | None = None
        self._last_group_sig: tuple | None = None
        self._avatar_lookup = avatar_lookup
        self._self_avatar_lookup = self_avatar_lookup
        self._selected_id: str = ALL_DEVICES_ID
        self._select_mode: bool = False
        self._checked_ids: set[str] = set()
        self._local_name = local_device_name

        layout = QVBoxLayout(self)
        layout.setContentsMargins(10, 12, 10, 10)
        layout.setSpacing(8)

        # Brand header
        brand = QHBoxLayout()
        self._logo = QLabel()
        self._logo.setFixedSize(36, 36)
        self._logo.setCursor(Qt.CursorShape.PointingHandCursor)
        self._logo.setToolTip("Open Profile & Avatar Settings")
        self._logo.mousePressEvent = lambda e: self.nav_selected.emit("settings")
        brand.addWidget(self._logo)
        self._refresh_self_avatar()
        title_col = QVBoxLayout()
        title_col.setSpacing(0)
        app_lbl = QLabel("KOY SHARE")
        app_lbl.setStyleSheet("font-size: 16px; font-weight: 800; letter-spacing: 0.5px;")
        self._self_lbl = QLabel(local_device_name)
        self._self_lbl.setObjectName("Muted")
        title_col.addWidget(app_lbl)
        title_col.addWidget(self._self_lbl)
        brand.addLayout(title_col, 1)

        self._btn_size_mode = QPushButton("")
        self._btn_size_mode.setToolTip("Switch to Phone Size (420×760)")
        self._btn_size_mode.setFixedSize(32, 32)
        self._btn_size_mode.setIconSize(QSize(18, 18))
        self._btn_size_mode.setStyleSheet("padding: 0; border-radius: 8px;")
        self._btn_size_mode.clicked.connect(self.window_size_toggled.emit)
        brand.addWidget(self._btn_size_mode)

        self._btn_refresh = QPushButton("")
        self._btn_refresh.setToolTip("Refresh discovery")
        self._btn_refresh.setFixedSize(32, 32)
        self._btn_refresh.setIconSize(QSize(18, 18))
        self._btn_refresh.setStyleSheet("padding: 0; border-radius: 8px;")
        self._btn_refresh.clicked.connect(self.refresh_clicked.emit)
        brand.addWidget(self._btn_refresh)
        self._is_dark = True
        self._is_phone_size = False
        layout.addLayout(brand)

        # Live Wi-Fi SSID / Standard / GHz & Runtime MB/s Telemetry pill
        import time as _time
        from windows.discovery.interfaces import get_network_io_bytes, get_wifi_status_summary

        self._wifi_summary = get_wifi_status_summary()
        self._wifi_pill = QLabel(f"📶 {self._wifi_summary}\n↑ 0.0 MB/s  ↓ 0.0 MB/s")
        self._wifi_pill.setWordWrap(True)
        self._wifi_pill.setObjectName("WifiPill")
        layout.addWidget(self._wifi_pill)

        self._last_net_io = get_network_io_bytes()
        self._last_net_ts = _time.monotonic()
        self._wifi_tick = 0
        self._wifi_timer = QTimer(self)
        self._wifi_timer.setInterval(1000)
        self._wifi_timer.timeout.connect(self._tick_wifi_telemetry)
        self._wifi_timer.start()

        # Search input
        self._search = QLineEdit()
        self._search.setPlaceholderText("Search devices...")
        self._search.setClearButtonEnabled(True)
        self._search.textChanged.connect(self._rebuild_list)
        layout.addWidget(self._search)

        # Quick nav pills
        self._btn_all = QPushButton("All Devices  (0 online)")
        self._btn_all.setObjectName("NavButton")
        self._btn_all.setProperty("active", True)
        self._btn_all.clicked.connect(lambda: self._select_nav_device(ALL_DEVICES_ID))
        layout.addWidget(self._btn_all)

        self._btn_multi = QPushButton("Send to Multiple Devices...")
        self._btn_multi.setObjectName("NavButton")
        self._btn_multi.clicked.connect(self.multi_send_clicked.emit)
        layout.addWidget(self._btn_multi)

        self._btn_online = QPushButton("+ Add Contact by IP...")
        self._btn_online.setObjectName("NavButton")
        self._btn_online.clicked.connect(self.connect_remote_clicked.emit)
        layout.addWidget(self._btn_online)

        # Saved Groups section
        grp_hdr = QHBoxLayout()
        grp_lbl = QLabel("GROUPS")
        grp_lbl.setObjectName("Muted")
        grp_lbl.setStyleSheet("padding: 4px 6px 0 6px; font-weight: 700; letter-spacing: 0.8px;")
        grp_hdr.addWidget(grp_lbl, 1)
        btn_new_grp = QPushButton("+ New")
        btn_new_grp.setStyleSheet("padding: 2px 9px; font-size: 11px; border-radius: 7px;")
        btn_new_grp.clicked.connect(self.new_group_clicked.emit)
        grp_hdr.addWidget(btn_new_grp)
        layout.addLayout(grp_hdr)

        self._group_list = QListWidget()
        self._group_list.setSpacing(2)
        self._group_list.setMaximumHeight(170)
        self._group_list.setContextMenuPolicy(Qt.ContextMenuPolicy.CustomContextMenu)
        self._group_list.customContextMenuRequested.connect(self._show_group_context_menu)
        self._group_list.itemClicked.connect(self._on_group_item_clicked)
        layout.addWidget(self._group_list)

        self._group_empty = QLabel("Create a group to send to selected devices in 1 click.")
        self._group_empty.setObjectName("Muted")
        self._group_empty.setWordWrap(True)
        self._group_empty.setStyleSheet("padding: 0 8px 4px 8px; font-size: 11px;")
        layout.addWidget(self._group_empty)

        dev_hdr = QHBoxLayout()
        section = QLabel("DISCOVERED DEVICES")
        section.setObjectName("Muted")
        section.setStyleSheet("padding: 4px 6px 0 6px; font-weight: 700; letter-spacing: 0.8px;")
        dev_hdr.addWidget(section, 1)
        self._btn_add_ip = QPushButton("+ IP")
        self._btn_add_ip.setToolTip("Add contact manually by IP address")
        self._btn_add_ip.setStyleSheet("padding: 2px 8px; font-size: 11px; border-radius: 7px;")
        self._btn_add_ip.clicked.connect(self.connect_remote_clicked.emit)
        dev_hdr.addWidget(self._btn_add_ip)
        self._btn_scan = QPushButton("Scan")
        self._btn_scan.setToolTip("Scan Wi-Fi / LAN for missing devices")
        self._btn_scan.setStyleSheet("padding: 2px 9px; font-size: 11px; border-radius: 7px;")
        self._btn_scan.clicked.connect(self.scan_clicked.emit)
        dev_hdr.addWidget(self._btn_scan)
        self._btn_select_mode = QPushButton("Select")
        self._btn_select_mode.setStyleSheet("padding: 2px 9px; font-size: 11px; border-radius: 7px;")
        self._btn_select_mode.clicked.connect(self._toggle_select_mode)
        dev_hdr.addWidget(self._btn_select_mode)
        layout.addLayout(dev_hdr)

        # Multi-select action bar (visible when select mode active)
        self._select_bar = QWidget()
        sb = QHBoxLayout(self._select_bar)
        sb.setContentsMargins(2, 0, 2, 2)
        sb.setSpacing(4)
        self._sel_count_lbl = QLabel("0 sel")
        self._sel_count_lbl.setStyleSheet("font-size: 11px; font-weight: 700; color: #38BDF8;")
        sb.addWidget(self._sel_count_lbl, 1)

        def _mini_btn(text: str, slot, danger: bool = False) -> QPushButton:
            b = QPushButton(text)
            if danger:
                b.setObjectName("DangerButton")
            b.setStyleSheet("padding: 2px 6px; font-size: 10px; border-radius: 6px;")
            b.clicked.connect(slot)
            return b

        sb.addWidget(_mini_btn("All", self._select_all_visible))
        sb.addWidget(_mini_btn("Group", self._action_group_selected))
        sb.addWidget(_mini_btn("Send", self._action_send_selected))
        sb.addWidget(_mini_btn("Del", self._action_delete_selected, danger=True))
        sb.addWidget(_mini_btn("✕", self._exit_select_mode))
        self._select_bar.setVisible(False)
        layout.addWidget(self._select_bar)

        # Device list
        self._list = QListWidget()
        self._list.setSpacing(2)
        self._list.setContextMenuPolicy(Qt.ContextMenuPolicy.CustomContextMenu)
        self._list.customContextMenuRequested.connect(self._show_device_context_menu)
        self._list.itemClicked.connect(self._on_item_clicked)
        layout.addWidget(self._list, 1)

        self._empty_label = QLabel("Scanning local network...\nOpen KOY SHARE on another\ndevice on the same Wi-Fi.")
        self._empty_label.setObjectName("Muted")
        self._empty_label.setAlignment(Qt.AlignmentFlag.AlignCenter)
        layout.addWidget(self._empty_label)

        # Bottom navigation buttons
        self._btn_history = QPushButton("  Transfer History")
        self._btn_history.setObjectName("NavButton")
        self._btn_history.setIconSize(QSize(18, 18))
        self._btn_history.clicked.connect(lambda: self.nav_selected.emit("history"))
        layout.addWidget(self._btn_history)

        self._btn_notify = QPushButton("  Notifications")
        self._btn_notify.setObjectName("NavButton")
        self._btn_notify.setIconSize(QSize(18, 18))
        self._btn_notify.clicked.connect(lambda: self.nav_selected.emit("notifications"))
        layout.addWidget(self._btn_notify)

        self._btn_settings = QPushButton("  Settings")
        self._btn_settings.setObjectName("NavButton")
        self._btn_settings.setIconSize(QSize(18, 18))
        self._btn_settings.clicked.connect(lambda: self.nav_selected.emit("settings"))
        layout.addWidget(self._btn_settings)

        for b in (self._btn_all, self._btn_multi, self._btn_online):
            b.setIconSize(QSize(18, 18))
        self._btn_all.setText("  All Devices  (0 online)")
        self._btn_multi.setText("  Send to Multiple Devices...")
        self._btn_online.setText("  Add Contact by IP...")
        self._refresh_icons()

    def _refresh_icons(self) -> None:
        fg = "#E2E8F0" if self._is_dark else "#334155"
        self._btn_size_mode.setIcon(create_ui_icon("desktop" if self._is_phone_size else "phone", fg, 18))
        self._btn_refresh.setIcon(create_ui_icon("refresh", fg, 18))
        self._btn_all.setIcon(create_ui_icon("devices", fg, 18))
        self._btn_multi.setIcon(create_ui_icon("multi_send", fg, 18))
        self._btn_online.setIcon(create_ui_icon("add_ip", fg, 18))
        self._btn_history.setIcon(create_ui_icon("history", fg, 18))
        self._btn_notify.setIcon(create_ui_icon("notifications", fg, 18))
        self._btn_settings.setIcon(create_ui_icon("settings", fg, 18))

    def set_dark_mode(self, is_dark: bool) -> None:
        self._is_dark = is_dark
        self._refresh_icons()

    def set_compact_mode(self, compact: bool) -> None:
        if compact:
            self.setMinimumWidth(0)
            self.setMaximumWidth(16777215)
        else:
            self.setMinimumWidth(210)
            self.setMaximumWidth(290)

    def _tick_wifi_telemetry(self) -> None:
        import time as _time
        from windows.discovery.interfaces import get_network_io_bytes, get_wifi_status_summary

        now = _time.monotonic()
        dt = max(0.1, now - self._last_net_ts)
        tx, rx = get_network_io_bytes()
        prev_tx, prev_rx = self._last_net_io
        tx_mbps = ((tx - prev_tx) / dt) / (1024.0 * 1024.0) if tx >= prev_tx else 0.0
        rx_mbps = ((rx - prev_rx) / dt) / (1024.0 * 1024.0) if rx >= prev_rx else 0.0
        self._last_net_io = (tx, rx)
        self._last_net_ts = now
        self._wifi_tick += 1
        if self._wifi_tick % 5 == 0:
            self._wifi_summary = get_wifi_status_summary()
        self._wifi_pill.setText(f"📶 {self._wifi_summary}\n↑ {tx_mbps:.1f} MB/s  ↓ {rx_mbps:.1f} MB/s")

    def set_phone_size_active(self, is_phone: bool) -> None:
        self._is_phone_size = is_phone
        fg = "#E2E8F0" if self._is_dark else "#334155"
        self._btn_size_mode.setIcon(create_ui_icon("desktop" if is_phone else "phone", fg, 18))
        self._btn_size_mode.setToolTip(
            "Switch to Full Size" if is_phone else "Switch to Phone Size (420×760)"
        )

    def set_scan_status(self, scanning: bool, status_text: str = "") -> None:
        self._btn_scan.setEnabled(not scanning)
        self._btn_scan.setText("Scanning..." if scanning else "Scan")
        if status_text:
            self._btn_scan.setToolTip(status_text)

    def set_local_name(self, name: str) -> None:
        self._local_name = name
        self._self_lbl.setText(name)
        self._refresh_self_avatar()

    def refresh_avatars(self) -> None:
        self._refresh_self_avatar()
        self._rebuild_list()

    def _refresh_self_avatar(self) -> None:
        av = self._self_avatar_lookup() if self._self_avatar_lookup is not None else None
        if av is not None and av.is_file():
            self._logo.setPixmap(create_device_avatar(self._local_name, "desktop", size=36, online=False, avatar_path=av))
        else:
            self._logo.setPixmap(create_app_logo_pixmap(34))

    def update_state(
        self,
        devices: list[Device],
        groups: list[DeviceGroup],
        summaries: dict[str, tuple[str, int, int]],
        unread_groups: dict[str, int] | None = None,
    ) -> None:
        """Coalesced single-pass sidebar update; skips widget rebuilds when nothing visible changed."""
        self._devices = devices
        self._groups = groups
        self._summaries = summaries
        if unread_groups is not None:
            self._unread_groups = dict(unread_groups)
        valid_ids = {d.id for d in devices}
        self._checked_ids &= valid_ids
        online_count = sum(1 for d in devices if d.connection_status == "online")
        self._btn_all.setText(f"All Devices  ({online_count} online)")
        self._update_sel_label()

        online_ids = frozenset(d.id for d in devices if d.connection_status == "online")
        query = self._search.text().strip().lower()
        dev_sig = (
            query,
            self._select_mode,
            self._selected_id,
            frozenset(self._checked_ids),
            tuple(
                (
                    d.id,
                    d.device_name,
                    d.connection_status,
                    d.trust_status,
                    d.operating_system,
                    d.os_version,
                    self._summaries.get(d.id, ("", 0, 0)),
                )
                for d in devices
            ),
        )
        grp_sig = (
            self._selected_id,
            tuple(
                (
                    g.id,
                    g.name,
                    len(g.member_ids),
                    sum(1 for mid in g.member_ids if mid in online_ids),
                    self._unread_groups.get(g.id, 0),
                )
                for g in groups
            ),
        )
        if grp_sig != self._last_group_sig:
            self._last_group_sig = grp_sig
            self._rebuild_groups()
        if dev_sig != self._last_device_sig:
            self._last_device_sig = dev_sig
            self._rebuild_list()

    def set_chat_summaries(
        self,
        summaries: dict[str, tuple[str, int, int]],
        unread_groups: dict[str, int] | None = None,
    ) -> None:
        self._last_device_sig = None
        self._last_group_sig = None
        self._summaries = summaries
        if unread_groups is not None:
            self._unread_groups = dict(unread_groups)
        self._rebuild_groups()
        self._rebuild_list()

    def set_unread_notifications(self, count: int) -> None:
        self._btn_notify.setText(f"Notifications ({count})" if count > 0 else "Notifications")

    def set_devices(self, devices: list[Device]) -> None:
        self._last_device_sig = None
        self._last_group_sig = None
        self._devices = devices
        valid_ids = {d.id for d in devices}
        self._checked_ids &= valid_ids
        online_count = sum(1 for d in devices if d.connection_status == "online")
        self._btn_all.setText(f"All Devices  ({online_count} online)")
        self._update_sel_label()
        self._rebuild_groups()
        self._rebuild_list()

    def set_groups(self, groups: list[DeviceGroup]) -> None:
        self._last_group_sig = None
        self._groups = groups
        self._rebuild_groups()

    def exit_select_mode(self) -> None:
        self._exit_select_mode()

    def _toggle_select_mode(self) -> None:
        if self._select_mode:
            self._exit_select_mode()
        else:
            self._enter_select_mode()

    def _enter_select_mode(self, initial_id: str | None = None) -> None:
        self._select_mode = True
        if initial_id:
            self._checked_ids.add(initial_id)
        self._btn_select_mode.setText("Done")
        self._select_bar.setVisible(True)
        self._update_sel_label()
        self._rebuild_list()

    def _exit_select_mode(self) -> None:
        self._select_mode = False
        self._checked_ids.clear()
        self._btn_select_mode.setText("Select")
        self._select_bar.setVisible(False)
        self._rebuild_list()

    def _update_sel_label(self) -> None:
        self._sel_count_lbl.setText(f"{len(self._checked_ids)} sel")

    def _on_row_toggled(self, device_id: str, checked: bool) -> None:
        if checked:
            self._checked_ids.add(device_id)
        else:
            self._checked_ids.discard(device_id)
        self._update_sel_label()

    def _select_all_visible(self) -> None:
        query = self._search.text().strip().lower()
        for d in self._devices:
            if not query or query in d.device_name.lower() or query in d.operating_system.lower() or query in d.device_type.lower():
                self._checked_ids.add(d.id)
        self._update_sel_label()
        self._rebuild_list()

    def _action_group_selected(self) -> None:
        if self._checked_ids:
            self.create_group_from_devices_requested.emit(list(self._checked_ids))

    def _action_send_selected(self) -> None:
        if self._checked_ids:
            self.send_files_to_devices_requested.emit(list(self._checked_ids))

    def _action_delete_selected(self) -> None:
        if self._checked_ids:
            self.delete_devices_requested.emit(list(self._checked_ids))

    def _show_group_context_menu(self, pos: QPoint) -> None:
        item = self._group_list.itemAt(pos)
        if item is None:
            return
        key = str(item.data(Qt.ItemDataRole.UserRole) or "")
        if not key.startswith(GROUP_ID_PREFIX):
            return
        gid = key[len(GROUP_ID_PREFIX):]
        menu = QMenu(self)
        act_open = menu.addAction("Open Group")
        act_edit = menu.addAction("Edit Group...")
        act_send = menu.addAction("Send Files to Group...")
        menu.addSeparator()
        act_del = menu.addAction("Delete Group")
        chosen = menu.exec(self._group_list.mapToGlobal(pos))
        if chosen == act_open:
            self._on_group_item_clicked(item)
        elif chosen == act_edit:
            self.edit_group_requested.emit(gid)
        elif chosen == act_send:
            self.send_files_to_group_requested.emit(gid)
        elif chosen == act_del:
            self.delete_group_requested.emit(gid)

    def _show_device_context_menu(self, pos: QPoint) -> None:
        item = self._list.itemAt(pos)
        if item is None:
            return
        dev_id = str(item.data(Qt.ItemDataRole.UserRole) or "")
        dev = next((d for d in self._devices if d.id == dev_id), None)
        if dev is None:
            return
        menu = QMenu(self)
        act_profile = menu.addAction("View Profile / Info")
        menu.addSeparator()
        act_sel = menu.addAction("Exit Multi-Select" if self._select_mode else "Select / Multi-Select")
        act_rename = menu.addAction("Edit Name...")
        act_trust = menu.addAction("Untrust Device" if dev.trust_status == "trusted" else "Trust Device")
        act_block = menu.addAction("Unblock Device" if dev.trust_status == "blocked" else "Block Device")
        act_clear = menu.addAction("Clear Chat History")
        menu.addSeparator()
        del_targets = list(self._checked_ids) if (self._select_mode and dev_id in self._checked_ids and len(self._checked_ids) > 1) else [dev_id]
        del_label = f"Delete Selected ({len(del_targets)})" if len(del_targets) > 1 else "Delete Device"
        act_del = menu.addAction(del_label)

        chosen = menu.exec(self._list.mapToGlobal(pos))
        if chosen == act_profile:
            self.view_profile_requested.emit(dev_id)
        elif chosen == act_sel:
            if self._select_mode:
                self._exit_select_mode()
            else:
                self._enter_select_mode(dev_id)
        elif chosen == act_rename:
            self.rename_device_requested.emit(dev_id)
        elif chosen == act_trust:
            self.trust_device_requested.emit(dev_id, "unknown" if dev.trust_status == "trusted" else "trusted")
        elif chosen == act_block:
            self.trust_device_requested.emit(dev_id, "unknown" if dev.trust_status == "blocked" else "blocked")
        elif chosen == act_clear:
            self.clear_chat_requested.emit(dev_id)
        elif chosen == act_del:
            self.delete_devices_requested.emit(del_targets)

    def _rebuild_groups(self) -> None:
        self._group_list.clear()
        online_ids = {d.id for d in self._devices if d.connection_status == "online"}
        self._group_empty.setVisible(len(self._groups) == 0)
        self._group_list.setVisible(len(self._groups) > 0)
        for grp in self._groups:
            online_cnt = sum(1 for mid in grp.member_ids if mid in online_ids)
            item = QListWidgetItem(self._group_list)
            key = f"{GROUP_ID_PREFIX}{grp.id}"
            item.setData(Qt.ItemDataRole.UserRole, key)
            item.setSizeHint(QSize(220, 50))
            self._group_list.addItem(item)
            self._group_list.setItemWidget(
                item,
                _GroupRowWidget(
                    grp,
                    len(grp.member_ids),
                    online_cnt,
                    unread_count=self._unread_groups.get(grp.id, 0),
                ),
            )
            if key == self._selected_id:
                self._group_list.setCurrentItem(item)

    def _on_group_item_clicked(self, item: QListWidgetItem) -> None:
        key = item.data(Qt.ItemDataRole.UserRole)
        if not key:
            return
        self._selected_id = str(key)
        self._list.clearSelection()
        self._btn_all.setProperty("active", False)
        self._btn_all.style().unpolish(self._btn_all)
        self._btn_all.style().polish(self._btn_all)
        self.nav_selected.emit("chat")
        self.device_selected.emit(str(key))

    def _rebuild_list(self) -> None:
        sb = self._list.verticalScrollBar()
        saved_scroll = sb.value()
        query = self._search.text().strip().lower()
        self._list.clear()
        filtered = [
            d
            for d in self._devices
            if not query
            or query in d.device_name.lower()
            or query in d.operating_system.lower()
            or query in d.device_type.lower()
        ]
        self._empty_label.setVisible(len(filtered) == 0)
        for dev in filtered:
            item = QListWidgetItem(self._list)
            item.setData(Qt.ItemDataRole.UserRole, dev.id)
            item.setSizeHint(QSize(220, 58))
            av_path = self._avatar_lookup(dev.id) if self._avatar_lookup is not None else None
            preview, last_ts, unread = self._summaries.get(dev.id, ("", 0, 0))
            row_widget = _DeviceRowWidget(
                dev,
                select_mode=self._select_mode,
                checked=(dev.id in self._checked_ids),
                avatar_path=av_path,
                last_preview=preview,
                last_ts=last_ts,
                unread_count=unread,
            )
            row_widget.toggled.connect(self._on_row_toggled)
            self._list.addItem(item)
            self._list.setItemWidget(item, row_widget)
            if dev.id == self._selected_id and not self._select_mode:
                self._list.setCurrentItem(item)
        sb.setValue(saved_scroll)

    def _select_nav_device(self, device_id: str) -> None:
        self._selected_id = device_id
        self._btn_all.setProperty("active", device_id == ALL_DEVICES_ID)
        self._btn_all.style().unpolish(self._btn_all)
        self._btn_all.style().polish(self._btn_all)
        self._list.clearSelection()
        self.nav_selected.emit("chat")
        self.device_selected.emit(device_id)

    def _on_item_clicked(self, item: QListWidgetItem) -> None:
        dev_id = str(item.data(Qt.ItemDataRole.UserRole) or "")
        if not dev_id:
            return
        if self._select_mode:
            new_state = dev_id not in self._checked_ids
            self._on_row_toggled(dev_id, new_state)
            w = self._list.itemWidget(item)
            if isinstance(w, _DeviceRowWidget) and w._checkbox is not None:
                w._checkbox.blockSignals(True)
                w._checkbox.setChecked(new_state)
                w._checkbox.blockSignals(False)
            return
        self._selected_id = dev_id
        self._btn_all.setProperty("active", False)
        self._btn_all.style().unpolish(self._btn_all)
        self._btn_all.style().polish(self._btn_all)
        self.nav_selected.emit("chat")
        self.device_selected.emit(dev_id)
