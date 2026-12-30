"""Filterable transfer history view showing active, completed, failed, and cancelled transfers."""

from __future__ import annotations

from PySide6.QtCore import Signal
from PySide6.QtWidgets import (
    QComboBox,
    QHBoxLayout,
    QLabel,
    QPushButton,
    QScrollArea,
    QVBoxLayout,
    QWidget,
)

from windows.database.models import Transfer
from windows.ui.widgets.transfer_bubble import TransferBubbleWidget


class TransferHistoryView(QWidget):
    clear_history_clicked = Signal()
    pause_transfer = Signal(str)
    resume_transfer = Signal(str)
    cancel_transfer = Signal(str)
    retry_transfer = Signal(str)
    open_file = Signal(str)
    open_folder = Signal(str)

    def __init__(self, parent=None) -> None:
        super().__init__(parent)
        self.setObjectName("ChatPane")
        self._transfers: list[Transfer] = []
        self._bubbles: dict[str, TransferBubbleWidget] = {}

        root = QVBoxLayout(self)
        root.setContentsMargins(0, 0, 0, 0)
        root.setSpacing(0)

        header = QWidget()
        header.setObjectName("HeaderBar")
        header.setFixedHeight(64)
        hl = QHBoxLayout(header)
        hl.setContentsMargins(18, 8, 18, 8)
        title = QLabel("Transfer History")
        title.setObjectName("Title")
        hl.addWidget(title, 1)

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

        mode = self._filter.currentText()
        filtered = []
        for t in self._transfers:
            if mode == "Active" and t.status not in ("queued", "connecting", "awaiting_approval", "transferring", "paused", "verifying"):
                continue
            if mode == "Completed" and t.status != "completed":
                continue
            if mode == "Failed / Cancelled" and t.status not in ("failed", "cancelled", "rejected"):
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
