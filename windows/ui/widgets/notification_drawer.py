"""In-app notification center view."""

from __future__ import annotations

from datetime import datetime

from PySide6.QtCore import Signal
from PySide6.QtWidgets import (
    QFrame,
    QHBoxLayout,
    QLabel,
    QPushButton,
    QScrollArea,
    QVBoxLayout,
    QWidget,
)

from windows.notifications.manager import AppNotification


class NotificationCenterView(QWidget):
    clear_clicked = Signal()
    back_clicked = Signal()

    def __init__(self, parent=None) -> None:
        super().__init__(parent)
        self.setObjectName("ChatPane")

        root = QVBoxLayout(self)
        root.setContentsMargins(0, 0, 0, 0)

        header = QWidget()
        header.setObjectName("HeaderBar")
        header.setFixedHeight(64)
        hl = QHBoxLayout(header)
        hl.setContentsMargins(18, 8, 18, 8)
        self._btn_back = QPushButton("←")
        self._btn_back.setFixedSize(36, 36)
        self._btn_back.setVisible(False)
        self._btn_back.clicked.connect(self.back_clicked.emit)
        hl.addWidget(self._btn_back)
        title = QLabel("Notifications")
        title.setObjectName("Title")
        hl.addWidget(title, 1)
        btn_clear = QPushButton("Clear All")
        btn_clear.clicked.connect(self.clear_clicked.emit)
        hl.addWidget(btn_clear)
        root.addWidget(header)

        scroll = QScrollArea()
        scroll.setWidgetResizable(True)
        container = QWidget()
        self._layout = QVBoxLayout(container)
        self._layout.setContentsMargins(20, 14, 20, 14)
        self._layout.setSpacing(8)
        self._layout.addStretch()
        scroll.setWidget(container)
        root.addWidget(scroll, 1)

    def set_compact_mode(self, compact: bool) -> None:
        self._btn_back.setVisible(compact)

    def set_notifications(self, notes: list[AppNotification]) -> None:
        while self._layout.count() > 1:
            item = self._layout.takeAt(0)
            w = item.widget()
            if w is not None:
                w.deleteLater()

        if not notes:
            lbl = QLabel("All caught up — no notifications.")
            lbl.setObjectName("Muted")
            self._layout.insertWidget(0, lbl)
            return

        for n in notes:
            card = QFrame()
            card.setObjectName("Card")
            cl = QVBoxLayout(card)
            cl.setContentsMargins(12, 10, 12, 10)
            top = QHBoxLayout()
            t_lbl = QLabel(n.title)
            t_lbl.setStyleSheet("font-weight: 700;")
            ts = datetime.fromtimestamp(n.created_at).strftime("%H:%M:%S")
            time_lbl = QLabel(ts)
            time_lbl.setObjectName("Muted")
            top.addWidget(t_lbl, 1)
            top.addWidget(time_lbl)
            body = QLabel(n.message)
            body.setObjectName("Secondary")
            body.setWordWrap(True)
            cl.addLayout(top)
            cl.addWidget(body)
            self._layout.insertWidget(self._layout.count() - 1, card)
