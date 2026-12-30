"""Manages native Windows system tray notifications and the in-app notification center."""

from __future__ import annotations

import time
from dataclasses import dataclass, field
from typing import Callable

from PySide6.QtWidgets import QSystemTrayIcon


@dataclass
class AppNotification:
    id: str
    title: str
    message: str
    level: str = "info"  # info | success | warning | error
    created_at: float = field(default_factory=time.time)
    read: bool = False


class NotificationManager:
    """Dispatches notifications to both Windows native tray popups and in-app drawer."""

    def __init__(
        self,
        enabled: bool = True,
        notify_on_start: bool = True,
        notify_on_complete: bool = True,
        notify_on_error: bool = True,
        on_added: Callable[[AppNotification], None] | None = None,
    ) -> None:
        self.enabled = enabled
        self.notify_on_start = notify_on_start
        self.notify_on_complete = notify_on_complete
        self.notify_on_error = notify_on_error
        self.on_added = on_added
        self.tray_icon: QSystemTrayIcon | None = None
        self.items: list[AppNotification] = []
        self._counter = 0

    def attach_tray(self, tray_icon: QSystemTrayIcon | None) -> None:
        self.tray_icon = tray_icon

    def push(self, title: str, message: str, level: str = "info", category: str = "general") -> None:
        self._counter += 1
        note = AppNotification(
            id=f"n-{self._counter}",
            title=title,
            message=message,
            level=level,
        )
        self.items.insert(0, note)
        if len(self.items) > 100:
            self.items = self.items[:100]
        if self.on_added is not None:
            self.on_added(note)

        if not self.enabled:
            return
        if category == "start" and not self.notify_on_start:
            return
        if category == "complete" and not self.notify_on_complete:
            return
        if category == "error" and not self.notify_on_error:
            return

        if self.tray_icon is not None and QSystemTrayIcon.isSystemTrayAvailable():
            icon_enum = {
                "success": QSystemTrayIcon.MessageIcon.Information,
                "warning": QSystemTrayIcon.MessageIcon.Warning,
                "error": QSystemTrayIcon.MessageIcon.Critical,
            }.get(level, QSystemTrayIcon.MessageIcon.Information)
            self.tray_icon.showMessage(title, message, icon_enum, 4000)

    def unread_count(self) -> int:
        return sum(1 for n in self.items if not n.read)

    def mark_all_read(self) -> None:
        for n in self.items:
            n.read = True

    def clear(self) -> None:
        self.items.clear()
