"""Telegram-style Forward dialog for forwarding text messages or files/folders to other chats."""

from __future__ import annotations

from PySide6.QtCore import Qt
from PySide6.QtWidgets import (
    QDialog,
    QFrame,
    QHBoxLayout,
    QLabel,
    QLineEdit,
    QListWidget,
    QListWidgetItem,
    QPushButton,
    QVBoxLayout,
)

from windows.database.models import Device, DeviceGroup

ALL_ONLINE_TARGET = "__ALL_ONLINE__"
GROUP_TARGET_PREFIX = "group:"
DEVICE_TARGET_PREFIX = "device:"


class ForwardDialog(QDialog):
    """Select one or more devices, groups, or All Online Devices to forward a message or file."""

    def __init__(
        self,
        preview_title: str,
        preview_subtitle: str,
        devices: list[Device],
        groups: list[DeviceGroup],
        parent=None,
    ) -> None:
        super().__init__(parent)
        self.setWindowTitle("Forward to...")
        self.setMinimumSize(400, 480)
        self._devices = list(devices)
        self._groups = list(groups)
        self._checked_keys: set[str] = set()

        root = QVBoxLayout(self)
        root.setContentsMargins(16, 16, 16, 16)
        root.setSpacing(10)

        # Preview card of what is being forwarded
        preview = QFrame()
        preview.setObjectName("TransferCard")
        pl = QVBoxLayout(preview)
        pl.setContentsMargins(12, 9, 12, 9)
        pl.setSpacing(2)
        lbl_title = QLabel(preview_title)
        lbl_title.setStyleSheet("font-weight: 600; font-size: 13px;")
        lbl_title.setWordWrap(True)
        pl.addWidget(lbl_title)
        if preview_subtitle:
            lbl_sub = QLabel(preview_subtitle)
            lbl_sub.setObjectName("Muted")
            lbl_sub.setWordWrap(True)
            pl.addWidget(lbl_sub)
        root.addWidget(preview)

        # Search filter
        self._search = QLineEdit()
        self._search.setPlaceholderText("Search devices or groups...")
        self._search.textChanged.connect(self._populate_list)
        root.addWidget(self._search)

        # Checkable recipient list
        self._list = QListWidget()
        self._list.itemChanged.connect(self._on_item_changed)
        self._list.itemClicked.connect(self._on_item_clicked)
        root.addWidget(self._list, 1)

        # Action buttons
        btn_row = QHBoxLayout()
        btn_row.addStretch()
        btn_cancel = QPushButton("Cancel")
        btn_cancel.clicked.connect(self.reject)
        self._btn_send = QPushButton("Forward")
        self._btn_send.setObjectName("PrimaryButton")
        self._btn_send.setEnabled(False)
        self._btn_send.clicked.connect(self.accept)
        btn_row.addWidget(btn_cancel)
        btn_row.addWidget(self._btn_send)
        root.addLayout(btn_row)

        self._populate_list()

    def _populate_list(self) -> None:
        q = self._search.text().strip().lower()
        self._list.blockSignals(True)
        self._list.clear()

        online_count = sum(1 for d in self._devices if d.connection_status == "online")
        if online_count > 0 and (not q or "all" in q or "online" in q):
            self._add_entry(
                ALL_ONLINE_TARGET,
                f"All Online Devices ({online_count} online)",
            )

        for g in self._groups:
            if q and q not in g.name.lower():
                continue
            self._add_entry(
                f"{GROUP_TARGET_PREFIX}{g.id}",
                f"[Group] {g.name} ({len(g.member_ids)} members)",
            )

        sorted_devs = sorted(
            self._devices,
            key=lambda d: (0 if d.connection_status == "online" else 1, d.device_name.lower()),
        )
        for d in sorted_devs:
            if q and q not in d.device_name.lower() and q not in d.operating_system.lower():
                continue
            dot = "●" if d.connection_status == "online" else "○"
            status_str = "Online" if d.connection_status == "online" else "Offline"
            self._add_entry(
                f"{DEVICE_TARGET_PREFIX}{d.id}",
                f"{dot}  {d.device_name}  ({status_str} • {d.operating_system})",
            )

        self._list.blockSignals(False)
        self._update_button()

    def _add_entry(self, key: str, label: str) -> None:
        item = QListWidgetItem(label)
        item.setData(Qt.ItemDataRole.UserRole, key)
        item.setFlags(item.flags() | Qt.ItemFlag.ItemIsUserCheckable)
        item.setCheckState(
            Qt.CheckState.Checked if key in self._checked_keys else Qt.CheckState.Unchecked
        )
        self._list.addItem(item)

    def _on_item_clicked(self, item: QListWidgetItem) -> None:
        new_state = (
            Qt.CheckState.Unchecked
            if item.checkState() == Qt.CheckState.Checked
            else Qt.CheckState.Checked
        )
        item.setCheckState(new_state)

    def _on_item_changed(self, item: QListWidgetItem) -> None:
        key = str(item.data(Qt.ItemDataRole.UserRole) or "")
        if not key:
            return
        if item.checkState() == Qt.CheckState.Checked:
            self._checked_keys.add(key)
        else:
            self._checked_keys.discard(key)
        self._update_button()

    def _update_button(self) -> None:
        count = len(self._checked_keys)
        self._btn_send.setEnabled(count > 0)
        self._btn_send.setText(f"Forward ({count})" if count > 1 else "Forward")

    def selected_targets(self) -> tuple[bool, list[str], list[str]]:
        """Returns (send_to_all_online, group_ids, device_ids)."""
        to_all = ALL_ONLINE_TARGET in self._checked_keys
        group_ids = [
            k[len(GROUP_TARGET_PREFIX):]
            for k in self._checked_keys
            if k.startswith(GROUP_TARGET_PREFIX)
        ]
        device_ids = [
            k[len(DEVICE_TARGET_PREFIX):]
            for k in self._checked_keys
            if k.startswith(DEVICE_TARGET_PREFIX)
        ]
        return to_all, group_ids, device_ids
