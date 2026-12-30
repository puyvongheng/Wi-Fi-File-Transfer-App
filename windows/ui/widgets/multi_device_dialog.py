"""Dialog for selecting multiple online devices and sending files or a folder simultaneously."""

from __future__ import annotations

from PySide6.QtCore import Qt
from PySide6.QtWidgets import (
    QCheckBox,
    QDialog,
    QFileDialog,
    QHBoxLayout,
    QLabel,
    QListWidget,
    QListWidgetItem,
    QPushButton,
    QVBoxLayout,
)

from windows.database.models import Device


class MultiDeviceSendDialog(QDialog):
    """Lets the user pick one, several, or all online devices and choose files/folders."""

    def __init__(self, devices: list[Device], parent=None) -> None:
        super().__init__(parent)
        self.setWindowTitle("Send to Multiple Devices — KOY SHARE")
        self.setMinimumSize(420, 380)
        self.selected_device_ids: list[str] = []
        self.selected_paths: list[str] = []
        self._checkboxes: dict[str, QCheckBox] = {}

        layout = QVBoxLayout(self)
        layout.setContentsMargins(18, 16, 18, 16)
        layout.setSpacing(10)

        title = QLabel("Select Recipient Devices")
        title.setStyleSheet("font-size: 16px; font-weight: 700;")
        layout.addWidget(title)

        top_btns = QHBoxLayout()
        btn_all = QPushButton("Select All")
        btn_none = QPushButton("Clear")
        btn_all.clicked.connect(lambda: [cb.setChecked(True) for cb in self._checkboxes.values()])
        btn_none.clicked.connect(lambda: [cb.setChecked(False) for cb in self._checkboxes.values()])
        top_btns.addWidget(btn_all)
        top_btns.addWidget(btn_none)
        top_btns.addStretch()
        layout.addLayout(top_btns)

        list_widget = QListWidget()
        online = [d for d in devices if d.connection_status == "online"]
        if not online:
            layout.addWidget(QLabel("No online devices discovered right now."))
        for dev in online:
            item = QListWidgetItem(list_widget)
            cb = QCheckBox(f"{dev.device_name}  ({dev.operating_system.capitalize()} • {dev.network_address})")
            cb.setChecked(True)
            self._checkboxes[dev.id] = cb
            list_widget.addItem(item)
            list_widget.setItemWidget(item, cb)
        layout.addWidget(list_widget, 1)

        bottom = QHBoxLayout()
        btn_cancel = QPushButton("Cancel")
        btn_folder = QPushButton("Choose Folder & Send")
        btn_files = QPushButton("Choose Files & Send")
        btn_files.setObjectName("PrimaryButton")

        btn_cancel.clicked.connect(self.reject)
        btn_folder.clicked.connect(self._pick_folder)
        btn_files.clicked.connect(self._pick_files)

        btn_folder.setEnabled(bool(online))
        btn_files.setEnabled(bool(online))

        bottom.addWidget(btn_cancel)
        bottom.addStretch()
        bottom.addWidget(btn_folder)
        bottom.addWidget(btn_files)
        layout.addLayout(bottom)

    def _collect_selected(self) -> list[str]:
        return [did for did, cb in self._checkboxes.items() if cb.isChecked()]

    def _pick_files(self) -> None:
        ids = self._collect_selected()
        if not ids:
            return
        paths, _ = QFileDialog.getOpenFileNames(self, "Select files to send")
        if paths:
            self.selected_device_ids = ids
            self.selected_paths = paths
            self.accept()

    def _pick_folder(self) -> None:
        ids = self._collect_selected()
        if not ids:
            return
        folder = QFileDialog.getExistingDirectory(self, "Select folder to send")
        if folder:
            self.selected_device_ids = ids
            self.selected_paths = [folder]
            self.accept()
