"""Filterable transfer history view showing active, completed, failed, and cancelled transfers."""

from __future__ import annotations

from pathlib import Path

from PySide6.QtCore import Signal
from PySide6.QtWidgets import (
    QComboBox,
    QHBoxLayout,
    QLabel,
    QLineEdit,
    QPushButton,
    QScrollArea,
    QVBoxLayout,
    QWidget,
)

from windows.database.models import Transfer
from windows.ui.media_preview import APK_EXTS, AUDIO_EXTS, IMAGE_EXTS, VIDEO_EXTS
from windows.ui.widgets.transfer_bubble import TransferBubbleWidget


class TransferHistoryView(QWidget):
    clear_history_clicked = Signal()
    pause_transfer = Signal(str)
    resume_transfer = Signal(str)
    cancel_transfer = Signal(str)
    retry_transfer = Signal(str)
    open_file = Signal(str)
    open_folder = Signal(str)
    back_clicked = Signal()

    def __init__(self, parent=None) -> None:
        super().__init__(parent)
        self.setObjectName("ChatPane")
        self._transfers: list[Transfer] = []
        self._download_dir: str = ""
        self._bubbles: dict[str, TransferBubbleWidget] = {}

        root = QVBoxLayout(self)
        root.setContentsMargins(0, 0, 0, 0)
        root.setSpacing(0)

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
        title = QLabel("Transfer History")
        title.setObjectName("Title")
        hl.addWidget(title, 1)

        self._search = QLineEdit()
        self._search.setPlaceholderText("Search files...")
        self._search.setMaximumWidth(220)
        self._search.textChanged.connect(self._render)
        hl.addWidget(self._search)

        self._type_filter = QComboBox()
        self._type_filter.addItems(["All Types", "Folders", "Photos", "Videos", "Audio", "APKs", "Docs"])
        self._type_filter.currentIndexChanged.connect(self._render)
        hl.addWidget(self._type_filter)

        self._filter = QComboBox()
        self._filter.addItems(["All", "Active", "Completed", "Failed / Cancelled"])
        self._filter.currentIndexChanged.connect(self._render)
        hl.addWidget(self._filter)

        btn_clear = QPushButton("Clear Completed")
        btn_clear.clicked.connect(self.clear_history_clicked.emit)
        hl.addWidget(btn_clear)
        root.addWidget(header)

        self._scroll = QScrollArea()
        self._scroll.setWidgetResizable(True)
        container = QWidget()
        self._list_layout = QVBoxLayout(container)
        self._list_layout.setContentsMargins(20, 14, 20, 14)
        self._list_layout.setSpacing(10)
        self._list_layout.addStretch()
        self._scroll.setWidget(container)
        root.addWidget(self._scroll, 1)

    def set_compact_mode(self, compact: bool) -> None:
        self._btn_back.setVisible(compact)
        self._type_filter.setVisible(not compact)
        self._filter.setVisible(not compact)
        self._search.setMaximumWidth(140 if compact else 220)

    def set_download_dir(self, download_dir: str) -> None:
        self._download_dir = str(download_dir or "")

    def _scan_disk_transfers(self, existing_paths: set[str]) -> list[Transfer]:
        if not self._download_dir:
            return []
        root = Path(self._download_dir)
        if not root.exists() or not root.is_dir():
            return []
        recovered: list[Transfer] = []
        try:
            for entry in root.iterdir():
                if entry.name.lower() == "profile" or entry.name.lower().endswith(".koypart"):
                    continue
                try:
                    resolved_key = str(entry.resolve()).lower()
                except OSError:
                    resolved_key = str(entry).lower()
                if resolved_key in existing_paths:
                    continue
                try:
                    st = entry.stat()
                    if entry.is_dir():
                        size = 0
                        count = 0
                        for sub in entry.rglob("*"):
                            if sub.is_file() and not sub.name.lower().endswith(".koypart"):
                                try:
                                    size += sub.stat().st_size
                                    count += 1
                                except OSError:
                                    pass
                        if count == 0:
                            continue
                        recovered.append(
                            Transfer(
                                transfer_id=f"disk:{entry.name}",
                                file_name=entry.name,
                                file_size=size,
                                transferred_bytes=size,
                                progress=100.0,
                                direction="incoming",
                                status="completed",
                                source_device="",
                                destination_device="",
                                is_folder=True,
                                item_count=count,
                                local_root_path=str(entry),
                                created_at=int(st.st_mtime * 1000),
                                completed_at=int(st.st_mtime * 1000),
                            )
                        )
                    elif entry.is_file():
                        recovered.append(
                            Transfer(
                                transfer_id=f"disk:{entry.name}",
                                file_name=entry.name,
                                file_size=st.st_size,
                                transferred_bytes=st.st_size,
                                progress=100.0,
                                direction="incoming",
                                status="completed",
                                source_device="",
                                destination_device="",
                                is_folder=False,
                                item_count=1,
                                local_root_path=str(entry),
                                created_at=int(st.st_mtime * 1000),
                                completed_at=int(st.st_mtime * 1000),
                            )
                        )
                except OSError:
                    continue
        except OSError:
            return []
        recovered.sort(key=lambda t: t.created_at, reverse=True)
        return recovered

    def set_transfers(self, transfers: list[Transfer]) -> None:
        self._transfers = transfers
        self._render()

    def update_transfer(self, transfer: Transfer) -> None:
        existing = self._bubbles.get(transfer.transfer_id)
        if existing is not None:
            existing.update_transfer(transfer)
        for i, t in enumerate(self._transfers):
            if t.transfer_id == transfer.transfer_id:
                self._transfers[i] = transfer
                return
        self._transfers.insert(0, transfer)
        if self.isVisible():
            self._render()

    def _render(self) -> None:
        self._bubbles.clear()
        while self._list_layout.count() > 1:
            item = self._list_layout.takeAt(0)
            w = item.widget()
            if w is not None:
                w.deleteLater()

        existing_paths: set[str] = set()
        for t in self._transfers:
            if t.local_root_path:
                try:
                    existing_paths.add(str(Path(t.local_root_path).resolve()).lower())
                except OSError:
                    existing_paths.add(str(t.local_root_path).lower())
        combined = list(self._transfers) + self._scan_disk_transfers(existing_paths)

        mode = self._filter.currentText()
        type_mode = self._type_filter.currentText()
        query = self._search.text().strip().lower()
        filtered = []
        for t in combined:
            if mode == "Active" and t.status not in ("queued", "connecting", "awaiting_approval", "transferring", "paused", "verifying"):
                continue
            if mode == "Completed" and t.status != "completed":
                continue
            if mode == "Failed / Cancelled" and t.status not in ("failed", "cancelled", "rejected"):
                continue
            if query and query not in (t.file_name or "").lower():
                continue
            if type_mode != "All Types":
                ext = Path(t.file_name or "").suffix.lower()
                if type_mode == "Folders" and not t.is_folder:
                    continue
                if type_mode == "Photos" and (t.is_folder or ext not in IMAGE_EXTS):
                    continue
                if type_mode == "Videos" and (t.is_folder or ext not in VIDEO_EXTS):
                    continue
                if type_mode == "Audio" and (t.is_folder or ext not in AUDIO_EXTS):
                    continue
                if type_mode == "APKs" and (t.is_folder or ext not in APK_EXTS):
                    continue
                if type_mode == "Docs" and (
                    t.is_folder or ext in IMAGE_EXTS or ext in VIDEO_EXTS or ext in AUDIO_EXTS or ext in APK_EXTS
                ):
                    continue
            filtered.append(t)

        if not filtered:
            empty = QLabel("No transfers match this filter yet.")
            empty.setObjectName("Muted")
            self._list_layout.insertWidget(0, empty)
            return

        for t in filtered:
            bubble = TransferBubbleWidget(t)
            bubble.setMaximumWidth(640)
            bubble.pause_clicked.connect(self.pause_transfer.emit)
            bubble.resume_clicked.connect(self.resume_transfer.emit)
            bubble.cancel_clicked.connect(self.cancel_transfer.emit)
            bubble.retry_clicked.connect(self.retry_transfer.emit)
            bubble.open_file_clicked.connect(self.open_file.emit)
            bubble.open_folder_clicked.connect(self.open_folder.emit)
            self._bubbles[t.transfer_id] = bubble
            self._list_layout.insertWidget(self._list_layout.count() - 1, bubble)
