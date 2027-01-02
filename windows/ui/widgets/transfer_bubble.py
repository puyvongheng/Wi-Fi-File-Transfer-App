"""Telegram-inspired file/folder/media-album transfer bubble with inline video/GIF/audio preview."""

from __future__ import annotations

import os
from datetime import datetime
from pathlib import Path

from PySide6.QtCore import QPoint, QRectF, Qt, Signal
from PySide6.QtGui import (
    QColor,
    QFont,
    QImage,
    QImageIOHandler,
    QImageReader,
    QMovie,
    QPainter,
    QPainterPath,
    QPixmap,
    QPolygonF,
)
from PySide6.QtWidgets import (
    QApplication,
    QFrame,
    QHBoxLayout,
    QLabel,
    QMenu,
    QProgressBar,
    QPushButton,
    QSlider,
    QVBoxLayout,
    QWidget,
)

from windows.app.controller import format_bytes, format_duration, format_eta, format_speed
from windows.database.models import Transfer, TransferItem
from windows.ui.media_preview import (
    AUDIO_EXTS,
    IMAGE_EXTS,
    VIDEO_EXTS,
    VideoThumbnailExtractor,
    crop_center_pixmap,
    extract_apk_icon,
    extract_audio_cover_art,
    format_media_duration,
    is_apk_path,
    is_gif_path,
    is_media_path,
    is_video_path,
)

_WAVE_BARS = (
    0.18, 0.28, 0.22, 0.48, 0.68, 0.90, 0.52, 0.86, 0.72, 1.0,
    0.78, 0.50, 0.84, 0.42, 0.64, 0.92, 0.56, 0.76, 0.36, 0.68,
    0.46, 0.88, 0.58, 0.38, 0.74, 0.44, 0.30, 0.52, 0.26, 0.34,
)


def _fmt_clock(ms: int) -> str:
    sec = max(0, int(ms // 1000))
    m, s = divmod(sec, 60)
    return f"{m:02d}:{s:02d}"


def format_completed_stats(transfer: Transfer) -> str:
    dur_sec = transfer.eta_seconds
    if dur_sec <= 0.0 and transfer.completed_at > transfer.created_at:
        dur_sec = max(0.1, (transfer.completed_at - transfer.created_at) / 1000.0)
    if dur_sec <= 0.0:
        dur_sec = 0.1
    avg_speed = transfer.speed
    if avg_speed <= 0.0 and transfer.file_size > 0:
        avg_speed = transfer.file_size / dur_sec
    size_str = format_bytes(transfer.file_size)
    if avg_speed > 0.0:
        return f"{size_str}  •  Avg {format_speed(avg_speed)}  •  {format_duration(dur_sec)}"
    return f"{size_str}  •  {format_duration(dur_sec)}"


class _WaveformStrip(QWidget):
    def __init__(self, parent=None) -> None:
        super().__init__(parent)
        self.setFixedHeight(26)
        self.setMinimumWidth(160)
        self._progress = 1.0

    def set_progress(self, ratio: float) -> None:
        self._progress = max(0.0, min(1.0, ratio))
        self.update()

    def paintEvent(self, event) -> None:
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        n = len(_WAVE_BARS)
        slot = self.width() / n
        bar_w = max(2.0, slot * 0.56)
        played_idx = int(n * self._progress)
        for i, amp in enumerate(_WAVE_BARS):
            bh = max(4.0, (self.height() - 4) * amp)
            x = i * slot
            y = (self.height() - bh) / 2.0
            color = QColor("#3390EC") if i <= played_idx else QColor(51, 144, 236, 90)
            p.setPen(Qt.PenStyle.NoPen)
            p.setBrush(color)
            p.drawRoundedRect(int(x), int(y), int(bar_w), int(bh), 1.5, 1.5)
        p.end()


class _MediaTileWidget(QWidget):
    """Single cropped image/GIF/video tile inside a Telegram-style album mosaic."""

    clicked = Signal(int)

    def __init__(
        self,
        media_path: Path,
        media_index: int,
        tile_w: int,
        tile_h: int,
        overflow_count: int = 0,
        radius: int = 8,
        time_text: str = "",
        parent=None,
    ) -> None:
        super().__init__(parent)
        self.media_path = media_path
        self.media_index = media_index
        self._tile_w = tile_w
        self._tile_h = tile_h
        self._overflow_count = overflow_count
        self._radius = radius
        self._time_text = time_text
        self._is_video = is_video_path(media_path)
        self._is_gif = is_gif_path(media_path)
        self._duration_ms = 0
        self._pixmap = QPixmap()
        self._movie: QMovie | None = None

        self.setFixedSize(tile_w, tile_h)
        self.setCursor(Qt.CursorShape.PointingHandCursor)
        self.setToolTip(media_path.name)

        if self._is_gif and media_path.is_file():
            movie = QMovie(str(media_path), parent=self)
            movie.setCacheMode(QMovie.CacheMode.CacheAll)
            movie.frameChanged.connect(self._on_movie_frame)
            self._movie = movie
            movie.start()
        elif self._is_video and media_path.is_file():
            VideoThumbnailExtractor.instance().request_thumbnail(media_path, self._on_video_thumb)
        elif media_path.is_file():
            pm = QPixmap(str(media_path))
            if not pm.isNull():
                self._pixmap = crop_center_pixmap(pm, tile_w, tile_h, radius=self._radius)

    def _on_movie_frame(self, _frame_idx: int) -> None:
        if self._movie is None:
            return
        pm = self._movie.currentPixmap()
        if not pm.isNull():
            self._pixmap = crop_center_pixmap(pm, self._tile_w, self._tile_h, radius=self._radius)
            self.update()

    def _on_video_thumb(self, pm: QPixmap, duration_ms: int) -> None:
        try:
            self._duration_ms = duration_ms
            if not pm.isNull():
                self._pixmap = crop_center_pixmap(pm, self._tile_w, self._tile_h, radius=self._radius)
            self.update()
        except RuntimeError:
            pass

    def stop_movie(self) -> None:
        if self._movie is not None:
            self._movie.stop()
            self._movie.deleteLater()
            self._movie = None

    def mouseReleaseEvent(self, event) -> None:
        if event.button() == Qt.MouseButton.LeftButton:
            self.clicked.emit(self.media_index)
            event.accept()
            return
        super().mouseReleaseEvent(event)

    def paintEvent(self, event) -> None:
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing, True)
        p.setRenderHint(QPainter.RenderHint.TextAntialiasing, True)
        r = QRectF(0.0, 0.0, float(self.width()), float(self.height()))
        clip = QPainterPath()
        clip.addRoundedRect(r, float(self._radius), float(self._radius))
        p.setClipPath(clip)

        if not self._pixmap.isNull():
            p.drawPixmap(0, 0, self._pixmap)
        else:
            is_light = self.palette().window().color().lightness() > 128
            p.fillRect(r, QColor("#E2E8F0") if is_light else QColor("#121B26"))

        # Top-left badge (GIF or Video duration)
        badge_text = ""
        if self._is_gif:
            badge_text = "GIF"
        elif self._is_video:
            badge_text = format_media_duration(self._duration_ms) if self._duration_ms > 0 else "VIDEO"

        if badge_text:
            font = QFont("Segoe UI", 8, QFont.Weight.Bold)
            p.setFont(font)
            fm = p.fontMetrics()
            bw = fm.horizontalAdvance(badge_text) + 12
            bh = 18
            br = QRectF(6.0, 6.0, float(bw), float(bh))
            p.setPen(Qt.PenStyle.NoPen)
            p.setBrush(QColor(0, 0, 0, 155))
            p.drawRoundedRect(br, 6.0, 6.0)
            p.setPen(QColor("#FFFFFF"))
            p.drawText(br, Qt.AlignmentFlag.AlignCenter, badge_text)

        # Center overlay: +N overflow OR video play triangle
        if self._overflow_count > 0:
            p.fillRect(r, QColor(0, 0, 0, 145))
            p.setFont(QFont("Segoe UI", 18, QFont.Weight.Bold))
            p.setPen(QColor("#FFFFFF"))
            p.drawText(r, Qt.AlignmentFlag.AlignCenter, f"+{self._overflow_count}")
        elif self._is_video:
            cx, cy = r.center().x(), r.center().y()
            rad = min(22.0, min(self.width(), self.height()) * 0.22)
            p.setPen(Qt.PenStyle.NoPen)
            p.setBrush(QColor(0, 0, 0, 155))
            p.drawEllipse(QRectF(cx - rad, cy - rad, rad * 2, rad * 2))
            tri = QPolygonF(
                [
                    QPoint(int(cx - rad * 0.28), int(cy - rad * 0.42)),
                    QPoint(int(cx - rad * 0.28), int(cy + rad * 0.42)),
                    QPoint(int(cx + rad * 0.48), int(cy)),
                ]
            )
            p.setBrush(QColor("#FFFFFF"))
            p.drawPolygon(tri)

        # Bottom-right translucent timestamp pill for borderless completed media
        if self._time_text:
            tf = QFont("Segoe UI", 8, QFont.Weight.DemiBold)
            p.setFont(tf)
            tfm = p.fontMetrics()
            tw = tfm.horizontalAdvance(self._time_text) + 12
            th = 18
            tr = QRectF(float(self.width() - tw - 6), float(self.height() - th - 6), float(tw), float(th))
            p.setPen(Qt.PenStyle.NoPen)
            p.setBrush(QColor(0, 0, 0, 145))
            p.drawRoundedRect(tr, 8.0, 8.0)
            p.setPen(QColor("#FFFFFF"))
            p.drawText(tr, Qt.AlignmentFlag.AlignCenter, self._time_text)

        p.end()


class TransferBubbleWidget(QFrame):
    """Displays a file, folder, media album mosaic, video/GIF preview, MP3/audio player, or voice note."""

    pause_clicked = Signal(str)
    resume_clicked = Signal(str)
    cancel_clicked = Signal(str)
    retry_clicked = Signal(str)
    open_file_clicked = Signal(str)
    open_media_item_clicked = Signal(str, int)
    open_folder_clicked = Signal(str)
    play_audio_clicked = Signal(str)
    seek_audio_requested = Signal(str, int)
    forward_clicked = Signal(str)
    delete_clicked = Signal(str)

    def __init__(
        self,
        transfer: Transfer,
        parent=None,
        recipient_label: str = "",
        items: list[TransferItem] | None = None,
    ) -> None:
        super().__init__(parent)
        self.transfer_id = transfer.transfer_id
        self.local_path = transfer.local_root_path
        self.setObjectName("TransferCard")
        self.setProperty("direction", transfer.direction)
        self.setProperty("mosaic", False)
        self.setMinimumWidth(220)
        self.setMaximumWidth(460)
        self.setCursor(Qt.CursorShape.PointingHandCursor)

        self._seeking = False
        self._is_playing = False
        self._is_audio = False
        self._is_voice = False
        self._items: list[TransferItem] = list(items) if items else []
        self._mosaic_sig: tuple[str, ...] = ()
        self._tiles: list[_MediaTileWidget] = []

        root = QVBoxLayout(self)
        root.setContentsMargins(10, 10, 10, 10)
        root.setSpacing(6)
        self._root_layout = root

        if recipient_label:
            rec_lbl = QLabel(recipient_label)
            rec_lbl.setObjectName("RecipientBadge")
            root.addWidget(rec_lbl, alignment=Qt.AlignmentFlag.AlignLeft)

        # Telegram-style inline image / GIF / video / album mosaic container
        self._mosaic_host = QWidget()
        self._mosaic_layout = QVBoxLayout(self._mosaic_host)
        self._mosaic_layout.setContentsMargins(0, 0, 0, 0)
        self._mosaic_layout.setSpacing(3)
        self._mosaic_host.setVisible(False)
        root.addWidget(self._mosaic_host)

        # Header row: circular play button (audio) OR badge + filename + stats
        self._header_widget = QWidget()
        top = QHBoxLayout(self._header_widget)
        top.setContentsMargins(2, 0, 2, 0)
        top.setSpacing(10)

        self._btn_play_circle = QPushButton("▶")
        self._btn_play_circle.setFixedSize(42, 42)
        self._btn_play_circle.setStyleSheet(
            "QPushButton { background-color: #3390EC; color: #FFFFFF; border-radius: 21px; "
            "font-size: 15px; font-weight: 700; border: none; padding: 0; } "
            "QPushButton:hover { background-color: #469FF5; }"
        )
        self._btn_play_circle.clicked.connect(lambda: self.play_audio_clicked.emit(self.transfer_id))
        self._btn_play_circle.setVisible(False)
        top.addWidget(self._btn_play_circle)

        self._badge = QLabel("DIR" if transfer.is_folder else self._ext_badge(transfer.file_name))
        self._badge.setFixedSize(40, 40)
        self._badge.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self._badge.setObjectName("FileExtBadge")
        top.addWidget(self._badge)

        meta_col = QVBoxLayout()
        meta_col.setSpacing(2)
        self._name_label = QLabel(transfer.file_name)
        self._name_label.setWordWrap(True)
        self._name_label.setStyleSheet("font-weight: 600; font-size: 13px;")
        self._wave_widget = _WaveformStrip()
        self._wave_widget.setVisible(False)
        self._stats_label = QLabel()
        self._stats_label.setObjectName("Secondary")
        meta_col.addWidget(self._name_label)
        meta_col.addWidget(self._wave_widget)
        meta_col.addWidget(self._stats_label)
        top.addLayout(meta_col, 1)
        root.addWidget(self._header_widget)

        # Compact caption shown below media mosaic instead of redundant generic icon box
        self._compact_stats_lbl = QLabel()
        self._compact_stats_lbl.setObjectName("Secondary")
        self._compact_stats_lbl.setVisible(False)
        root.addWidget(self._compact_stats_lbl)

        # Inline audio seek slider (MP3 / Music files)
        self._audio_row = QHBoxLayout()
        self._audio_slider = QSlider(Qt.Orientation.Horizontal)
        self._audio_slider.setRange(0, 0)
        self._audio_slider.sliderPressed.connect(lambda: setattr(self, "_seeking", True))
        self._audio_slider.sliderReleased.connect(self._on_seek_released)
        self._audio_clock = QLabel("00:00")
        self._audio_clock.setObjectName("Muted")
        self._audio_slider.setVisible(False)
        self._audio_clock.setVisible(False)
        self._audio_row.addWidget(self._audio_slider, 1)
        self._audio_row.addWidget(self._audio_clock)
        root.addLayout(self._audio_row)

        # Progress bar
        self._progress = QProgressBar()
        self._progress.setRange(0, 100)
        self._progress.setTextVisible(False)
        root.addWidget(self._progress)

        # Detail & timestamp row
        self._info_widget = QWidget()
        info_row = QHBoxLayout(self._info_widget)
        info_row.setContentsMargins(0, 0, 0, 0)
        self._detail_label = QLabel()
        self._detail_label.setObjectName("Muted")
        ts_str = datetime.fromtimestamp(transfer.created_at / 1000.0).strftime("%H:%M") if transfer.created_at else ""
        self._time_label = QLabel(ts_str)
        self._time_label.setObjectName("Muted")
        info_row.addWidget(self._detail_label, 1)
        info_row.addWidget(self._time_label)
        root.addWidget(self._info_widget)

        # Action buttons (only shown while active/paused/retryable; Open File & Open in Explorer live in right-click menu)
        self._btn_container = QWidget()
        btn_row = QHBoxLayout(self._btn_container)
        btn_row.setContentsMargins(0, 0, 0, 0)
        btn_row.setSpacing(6)
        self._btn_pause = QPushButton("⏸ Pause")
        self._btn_resume = QPushButton("▶ Resume")
        self._btn_cancel = QPushButton("✕ Stop")
        self._btn_retry = QPushButton("▶ Resume / Retry")
        self._btn_delete = QPushButton("🗑 Delete")
        for b in (self._btn_pause, self._btn_resume, self._btn_cancel, self._btn_retry, self._btn_delete):
            b.setStyleSheet("padding: 4px 10px; font-size: 11px; border-radius: 7px;")
            btn_row.addWidget(b)
        btn_row.addStretch()
        root.addWidget(self._btn_container)

        self._btn_pause.clicked.connect(lambda: self.pause_clicked.emit(self.transfer_id))
        self._btn_resume.clicked.connect(lambda: self.resume_clicked.emit(self.transfer_id))
        self._btn_cancel.clicked.connect(lambda: self.cancel_clicked.emit(self.transfer_id))
        self._btn_retry.clicked.connect(lambda: self.retry_clicked.emit(self.transfer_id))
        self._btn_delete.clicked.connect(lambda: self.delete_clicked.emit(self.transfer_id))

        self._can_open = False
        self._open_action_label = "Open File"
        self.setContextMenuPolicy(Qt.ContextMenuPolicy.CustomContextMenu)
        self.customContextMenuRequested.connect(self._show_context_menu)
        self.update_transfer(transfer, items=self._items)

    def set_compact_width(self, max_width: int) -> None:
        self.setMaximumWidth(max(220, max_width))

    def _clear_mosaic(self) -> None:
        for t in self._tiles:
            t.stop_movie()
        self._tiles.clear()
        while self._mosaic_layout.count():
            item = self._mosaic_layout.takeAt(0)
            w = item.widget()
            if w is not None:
                w.deleteLater()
        self._mosaic_sig = ()

    def _collect_media_paths(self, transfer: Transfer) -> list[Path]:
        paths: list[Path] = []
        if self._items:
            for it in self._items:
                if it.local_path:
                    p = Path(it.local_path)
                    if is_media_path(p) and p.is_file():
                        paths.append(p)
        if not paths and transfer.local_root_path:
            rp = Path(transfer.local_root_path)
            if rp.is_file() and is_media_path(rp):
                paths.append(rp)
            elif rp.is_dir():
                for child in sorted(rp.rglob("*")):
                    if child.is_file() and is_media_path(child):
                        paths.append(child)
                        if len(paths) >= 12:
                            break
        return paths

    def _build_media_mosaic(self, media_paths: list[Path], time_text: str = "") -> None:
        sig = (tuple(str(p) for p in media_paths), time_text)
        if sig == self._mosaic_sig and self._tiles:
            return
        self._clear_mosaic()
        self._mosaic_sig = sig
        count = len(media_paths)
        if count == 0:
            self._mosaic_host.setVisible(False)
            return

        # Telegram-inspired mosaic row specs: list of (start_idx, num_cols, tile_w, tile_h)
        gap = 2
        max_w = 380
        tile_radius = 12 if count == 1 else 8
        last_visible_idx = min(count, 6) - 1
        rows_spec: list[tuple[int, int, int, int]]
        if count == 1:
            tile_h = 224
            try:
                reader = QImageReader(str(media_paths[0]))
                reader.setAutoTransform(True)
                sz = reader.size()
                if sz.isValid() and sz.width() > 0 and sz.height() > 0:
                    w, h = sz.width(), sz.height()
                    if reader.transformation() in (
                        QImageIOHandler.Transformation.TransformationRotate90,
                        QImageIOHandler.Transformation.TransformationRotate270,
                        QImageIOHandler.Transformation.TransformationMirrorAndRotate90,
                        QImageIOHandler.Transformation.TransformationFlipAndRotate90,
                    ):
                        w, h = h, w
                    tile_h = max(140, min(440, int(round(max_w * (h / float(w))))))
            except Exception:
                tile_h = 224
            rows_spec = [(0, 1, max_w, tile_h)]
        elif count == 2:
            rows_spec = [(0, 2, (max_w - gap) // 2, 176)]
        elif count == 3:
            rows_spec = [
                (0, 1, max_w, 182),
                (1, 2, (max_w - gap) // 2, 132),
            ]
        elif count == 4:
            tw = (max_w - gap) // 2
            rows_spec = [
                (0, 2, tw, 142),
                (2, 2, tw, 142),
            ]
        elif count == 5:
            # Exact 2 + 3 album grid matching Telegram reference screenshot
            rows_spec = [
                (0, 2, (max_w - gap) // 2, 152),
                (2, 3, (max_w - gap * 2) // 3, 130),
            ]
        else:
            # 6+ items: 2 rows × 3 tiles, with +N badge on tile #6
            tw = (max_w - gap * 2) // 3
            rows_spec = [
                (0, 3, tw, 130),
                (3, 3, tw, 126),
            ]

        for row_start, cols, tw, th in rows_spec:
            row_w = QWidget()
            rl = QHBoxLayout(row_w)
            rl.setContentsMargins(0, 0, 0, 0)
            rl.setSpacing(gap)
            for c in range(cols):
                idx = row_start + c
                if idx >= count:
                    break
                overflow = (count - 6) if (count > 6 and idx == 5) else 0
                tile_time = time_text if idx == last_visible_idx else ""
                tile = _MediaTileWidget(
                    media_paths[idx],
                    idx,
                    tw,
                    th,
                    overflow_count=overflow,
                    radius=tile_radius,
                    time_text=tile_time,
                )
                tile.clicked.connect(lambda m_idx: self.open_media_item_clicked.emit(self.transfer_id, m_idx))
                self._tiles.append(tile)
                rl.addWidget(tile)
            self._mosaic_layout.addWidget(row_w)

        self._mosaic_host.setVisible(True)

    def _show_context_menu(self, pos: QPoint) -> None:
        menu = QMenu(self)
        act_open = menu.addAction(self._open_action_label) if self._can_open else None
        act_copy_img = None
        if self._can_open and self.local_path:
            lp = Path(self.local_path)
            if lp.is_file() and lp.suffix.lower() in IMAGE_EXTS:
                act_copy_img = menu.addAction("Copy Image")
        act_explorer = menu.addAction("Open in Explorer") if self._can_open else None
        act_forward = menu.addAction("Forward...") if self._can_open else None
        if self._can_open:
            menu.addSeparator()
        act_del = menu.addAction("Delete from Chat")
        chosen = menu.exec(self.mapToGlobal(pos))
        if chosen is not None and chosen == act_open:
            self.open_file_clicked.emit(self.transfer_id)
        elif chosen is not None and chosen == act_copy_img:
            img = QImage(self.local_path)
            if not img.isNull():
                QApplication.clipboard().setImage(img)
        elif chosen is not None and chosen == act_explorer:
            self.open_folder_clicked.emit(self.transfer_id)
        elif chosen is not None and chosen == act_forward:
            self.forward_clicked.emit(self.transfer_id)
        elif chosen == act_del:
            self.delete_clicked.emit(self.transfer_id)

    def _on_seek_released(self) -> None:
        self._seeking = False
        self.seek_audio_requested.emit(self.transfer_id, int(self._audio_slider.value()))

    def set_audio_state(self, playing: bool, pos_ms: int, dur_ms: int) -> None:
        self._is_playing = playing
        self._btn_play_circle.setText("❚❚" if playing else "▶")
        if self._is_voice:
            ratio = (pos_ms / float(dur_ms)) if dur_ms > 0 and (playing or pos_ms > 0) else 1.0
            self._wave_widget.set_progress(ratio)
        elif self._is_audio:
            self._audio_slider.setVisible(dur_ms > 0 and (playing or pos_ms > 0))
            self._audio_clock.setVisible(dur_ms > 0 and (playing or pos_ms > 0))
            if dur_ms > 0 and not self._seeking:
                self._audio_slider.setRange(0, dur_ms)
                self._audio_slider.setValue(pos_ms)
            self._audio_clock.setText(f"{_fmt_clock(pos_ms)} / {_fmt_clock(dur_ms)}")

    def mouseReleaseEvent(self, event) -> None:
        if event.button() == Qt.MouseButton.LeftButton and self._can_open:
            self.open_file_clicked.emit(self.transfer_id)
        super().mouseReleaseEvent(event)

    def update_transfer(self, transfer: Transfer, items: list[TransferItem] | None = None) -> None:
        if items is not None:
            self._items = list(items)
        self.local_path = transfer.local_root_path
        self._name_label.setText(transfer.file_name)
        pct = max(0, min(100, int(round(transfer.progress))))
        self._progress.setValue(pct)
        self._progress.setVisible(
            transfer.status in ("queued", "connecting", "awaiting_approval", "transferring", "paused", "verifying")
        )

        is_folder_or_multi = transfer.is_folder or transfer.item_count > 1
        ext = Path(transfer.file_name).suffix.lower()
        self._is_audio = (not is_folder_or_multi) and (ext in AUDIO_EXTS)
        self._is_voice = self._is_audio and transfer.file_name.lower().startswith("voice_")

        transferred_str = format_bytes(transfer.transferred_bytes)
        total_str = format_bytes(transfer.file_size)

        if transfer.status == "completed":
            stats_text = format_completed_stats(transfer)
            self._stats_label.setText(stats_text)
            arrow = "Sent" if transfer.direction == "outgoing" else "Received"
            self._detail_label.setText(f"{arrow}  •  Verified SHA-256")
        elif transfer.status == "transferring":
            speed_str = format_speed(transfer.speed)
            eta_str = format_eta(transfer.eta_seconds)
            stats_text = f"{transferred_str} / {total_str}  •  {pct}%"
            self._stats_label.setText(stats_text)
            self._detail_label.setText(f"Speed: {speed_str}  •  Remaining: {eta_str}")
        elif transfer.status == "paused":
            stats_text = f"{transferred_str} / {total_str}  •  {pct}%"
            self._stats_label.setText(stats_text)
            self._detail_label.setText("Paused")
        elif transfer.status == "awaiting_approval":
            stats_text = f"{transferred_str} / {total_str}  •  {pct}%"
            self._stats_label.setText(stats_text)
            self._detail_label.setText("Waiting for approval...")
        elif transfer.status == "connecting":
            stats_text = f"{transferred_str} / {total_str}  •  {pct}%"
            self._stats_label.setText(stats_text)
            self._detail_label.setText("Connecting (TLS 1.3)...")
        elif transfer.status in ("failed", "rejected", "cancelled"):
            stats_text = f"{transferred_str} / {total_str}  •  {pct}%"
            self._stats_label.setText(stats_text)
            msg = transfer.error_message or transfer.status.capitalize()
            self._detail_label.setText(f"{transfer.status.capitalize()}: {msg}")
        else:
            stats_text = f"{transferred_str} / {total_str}  •  {pct}%"
            self._stats_label.setText(stats_text)
            self._detail_label.setText(transfer.status.replace("_", " ").capitalize())

        is_active = transfer.status in ("queued", "connecting", "transferring")
        is_paused = transfer.status == "paused"
        is_cancelable = transfer.status in ("queued", "connecting", "awaiting_approval", "transferring", "paused")
        is_retryable = transfer.direction == "outgoing" and transfer.status in ("failed", "cancelled", "rejected")
        is_openable = (bool(transfer.local_root_path) or is_folder_or_multi) and (
            transfer.status == "completed" or transfer.direction == "outgoing"
        )

        media_paths = self._collect_media_paths(transfer) if is_openable else []
        showing_mosaic = bool(media_paths) and not self._is_audio
        style_changed = (
            self.property("direction") != transfer.direction
            or bool(self.property("mosaic")) != showing_mosaic
        )
        if style_changed:
            self.setProperty("direction", transfer.direction)
            self.setProperty("mosaic", showing_mosaic)
            self.style().unpolish(self)
            self.style().polish(self)
        if showing_mosaic:
            is_done = transfer.status == "completed"
            self._build_media_mosaic(
                media_paths,
                time_text=self._time_label.text() if is_done else "",
            )
            self._root_layout.setContentsMargins(0, 0, 0, 0)
            self._root_layout.setSpacing(0)
            self.setMinimumWidth(0)
            self.setMaximumWidth(380)
            self._header_widget.setVisible(False)
            if is_done:
                self._compact_stats_lbl.setStyleSheet("")
                self._compact_stats_lbl.setVisible(False)
                self._info_widget.setVisible(False)
            else:
                caption = (
                    f"{transfer.file_name}  •  {stats_text}"
                    if len(media_paths) == 1
                    else f"{len(media_paths)} media  •  {stats_text}"
                )
                self._compact_stats_lbl.setText(caption)
                self._compact_stats_lbl.setStyleSheet("padding: 4px 4px 2px 4px;")
                self._compact_stats_lbl.setVisible(True)
                self._info_widget.setVisible(True)
        else:
            self._clear_mosaic()
            self.setMinimumWidth(220)
            self.setMaximumWidth(460)
            self._root_layout.setContentsMargins(10, 10, 10, 10)
            self._root_layout.setSpacing(6)
            self._mosaic_host.setVisible(False)
            self._compact_stats_lbl.setStyleSheet("")
            self._compact_stats_lbl.setVisible(False)
            self._header_widget.setVisible(True)
            self._info_widget.setVisible(True)

        self._btn_play_circle.setVisible(self._is_audio and is_openable)
        audio_cover = QPixmap()
        if self._is_audio and is_openable and transfer.local_root_path:
            audio_cover = extract_audio_cover_art(transfer.local_root_path, size=42)
        if not audio_cover.isNull():
            self._badge.setPixmap(audio_cover)
            self._badge.setText("")
            self._badge.setStyleSheet("background: transparent; border-radius: 10px;")
            self._badge.setVisible(True)
        else:
            self._badge.setVisible(not (self._is_audio and is_openable))
        if (not self._is_audio) and (not showing_mosaic) and transfer.local_root_path and is_apk_path(transfer.local_root_path):
            apk_pm = extract_apk_icon(transfer.local_root_path, size=40)
            if not apk_pm.isNull():
                self._badge.setPixmap(apk_pm)
                self._badge.setText("")
                self._badge.setStyleSheet("background: transparent; border-radius: 10px;")
        self._wave_widget.setVisible(self._is_voice)
        self._name_label.setVisible(not self._is_voice)

        is_deletable_failed = transfer.status in ("failed", "cancelled", "rejected")
        self._btn_pause.setVisible(is_active)
        self._btn_resume.setVisible(is_paused)
        self._btn_cancel.setVisible(is_cancelable)
        self._btn_retry.setVisible(is_retryable)
        self._btn_delete.setVisible(is_deletable_failed)
        self._btn_container.setVisible(
            is_active or is_paused or is_cancelable or is_retryable or is_deletable_failed
        )

        self._open_action_label = "Browse Folder" if is_folder_or_multi else "Open File"
        self._can_open = is_openable

    @staticmethod
    def _ext_badge(name: str) -> str:
        ext = os.path.splitext(name)[1].lstrip(".").upper()
        if not ext:
            return "FILE"
        return ext[:4]
