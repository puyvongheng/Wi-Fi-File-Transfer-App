"""Incoming transfer approval dialog displaying sender identity fingerprint."""

from __future__ import annotations

from PySide6.QtWidgets import QDialog, QHBoxLayout, QLabel, QPushButton, QVBoxLayout

from windows.app.controller import format_bytes
from windows.database.models import Device
from windows.network.security import format_fingerprint_short


class ApprovalDialog(QDialog):
    """Prompts user to Accept, Trust & Accept, Decline, or Block an incoming transfer."""

    def __init__(self, offer: dict, sender: Device, parent=None) -> None:
        super().__init__(parent)
        self.setWindowTitle("Incoming Transfer — KOY SHARE")
        self.setMinimumWidth(420)
        self.accepted_flag = False
        self.trust_flag = False
        self.block_flag = False

        layout = QVBoxLayout(self)
        layout.setContentsMargins(20, 18, 20, 18)
        layout.setSpacing(12)

        title = QLabel(f"{sender.device_name} wants to send files")
        title.setStyleSheet("font-size: 16px; font-weight: 700;")
        layout.addWidget(title)

        display_name = str(offer.get("display_name", "Files"))
        total_size = format_bytes(int(offer.get("total_size", 0)))
        count = int(offer.get("item_count", 1))
        info = QLabel(
            f"<b>{display_name}</b><br>"
            f"Items: {count}  •  Total size: {total_size}<br>"
            f"OS: {sender.operating_system.capitalize()}  •  Address: {sender.network_address}<br>"
            f"Key ID: <code>{format_fingerprint_short(sender.public_identity)}</code>"
        )
        info.setWordWrap(True)
        layout.addWidget(info)

        btns = QHBoxLayout()
        btn_block = QPushButton("Block")
        btn_block.setObjectName("DangerButton")
        btn_decline = QPushButton("Decline")
        btn_accept = QPushButton("Accept")
        btn_trust = QPushButton("Trust & Accept")
        btn_trust.setObjectName("PrimaryButton")

        btn_block.clicked.connect(self._on_block)
        btn_decline.clicked.connect(self.reject)
        btn_accept.clicked.connect(self._on_accept)
        btn_trust.clicked.connect(self._on_trust_accept)

        btns.addWidget(btn_block)
        btns.addStretch()
        btns.addWidget(btn_decline)
        btns.addWidget(btn_accept)
        btns.addWidget(btn_trust)
        layout.addLayout(btns)

    def _on_accept(self) -> None:
        self.accepted_flag = True
        self.accept()

    def _on_trust_accept(self) -> None:
        self.accepted_flag = True
        self.trust_flag = True
        self.accept()

    def _on_block(self) -> None:
        self.block_flag = True
        self.reject()
