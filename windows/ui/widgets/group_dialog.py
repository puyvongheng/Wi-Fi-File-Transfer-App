"""Dialog to create or edit a persistent custom Device Group for one-click multi-device sharing."""

from __future__ import annotations

from PySide6.QtWidgets import (
    QCheckBox,
    QDialog,
    QHBoxLayout,
    QLabel,
    QLineEdit,
    QListWidget,
    QListWidgetItem,
    QMessageBox,
    QPushButton,
    QVBoxLayout,
)

from windows.database.models import Device, DeviceGroup


class GroupEditorDialog(QDialog):
    """Create a named group of devices or edit/delete an existing one."""

    def __init__(
        self,
        devices: list[Device],
        existing_group: DeviceGroup | None = None,
        initial_member_ids: list[str] | None = None,
        parent=None,
    ) -> None:
        super().__init__(parent)
        self.existing_group = existing_group
        self.setWindowTitle("Edit Group — KOY SHARE" if existing_group else "Create Group — KOY SHARE")
        self.setMinimumSize(440, 440)
        self.group_name: str = ""
        self.selected_member_ids: list[str] = []
        self.delete_requested: bool = False
        self._checkboxes: dict[str, QCheckBox] = {}

        layout = QVBoxLayout(self)
        layout.setContentsMargins(18, 16, 18, 16)
        layout.setSpacing(10)

        title = QLabel("Edit Device Group" if existing_group else "Create Device Group")
        title.setStyleSheet("font-size: 17px; font-weight: 700;")
        layout.addWidget(title)

        sub = QLabel("Group members stay saved so you can send files to all of them at once.")
        sub.setObjectName("Muted")
        sub.setWordWrap(True)
        layout.addWidget(sub)

        self._name_edit = QLineEdit(existing_group.name if existing_group else "")
        self._name_edit.setPlaceholderText("Group name (e.g., My Phones, Design Team)")
        layout.addWidget(self._name_edit)

        quick = QHBoxLayout()
        btn_online = QPushButton("Select All Online")
        btn_all = QPushButton("Select All")
        btn_none = QPushButton("Clear")
        btn_online.clicked.connect(self._select_online)
        btn_all.clicked.connect(lambda: [cb.setChecked(True) for cb in self._checkboxes.values()])
        btn_none.clicked.connect(lambda: [cb.setChecked(False) for cb in self._checkboxes.values()])
        quick.addWidget(btn_online)
        quick.addWidget(btn_all)
        quick.addWidget(btn_none)
        quick.addStretch()
        layout.addLayout(quick)

        self._online_ids = {d.id for d in devices if d.connection_status == "online"}
        if existing_group is not None:
            preselected = set(existing_group.member_ids)
        elif initial_member_ids is not None:
            preselected = set(initial_member_ids)
        else:
            preselected = set(self._online_ids)

        list_widget = QListWidget()
        if not devices:
            layout.addWidget(QLabel("No devices discovered yet. Wait for devices on Wi-Fi first."))
        for dev in devices:
            item = QListWidgetItem(list_widget)
            status = "Online" if dev.connection_status == "online" else "Offline"
            cb = QCheckBox(f"{dev.device_name}  ({status} • {dev.operating_system.capitalize()})")
            cb.setChecked(dev.id in preselected)
            self._checkboxes[dev.id] = cb
            list_widget.addItem(item)
            list_widget.setItemWidget(item, cb)
        layout.addWidget(list_widget, 1)

        bottom = QHBoxLayout()
        if existing_group is not None:
            btn_delete = QPushButton("Delete Group")
            btn_delete.setObjectName("DangerButton")
            btn_delete.clicked.connect(self._on_delete)
            bottom.addWidget(btn_delete)
        bottom.addStretch()

        btn_cancel = QPushButton("Cancel")
        btn_save = QPushButton("Save Group" if existing_group else "Create Group")
        btn_save.setObjectName("PrimaryButton")
        btn_cancel.clicked.connect(self.reject)
        btn_save.clicked.connect(self._on_save)
        bottom.addWidget(btn_cancel)
        bottom.addWidget(btn_save)
        layout.addLayout(bottom)

    def _select_online(self) -> None:
        for did, cb in self._checkboxes.items():
            cb.setChecked(did in self._online_ids)

    def _on_delete(self) -> None:
        self.delete_requested = True
        self.accept()

    def _on_save(self) -> None:
        name = self._name_edit.text().strip()
        if not name:
            QMessageBox.warning(self, "Group Name Required", "Please enter a name for the group.")
            return
        members = [did for did, cb in self._checkboxes.items() if cb.isChecked()]
        if not members:
            QMessageBox.warning(self, "Select Members", "Please select at least one device.")
            return
        self.group_name = name
        self.selected_member_ids = members
        self.accept()
