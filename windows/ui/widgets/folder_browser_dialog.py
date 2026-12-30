"""Interactive nested folder & subfolder browser dialog for KOY SHARE transfers."""

from __future__ import annotations

import os
import subprocess
import sys
from pathlib import Path
from typing import Callable

from PySide6.QtCore import Qt
from PySide6.QtWidgets import (
    QDialog,
    QHBoxLayout,
    QLabel,
    QListWidget,
    QListWidgetItem,
    QPushButton,
    QSlider,
    QVBoxLayout,
)

from windows.app.controller import format_bytes
from windows.call.media_io import InlineAudioPlayer
from windows.database.models import Transfer, TransferItem
from windows.ui.media_preview import AUDIO_EXTS, IMAGE_EXTS, VIDEO_EXTS


def _fmt_clock(ms: int) -> str:
    sec = max(0, int(ms // 1000))
    m, s = divmod(sec, 60)
    return f"{m:02d}:{s:02d}"


class TransferFolderBrowserDialog(QDialog):
    """Lets users drill into folders/subfolders, play MP3/audio inline, preview images, or open any file."""

    def __init__(
        self,
        transfer: Transfer,
        items: list[TransferItem],
        audio_player: InlineAudioPlayer,
        on_open_image: Callable[[Path], None],
        on_open_explorer: Callable[[Path], None],
        on_open_video: Callable[[Path], None] | None = None,
        parent=None,
    ) -> None:
        super().__init__(parent)
        self.transfer = transfer
        self.audio_player = audio_player
        self.on_open_image = on_open_image
        self.on_open_video = on_open_video
        self.on_open_explorer = on_open_explorer
        self.setWindowTitle(f"Browse — {transfer.file_name}")
        self.resize(700, 520)
        self.setStyleSheet(
            """
            QDialog { background: #141B24; color: #F1F5F9; }
            QLabel { color: #F1F5F9; }
            QListWidget { background: #1B2430; border: 1px solid #2B394A; border-radius: 10px; padding: 6px; color: #F1F5F9; }
            QListWidget::item { padding: 9px 10px; border-radius: 8px; }
            QListWidget::item:selected { background: #26384E; }
            QPushButton { background: #243242; color: #F1F5F9; border: 1px solid #33465B; border-radius: 8px; padding: 6px 12px; }
            QPushButton:hover { background: #2F4156; }
            """
        )

        # Build normalized entries: list of (relative_path, local_path, file_size)
        entries: list[tuple[str, str, int]] = []
        if items:
            for it in items:
                rel = it.relative_path.replace("\\", "/").strip("/")
                entries.append((rel, it.local_path, it.file_size))
        elif transfer.local_root_path:
            root_p = Path(transfer.local_root_path)
            if root_p.is_dir():
                for child in sorted(root_p.rglob("*")):
                    if child.is_file():
                        rel = f"{root_p.name}/{child.relative_to(root_p).as_posix()}"
                        entries.append((rel, str(child), child.stat().st_size))
        self._entries = entries

        # Auto-enter single root folder if all items share one
        first_segs = [e[0].split("/", 1)[0] for e in entries if "/" in e[0]]
        if entries and len(first_segs) == len(entries) and len(set(first_segs)) == 1:
            self._prefix = f"{first_segs[0]}/"
        else:
            self._prefix = ""

        self._seeking = False
        self._active_audio_path = ""

        root = QVBoxLayout(self)
        root.setContentsMargins(14, 12, 14, 12)
        root.setSpacing(10)

        top = QHBoxLayout()
        self._btn_up = QPushButton("Up")
        self._btn_up.clicked.connect(self._go_up)
        self._breadcrumb = QLabel()
        self._breadcrumb.setStyleSheet("font-size: 14px; font-weight: 700;")
        self._btn_explorer = QPushButton("Open in Explorer")
        self._btn_explorer.clicked.connect(self._open_current_in_explorer)
        top.addWidget(self._btn_up)
        top.addWidget(self._breadcrumb, 1)
        top.addWidget(self._btn_explorer)
        root.addLayout(top)

        self._count_lbl = QLabel()
        self._count_lbl.setStyleSheet("color: #94A3B8; font-size: 12px;")
        root.addWidget(self._count_lbl)

        self._list = QListWidget()
        self._list.itemDoubleClicked.connect(self._on_item_activated)
        root.addWidget(self._list, 1)

        # Inline mini audio player bar (visible when playing audio from this folder)
        self._player_bar = QHBoxLayout()
        self._btn_play_toggle = QPushButton("Pause")
        self._btn_play_toggle.clicked.connect(self._toggle_active_audio)
        self._audio_title = QLabel("")
        self._audio_title.setStyleSheet("font-weight: 600; color: #38BDF8;")
        self._slider = QSlider(Qt.Orientation.Horizontal)
        self._slider.setRange(0, 0)
        self._slider.sliderPressed.connect(lambda: setattr(self, "_seeking", True))
        self._slider.sliderReleased.connect(self._finish_seek)
        self._clock = QLabel("00:00 / 00:00")
        self._clock.setStyleSheet("color: #94A3B8; font-size: 11px;")
        for w in (self._btn_play_toggle, self._audio_title, self._slider, self._clock):
            w.setVisible(False)
            self._player_bar.addWidget(w, 1 if w is self._slider else 0)
        root.addLayout(self._player_bar)

        bottom = QHBoxLayout()
        hint = QLabel("Double-click a subfolder to open it, MP3/audio to play inline, or any file to open.")
        hint.setStyleSheet("color: #94A3B8; font-size: 11px;")
        btn_open_sel = QPushButton("Open Selected")
        btn_open_sel.clicked.connect(lambda: self._on_item_activated(self._list.currentItem()) if self._list.currentItem() else None)
        btn_close = QPushButton("Close")
        btn_close.clicked.connect(self.accept)
        bottom.addWidget(hint, 1)
        bottom.addWidget(btn_open_sel)
        bottom.addWidget(btn_close)
        root.addLayout(bottom)

        self.audio_player.position_changed.connect(self._on_audio_pos)
        self.audio_player.playback_changed.connect(self._on_audio_state)
        self._render_dir()

    def _render_dir(self) -> None:
        self._list.clear()
        self._breadcrumb.setText(self._prefix.rstrip("/").replace("/", " / ") or self.transfer.file_name)
        self._btn_up.setEnabled(bool(self._prefix))

        subdir_counts: dict[str, int] = {}
        files_here: list[tuple[str, str, int]] = []
        for rel, loc, size in self._entries:
            if not rel.startswith(self._prefix):
                continue
            rest = rel[len(self._prefix):]
            if "/" in rest:
                dname = rest.split("/", 1)[0]
                subdir_counts[dname] = subdir_counts.get(dname, 0) + 1
            else:
                files_here.append((rest, loc, size))

        for dname in sorted(subdir_counts, key=str.lower):
            cnt = subdir_counts[dname]
            lw = QListWidgetItem(f"[DIR]  {dname}   ({cnt} item{'s' if cnt != 1 else ''})")
            lw.setData(Qt.ItemDataRole.UserRole, ("dir", dname, ""))
            self._list.addItem(lw)

        for fname, loc, size in sorted(files_here, key=lambda x: x[0].lower()):
            ext = Path(fname).suffix.lower()
            tag = "[AUDIO]" if ext in AUDIO_EXTS else ("[IMG]" if ext in IMAGE_EXTS else f"[{ext.lstrip('.').upper() or 'FILE'}]")
            lw = QListWidgetItem(f"{tag}  {fname}   ({format_bytes(size)})")
            lw.setData(Qt.ItemDataRole.UserRole, ("file", fname, loc))
            self._list.addItem(lw)

        self._count_lbl.setText(f"{len(subdir_counts)} folder(s) • {len(files_here)} file(s)")

    def _go_up(self) -> None:
        if not self._prefix:
            return
        trimmed = self._prefix.rstrip("/")
        if "/" in trimmed:
            self._prefix = trimmed.rsplit("/", 1)[0] + "/"
        else:
            self._prefix = ""
        self._render_dir()

    def _on_item_activated(self, item: QListWidgetItem | None) -> None:
        if item is None:
            return
        kind, name, loc = item.data(Qt.ItemDataRole.UserRole)
        if kind == "dir":
            self._prefix = f"{self._prefix}{name}/"
            self._render_dir()
            return
        if not loc:
            return
        p = Path(loc)
        if not p.exists():
            return
        ext = p.suffix.lower()
        if ext in AUDIO_EXTS:
            self._active_audio_path = str(p)
            self._audio_title.setText(p.name)
            for w in (self._btn_play_toggle, self._audio_title, self._slider, self._clock):
                w.setVisible(True)
            playing = self.audio_player.toggle_play(p)
            self._btn_play_toggle.setText("Pause" if playing else "Play")
        elif ext in IMAGE_EXTS:
            self.on_open_image(p)
        elif ext in VIDEO_EXTS and self.on_open_video is not None:
            self.on_open_video(p)
        elif sys.platform == "win32":
            os.startfile(str(p))
        elif sys.platform == "darwin":
            subprocess.Popen(["open", str(p)])
        else:
            subprocess.Popen(["xdg-open", str(p)])

    def _open_current_in_explorer(self) -> None:
        for rel, loc, _ in self._entries:
            if loc and rel.startswith(self._prefix):
                p = Path(loc)
                if p.exists():
                    self.on_open_explorer(p.parent if p.is_file() else p)
                    return
        if self.transfer.local_root_path:
            rp = Path(self.transfer.local_root_path)
            self.on_open_explorer(rp if rp.is_dir() else rp.parent)

    def _toggle_active_audio(self) -> None:
        if self._active_audio_path:
            playing = self.audio_player.toggle_play(Path(self._active_audio_path))
            self._btn_play_toggle.setText("Pause" if playing else "Play")

    def _finish_seek(self) -> None:
        self._seeking = False
        if self._active_audio_path:
            self.audio_player.seek(Path(self._active_audio_path), self._slider.value())

    def _on_audio_pos(self, path: str, pos_ms: int, dur_ms: int) -> None:
        if path != self._active_audio_path:
            return
        if dur_ms > 0 and not self._seeking:
            self._slider.setRange(0, dur_ms)
            self._slider.setValue(pos_ms)
        self._clock.setText(f"{_fmt_clock(pos_ms)} / {_fmt_clock(dur_ms)}")

    def _on_audio_state(self, path: str, is_playing: bool) -> None:
        if path == self._active_audio_path:
            self._btn_play_toggle.setText("Pause" if is_playing else "Play")
