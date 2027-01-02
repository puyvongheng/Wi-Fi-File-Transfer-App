"""Center Telegram-style conversation pane with drag-and-drop files/folders and transfer bubbles."""

from __future__ import annotations

from datetime import datetime, timedelta
from pathlib import Path
import tempfile

from PySide6.QtCore import QEvent, QPoint, QRectF, QSize, Qt, QTimer, Signal
from PySide6.QtGui import (
    QColor,
    QDragEnterEvent,
    QDragMoveEvent,
    QDropEvent,
    QFont,
    QFontMetrics,
    QImage,
    QKeySequence,
    QPainter,
    QPainterPath,
    QPen,
)
from PySide6.QtWidgets import (
    QApplication,
    QFileDialog,
    QFrame,
    QHBoxLayout,
    QLabel,
    QLineEdit,
    QMenu,
    QPushButton,
    QScrollArea,
    QSizePolicy,
    QVBoxLayout,
    QWidget,
)

from windows.database.models import Device, DeviceGroup, GroupMessage, Message, Transfer
from windows.ui.icons import create_device_avatar, create_ui_icon
from windows.ui.widgets.sidebar import ALL_DEVICES_ID, GROUP_ID_PREFIX
from windows.ui.widgets.transfer_bubble import TransferBubbleWidget


class _DropOverlayWidget(QWidget):
    """Telegram Desktop–inspired animated full-pane drag-and-drop overlay."""

    def __init__(self, parent=None) -> None:
        super().__init__(parent)
        self.setAttribute(Qt.WidgetAttribute.WA_TransparentForMouseEvents, True)
        self.setFocusPolicy(Qt.FocusPolicy.NoFocus)
        self.setAcceptDrops(False)
        self._is_dark = True
        self._mode = "file"
        self._title = "Drop files here"
        self._subtitle = "to send them without compression"
        self._opacity = 0.0
        self._anim_phase = 0.0
        self._anim_timer = QTimer(self)
        self._anim_timer.setInterval(25)  # ~40 FPS smooth fade + float
        self._anim_timer.timeout.connect(self._tick_animation)

    def start_show_animation(self) -> None:
        if not self.isVisible():
            self._opacity = 0.15
            self._anim_phase = 0.0
            self.show()
        self.raise_()
        if not self._anim_timer.isActive():
            self._anim_timer.start()
        self.update()

    def stop_and_hide(self) -> None:
        self._anim_timer.stop()
        self._opacity = 0.0
        self.hide()

    def _tick_animation(self) -> None:
        if not self.isVisible():
            self._anim_timer.stop()
            return
        if self._opacity < 1.0:
            self._opacity = min(1.0, self._opacity + 0.16)
        self._anim_phase = (self._anim_phase + 0.14) % 6.283185
        self.update()

    def set_dark_mode(self, is_dark: bool) -> None:
        if self._is_dark != is_dark:
            self._is_dark = is_dark
            self.update()

    def set_content(self, title: str, subtitle: str, mode: str = "file") -> None:
        if self._title != title or self._subtitle != subtitle or self._mode != mode:
            self._title = title
            self._subtitle = subtitle
            self._mode = mode
            self.update()

    def paintEvent(self, event) -> None:  # noqa: N802
        import math

        painter = QPainter(self)
        painter.setRenderHint(QPainter.RenderHint.Antialiasing, True)
        painter.setRenderHint(QPainter.RenderHint.TextAntialiasing, True)
        painter.setOpacity(max(0.05, min(1.0, self._opacity if self._opacity > 0.0 else 1.0)))

        outer = QRectF(self.rect())
        if self._is_dark:
            veil = QColor(11, 17, 24, 215)
            card_fill = QColor(20, 29, 38, 248)
            card_border = QColor(78, 164, 246, 95)
            accent = QColor("#4EA4F6")
            flap_color = QColor("#2B74B8")
            subtitle_color = QColor(78, 164, 246, 225)
        else:
            veil = QColor(228, 236, 244, 215)
            card_fill = QColor(248, 251, 255, 248)
            card_border = QColor(36, 129, 204, 110)
            accent = QColor("#2481CC")
            flap_color = QColor("#6BB5EC")
            subtitle_color = QColor(36, 129, 204, 225)

        painter.fillRect(outer, veil)

        inset = 10.0 + (1.0 - max(0.0, min(1.0, self._opacity))) * 8.0
        card_rect = outer.adjusted(inset, inset, -inset, -inset)
        card_path = QPainterPath()
        card_path.addRoundedRect(card_rect, 14.0, 14.0)
        painter.fillPath(card_path, card_fill)
        pen = QPen(card_border, 1.75)
        pen.setStyle(Qt.PenStyle.DashLine)
        painter.setPen(pen)
        painter.drawPath(card_path)

        title_font = QFont("Segoe UI", 18, QFont.Weight.Bold)
        sub_font = QFont("Segoe UI", 11, QFont.Weight.DemiBold)
        title_h = QFontMetrics(title_font).height()
        sub_h = QFontMetrics(sub_font).height()

        if self._mode == "folder":
            icon_w, icon_h = 54.0, 42.0
        else:
            icon_w, icon_h = 44.0, 54.0

        bob_y = math.sin(self._anim_phase) * 4.5
        gap_icon_title = 18.0
        gap_title_sub = 6.0
        total_h = icon_h + gap_icon_title + title_h + gap_title_sub + sub_h
        top_y = card_rect.center().y() - total_h / 2.0
        cx = card_rect.center().x()

        painter.setPen(Qt.PenStyle.NoPen)
        if self._mode == "folder":
            ix = cx - icon_w / 2.0
            iy = top_y + bob_y
            folder = QPainterPath()
            r = 6.0
            tab_w = 21.0
            tab_h = 7.5
            folder.moveTo(ix + r, iy)
            folder.lineTo(ix + tab_w - 2.0, iy)
            folder.quadTo(ix + tab_w + 1.0, iy, ix + tab_w + 3.0, iy + 3.0)
            folder.lineTo(ix + tab_w + 5.5, iy + tab_h)
            folder.lineTo(ix + icon_w - r, iy + tab_h)
            folder.quadTo(ix + icon_w, iy + tab_h, ix + icon_w, iy + tab_h + r)
            folder.lineTo(ix + icon_w, iy + icon_h - r)
            folder.quadTo(ix + icon_w, iy + icon_h, ix + icon_w - r, iy + icon_h)
            folder.lineTo(ix + r, iy + icon_h)
            folder.quadTo(ix, iy + icon_h, ix, iy + icon_h - r)
            folder.lineTo(ix, iy + r)
            folder.quadTo(ix, iy, ix + r, iy)
            folder.closeSubpath()
            painter.fillPath(folder, accent)
        else:
            ix = cx - icon_w / 2.0
            iy = top_y + bob_y
            r = 6.0
            fold = 15.0

            doc = QPainterPath()
            doc.moveTo(ix + r, iy)
            doc.lineTo(ix + icon_w - fold, iy)
            doc.lineTo(ix + icon_w, iy + fold)
            doc.lineTo(ix + icon_w, iy + icon_h - r)
            doc.quadTo(ix + icon_w, iy + icon_h, ix + icon_w - r, iy + icon_h)
            doc.lineTo(ix + r, iy + icon_h)
            doc.quadTo(ix, iy + icon_h, ix, iy + icon_h - r)
            doc.lineTo(ix, iy + r)
            doc.quadTo(ix, iy, ix + r, iy)
            doc.closeSubpath()
            painter.fillPath(doc, accent)

            flap = QPainterPath()
            flap.moveTo(ix + icon_w - fold, iy)
            flap.lineTo(ix + icon_w - fold, iy + fold - 3.5)
            flap.quadTo(ix + icon_w - fold, iy + fold, ix + icon_w - fold + 3.5, iy + fold)
            flap.lineTo(ix + icon_w, iy + fold)
            flap.closeSubpath()
            painter.fillPath(flap, flap_color)

        title_rect = QRectF(
            card_rect.left() + 24.0,
            top_y + icon_h + gap_icon_title,
            card_rect.width() - 48.0,
            title_h,
        )
        painter.setFont(title_font)
        painter.setPen(accent)
        painter.drawText(title_rect, Qt.AlignmentFlag.AlignCenter, self._title)

        sub_rect = QRectF(
            card_rect.left() + 24.0,
            title_rect.bottom() + gap_title_sub,
            card_rect.width() - 48.0,
            sub_h,
        )
        painter.setFont(sub_font)
        painter.setPen(subtitle_color)
        painter.drawText(sub_rect, Qt.AlignmentFlag.AlignCenter, self._subtitle)


def _format_date_divider(ts_ms: int) -> str:
    if not ts_ms or ts_ms <= 0:
        return ""
    msg_date = datetime.fromtimestamp(ts_ms / 1000.0).date()
    today = datetime.now().date()
    if msg_date == today:
        return "Today"
    if msg_date == today - timedelta(days=1):
        return "Yesterday"
    return msg_date.strftime("%b %d, %Y")


class ConversationView(QWidget):
    """Displays conversation with one device, a saved Group, or All Devices broadcast channel."""

    send_files_requested = Signal(str, list)  # device_id (or ALL / group:<id>), list[str]
    send_text_requested = Signal(str, str)  # device_id (or group:<id>), body
    typing_state_changed = Signal(str, bool)  # device_id, is_typing
    call_requested = Signal(str, str)  # device_id, "audio" | "video" | "screen"
    profile_clicked = Signal(str)  # device_id (or ALL / group:<id>)
    voice_record_toggled = Signal(str)  # device_id (or group:<id>)
    edit_group_clicked = Signal(str)  # group_id
    toggle_info_clicked = Signal()
    back_clicked = Signal()
    window_size_toggled = Signal()
    pause_transfer = Signal(str)
    resume_transfer = Signal(str)
    cancel_transfer = Signal(str)
    retry_transfer = Signal(str)
    open_file = Signal(str)
    open_media_item = Signal(str, int)  # transfer_id, media_index
    open_folder = Signal(str)
    play_audio_clicked = Signal(str)
    seek_audio_requested = Signal(str, int)
    edit_message_requested = Signal(str, str, bool)  # msg_id, body, is_group
    delete_message_requested = Signal(str, bool)  # msg_id, is_group
    forward_message_requested = Signal(str)  # message body
    forward_transfer_requested = Signal(str)  # transfer_id
    delete_transfer_requested = Signal(str)  # transfer_id

    def __init__(self, parent=None) -> None:
        super().__init__(parent)
        self.setObjectName("ChatPane")
        self.setMinimumWidth(0)
        self.setAcceptDrops(True)
        self._device_id: str = ALL_DEVICES_ID
        self._compact_mode: bool = False
        self._is_dark: bool = True
        self._stick_to_bottom: bool = True
        self._current_online: bool = False
        self._bubbles: dict[str, TransferBubbleWidget] = {}
        self._msg_status_labels: dict[str, QLabel] = {}
        self._items_provider = None
        self._base_subtitle: str = ""
        self._last_typing_sent: float = 0.0
        self._local_typing_active: bool = False
        self._local_typing_idle = QTimer(self)
        self._local_typing_idle.setSingleShot(True)
        self._local_typing_idle.setInterval(3500)
        self._local_typing_idle.timeout.connect(self._on_local_typing_idle)
        self._peer_typing_clear = QTimer(self)
        self._peer_typing_clear.setSingleShot(True)
        self._peer_typing_clear.setInterval(5000)
        self._peer_typing_clear.timeout.connect(lambda: self.set_peer_typing(False))

        root = QVBoxLayout(self)
        root.setContentsMargins(0, 0, 0, 0)
        root.setSpacing(0)

        # Header bar
        header = QWidget()
        header.setObjectName("HeaderBar")
        header.setFixedHeight(64)
        hl = QHBoxLayout(header)
        hl.setContentsMargins(12, 8, 12, 8)
        hl.setSpacing(8)

        self._btn_back = QPushButton("")
        self._btn_back.setFixedSize(36, 36)
        self._btn_back.setIconSize(QSize(20, 20))
        self._btn_back.setToolTip("Back to devices")
        self._btn_back.setVisible(False)
        self._btn_back.clicked.connect(self.back_clicked.emit)
        hl.addWidget(self._btn_back)

        self._profile_btn = QWidget()
        self._profile_btn.setMinimumWidth(0)
        self._profile_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self._profile_btn.setToolTip("Click to view device profile & info")
        p_layout = QHBoxLayout(self._profile_btn)
        p_layout.setContentsMargins(4, 2, 8, 2)
        p_layout.setSpacing(10)

        self._avatar = QLabel()
        self._avatar.setFixedSize(40, 40)
        p_layout.addWidget(self._avatar)

        title_col = QVBoxLayout()
        title_col.setSpacing(1)
        self._title = QLabel("All Devices")
        self._title.setStyleSheet("font-size: 15px; font-weight: 700;")
        self._title.setSizePolicy(QSizePolicy.Policy.Ignored, QSizePolicy.Policy.Preferred)
        self._subtitle = QLabel("Send files to every online device simultaneously")
        self._subtitle.setObjectName("Muted")
        self._subtitle.setSizePolicy(QSizePolicy.Policy.Ignored, QSizePolicy.Policy.Preferred)
        title_col.addWidget(self._title)
        title_col.addWidget(self._subtitle)
        p_layout.addLayout(title_col, 1)

        hl.addWidget(self._profile_btn, 1)

        # Keep hidden action buttons for compatibility; all actions live in the ⋮ header menu
        self._btn_send_files = QPushButton("Send Files")
        self._btn_send_files.setObjectName("PrimaryButton")
        self._btn_send_files.clicked.connect(self._pick_files)
        self._btn_send_files.setVisible(False)

        self._btn_send_folder = QPushButton("Send Folder")
        self._btn_send_folder.clicked.connect(self._pick_folder)
        self._btn_send_folder.setVisible(False)

        self._btn_call_audio = QPushButton("Call")
        self._btn_call_video = QPushButton("Video")
        self._btn_call_screen = QPushButton("Screen")
        self._btn_call_audio.clicked.connect(lambda: self.call_requested.emit(self._device_id, "audio"))
        self._btn_call_video.clicked.connect(lambda: self.call_requested.emit(self._device_id, "video"))
        self._btn_call_screen.clicked.connect(lambda: self.call_requested.emit(self._device_id, "screen"))
        for b in (self._btn_call_audio, self._btn_call_video, self._btn_call_screen):
            b.setVisible(False)

        self._btn_edit_group = QPushButton("Edit Group")
        self._btn_edit_group.setVisible(False)
        self._btn_edit_group.clicked.connect(self._emit_edit_group)

        self._btn_search = QPushButton("Search")
        self._btn_search.setToolTip("Search messages & files")
        self._btn_search.clicked.connect(self._toggle_search_bar)
        self._btn_search.setVisible(False)

        self._btn_info = QPushButton("Info")
        self._btn_info.clicked.connect(self.toggle_info_clicked.emit)
        self._btn_info.setVisible(False)

        self._btn_size_mode = QPushButton("")
        self._btn_size_mode.setFixedSize(36, 36)
        self._btn_size_mode.setIconSize(QSize(19, 19))
        self._btn_size_mode.setStyleSheet("padding: 0; border-radius: 10px;")
        self._btn_size_mode.setToolTip("Switch to Phone Size (420×760)")
        self._btn_size_mode.clicked.connect(self.window_size_toggled.emit)
        hl.addWidget(self._btn_size_mode)

        self._btn_more = QPushButton("")
        self._btn_more.setFixedSize(36, 36)
        self._btn_more.setIconSize(QSize(19, 19))
        self._btn_more.setStyleSheet("padding: 0; border-radius: 10px;")
        self._btn_more.setToolTip("Actions: Send Files/Folder, Call, Video, Screen, Search, Info")
        self._btn_more.clicked.connect(self._show_header_menu)
        hl.addWidget(self._btn_more)
        root.addWidget(header)

        # Collapsible real-time in-chat search bar
        self._search_bar = QWidget()
        self._search_bar.setObjectName("HeaderBar")
        self._search_bar.setFixedHeight(44)
        sbl = QHBoxLayout(self._search_bar)
        sbl.setContentsMargins(16, 4, 16, 6)
        sbl.setSpacing(8)
        self._search_input = QLineEdit()
        self._search_input.setPlaceholderText("Search messages & files...")
        self._search_input.textChanged.connect(self.apply_search_filter)
        self._search_count_lbl = QLabel("")
        self._search_count_lbl.setObjectName("Muted")
        btn_close_search = QPushButton("Close")
        btn_close_search.clicked.connect(self._close_search_bar)
        sbl.addWidget(self._search_input, 1)
        sbl.addWidget(self._search_count_lbl)
        sbl.addWidget(btn_close_search)
        self._search_bar.setVisible(False)
        root.addWidget(self._search_bar)

        # Scrollable messages area
        self._scroll = QScrollArea()
        self._scroll.setMinimumWidth(0)
        self._scroll.setWidgetResizable(True)
        self._scroll.setAcceptDrops(True)
        self._scroll.viewport().setAcceptDrops(True)
        self._scroll.viewport().setStyleSheet("background: transparent;")
        self._msg_container = QWidget()
        self._msg_container.setStyleSheet("background: transparent;")
        self._msg_container.setAcceptDrops(True)
        self._msg_layout = QVBoxLayout(self._msg_container)
        self._msg_layout.setContentsMargins(18, 14, 18, 14)
        self._msg_layout.setSpacing(10)
        self._msg_layout.addStretch()
        self._scroll.setWidget(self._msg_container)
        sb = self._scroll.verticalScrollBar()
        sb.rangeChanged.connect(self._on_scroll_range_changed)
        sb.valueChanged.connect(self._on_scroll_value_changed)
        for w in (
            self._profile_btn,
            self._avatar,
            self._title,
            self._subtitle,
            self._scroll,
            self._scroll.viewport(),
            self._msg_container,
        ):
            w.installEventFilter(self)
        root.addWidget(self._scroll, 1)

        # Bottom composer bar
        composer = QWidget()
        composer.setObjectName("ComposerBar")
        composer.setFixedHeight(64)
        cl = QHBoxLayout(composer)
        cl.setContentsMargins(14, 10, 14, 10)
        cl.setSpacing(8)

        self._btn_attach = QPushButton("")
        self._btn_attach.setToolTip("Attach files")
        self._btn_attach.setFixedSize(38, 38)
        self._btn_attach.setIconSize(QSize(20, 20))
        self._btn_attach.setStyleSheet("padding: 0; border-radius: 19px;")
        self._btn_attach.clicked.connect(self._pick_files)
        cl.addWidget(self._btn_attach)

        self._input = QLineEdit()
        self._input.setMinimumWidth(60)
        self._input.setAcceptDrops(False)
        self._input.setPlaceholderText("Write a message to this device...")
        self._input.returnPressed.connect(self._send_text)
        self._input.textChanged.connect(self._on_input_text_changed)
        self._input.installEventFilter(self)
        cl.addWidget(self._input, 1)

        self._btn_paste = QPushButton("")
        self._btn_paste.setFixedSize(38, 38)
        self._btn_paste.setIconSize(QSize(19, 19))
        self._btn_paste.setStyleSheet("padding: 0; border-radius: 19px;")
        self._btn_paste.setToolTip("Paste text, screenshot, or files from clipboard")
        self._btn_paste.clicked.connect(self._on_paste_button_clicked)
        cl.addWidget(self._btn_paste)

        self._btn_voice = QPushButton("")
        self._btn_voice.setFixedSize(38, 38)
        self._btn_voice.setIconSize(QSize(19, 19))
        self._btn_voice.setStyleSheet("padding: 0; border-radius: 19px;")
        self._btn_voice.setToolTip("Record / Stop & Send Voice Note")
        self._btn_voice.clicked.connect(lambda: self.voice_record_toggled.emit(self._device_id))
        cl.addWidget(self._btn_voice)

        self._btn_send = QPushButton("")
        self._btn_send.setObjectName("PrimaryButton")
        self._btn_send.setFixedSize(40, 38)
        self._btn_send.setIconSize(QSize(19, 19))
        self._btn_send.setStyleSheet("padding: 0; border-radius: 19px;")
        self._btn_send.setToolTip("Send message")
        self._btn_send.clicked.connect(self._send_text)
        cl.addWidget(self._btn_send)
        root.addWidget(composer)

        # Floating circular jump-to-bottom button (shown when scrolled up)
        self._btn_jump_bottom = QPushButton("", self)
        self._btn_jump_bottom.setObjectName("PrimaryButton")
        self._btn_jump_bottom.setFixedSize(38, 38)
        self._btn_jump_bottom.setIconSize(QSize(20, 20))
        self._btn_jump_bottom.setStyleSheet("padding: 0; border-radius: 19px;")
        self._btn_jump_bottom.setToolTip("Jump to latest message")
        self._btn_jump_bottom.setVisible(False)
        self._btn_jump_bottom.clicked.connect(lambda: self._scroll_to_bottom(force=True))

        self._voice_recording = False
        self._refresh_icons()

        # Floating full-pane Telegram-style drag-and-drop overlay
        self._drop_overlay = _DropOverlayWidget(self)
        self._drop_overlay.hide()
        self._drag_leave_timer = QTimer(self)
        self._drag_leave_timer.setSingleShot(True)
        self._drag_leave_timer.setInterval(120)
        self._drag_leave_timer.timeout.connect(self._drop_overlay.stop_and_hide)

        self.set_all_devices_mode(0)

    def current_device_id(self) -> str:
        return self._device_id

    def _refresh_icons(self) -> None:
        fg = "#E2E8F0" if self._is_dark else "#334155"
        self._btn_back.setIcon(create_ui_icon("back", fg, 20))
        self._btn_more.setIcon(create_ui_icon("more", fg, 20))
        self._btn_size_mode.setIcon(create_ui_icon("desktop" if self._compact_mode else "phone", fg, 19))
        self._btn_attach.setIcon(create_ui_icon("attach", fg, 20))
        self._btn_paste.setIcon(create_ui_icon("paste", fg, 19))
        if self._voice_recording:
            self._btn_voice.setIcon(create_ui_icon("stop", "#FFFFFF", 18))
        else:
            self._btn_voice.setIcon(create_ui_icon("mic", fg, 19))
        self._btn_send.setIcon(create_ui_icon("send", "#FFFFFF", 19))
        self._btn_jump_bottom.setIcon(create_ui_icon("down", "#FFFFFF", 20))

    def set_voice_recording_state(self, recording: bool) -> None:
        self._voice_recording = recording
        self._btn_voice.setToolTip("Stop & Send Voice Note" if recording else "Record Voice Note")
        self._btn_voice.setObjectName("DangerButton" if recording else "")
        self._btn_voice.style().unpolish(self._btn_voice)
        self._btn_voice.style().polish(self._btn_voice)
        self._refresh_icons()

    def _toggle_search_bar(self) -> None:
        show = not self._search_bar.isVisible()
        self._search_bar.setVisible(show)
        if show:
            self._search_input.setFocus()
            self.apply_search_filter(self._search_input.text())
        else:
            self._search_input.clear()
            self.apply_search_filter("")

    def _close_search_bar(self) -> None:
        self._search_input.clear()
        self._search_bar.setVisible(False)
        self.apply_search_filter("")

    def apply_search_filter(self, query: str) -> None:
        q = (query or "").strip().lower()
        matches = 0
        total = 0
        for i in range(self._msg_layout.count() - 1):
            w = self._msg_layout.itemAt(i).widget()
            if w is None:
                continue
            is_divider = bool(w.property("is_date_divider"))
            if is_divider:
                w.setVisible(not q)
                continue
            search_text = str(w.property("search_text") or "")
            if not q:
                w.setVisible(True)
                total += 1
            else:
                hit = q in search_text
                w.setVisible(hit)
                if hit:
                    matches += 1
        if q:
            self._search_count_lbl.setText(f"{matches} match(es)")
        else:
            self._search_count_lbl.setText("")

    def set_compact_mode(self, compact: bool) -> None:
        self._compact_mode = compact
        self._btn_back.setVisible(compact)
        narrow_composer = compact or (0 < self.width() < 520)
        if narrow_composer:
            self._msg_layout.setContentsMargins(8, 10, 8, 10)
            bubble_max = max(240, min(380, self.width() - 44)) if self.width() > 0 else 320
            for b in self._bubbles.values():
                b.set_compact_width(bubble_max)
        else:
            self._msg_layout.setContentsMargins(18, 14, 18, 14)
            for b in self._bubbles.values():
                b.set_compact_width(380 if bool(b.property("mosaic")) else 460)
        self._sync_header_buttons()
        self._refresh_icons()

    def _sync_header_buttons(self) -> None:
        # All header actions (Send Files/Folder, Call, Video, Screen, Search, Info, Edit Group)
        # are consolidated inside the ⋮ menu button so the window can resize freely to narrow widths.
        for b in (
            self._btn_send_files,
            self._btn_send_folder,
            self._btn_search,
            self._btn_info,
            self._btn_edit_group,
            self._btn_call_audio,
            self._btn_call_video,
            self._btn_call_screen,
        ):
            b.setVisible(False)
        for b in (self._btn_call_audio, self._btn_call_video, self._btn_call_screen):
            b.setEnabled(self._current_online)

    def set_phone_size_active(self, is_phone: bool) -> None:
        fg = "#E2E8F0" if self._is_dark else "#334155"
        self._btn_size_mode.setIcon(create_ui_icon("desktop" if is_phone else "phone", fg, 19))
        self._btn_size_mode.setToolTip(
            "Switch to Full Size" if is_phone else "Switch to Phone Size (420×760)"
        )

    def _show_header_menu(self) -> None:
        menu = QMenu(self)
        act_search = menu.addAction("Close Search" if self._search_bar.isVisible() else "Search Chat")
        act_files = menu.addAction("Send Files...")
        act_folder = menu.addAction("Send Folder...")
        is_all = self._device_id == ALL_DEVICES_ID
        is_group = self._device_id.startswith(GROUP_ID_PREFIX)
        act_audio = act_video = act_screen = act_edit_grp = None
        if not is_all:
            menu.addSeparator()
            act_audio = menu.addAction("Voice Call")
            act_audio.setEnabled(self._current_online)
            act_video = menu.addAction("Video Call")
            act_video.setEnabled(self._current_online)
            act_screen = menu.addAction("Share Screen")
            act_screen.setEnabled(self._current_online)
        if is_group:
            act_edit_grp = menu.addAction("Edit Group")
        menu.addSeparator()
        act_size = menu.addAction("Switch to Full Size" if self._compact_mode else "Switch to Phone Size")
        act_info = menu.addAction("Device Info / Profile")
        chosen = menu.exec(self._btn_more.mapToGlobal(QPoint(0, self._btn_more.height())))
        if chosen is None:
            return
        if chosen == act_search:
            self._toggle_search_bar()
        elif chosen == act_files:
            self._pick_files()
        elif chosen == act_folder:
            self._pick_folder()
        elif chosen == act_audio:
            self.call_requested.emit(self._device_id, "audio")
        elif chosen == act_video:
            self.call_requested.emit(self._device_id, "video")
        elif chosen == act_screen:
            self.call_requested.emit(self._device_id, "screen")
        elif chosen == act_edit_grp:
            self._emit_edit_group()
        elif chosen == act_size:
            self.window_size_toggled.emit()
        elif chosen == act_info:
            self.toggle_info_clicked.emit()

    def set_all_devices_mode(self, online_count: int) -> None:
        self._close_search_bar()
        self._device_id = ALL_DEVICES_ID
        self._current_online = online_count > 0
        self._sync_header_buttons()
        self._avatar.setPixmap(create_device_avatar("All Devices", "desktop", 40, online=online_count > 0))
        self._title.setText("All Devices")
        self._subtitle.setText(f"{online_count} online device(s) • Broadcast files & folders")
        self._input.setEnabled(True)
        self._input.setPlaceholderText(
            f"Message all {online_count} online device(s)..."
            if online_count > 0
            else "Write a message (connect a device to broadcast)..."
        )
        self._btn_send.setEnabled(True)

    def set_group(self, group: DeviceGroup, members: list[Device]) -> None:
        self._close_search_bar()
        self._device_id = f"{GROUP_ID_PREFIX}{group.id}"
        online_cnt = sum(1 for m in members if m.connection_status == "online")
        self._current_online = online_cnt > 0
        self._sync_header_buttons()
        self._avatar.setPixmap(create_device_avatar(group.name, "desktop", 40, online=online_cnt > 0))
        self._title.setText(group.name)
        names = ", ".join(m.device_name for m in members[:4])
        extra = f" +{len(members) - 4}" if len(members) > 4 else ""
        self._base_subtitle = f"Group • {len(members)} members ({online_cnt} online) • {names}{extra}"
        self._subtitle.setStyleSheet("")
        self._subtitle.setText(self._base_subtitle)
        self._input.setEnabled(True)
        self._input.setPlaceholderText(
            f"Send message to {online_cnt} online member(s)..."
            if online_cnt > 0
            else f"Write a message to {group.name} (will try last known IP)..."
        )
        self._btn_send.setEnabled(True)

    def set_device(self, device: Device, avatar_path=None) -> None:
        if self._device_id != device.id:
            self._close_search_bar()
        self._device_id = device.id
        online = device.connection_status == "online"
        self._current_online = online
        self._sync_header_buttons()
        self._avatar.setPixmap(
            create_device_avatar(device.device_name, device.device_type, 40, online=online, avatar_path=avatar_path)
        )
        self._title.setText(device.device_name)
        status = "Online" if online else "Offline"
        self._base_subtitle = (
            f"{status} • {device.operating_system.capitalize()} {device.os_version} • {device.trust_status.capitalize()}"
        )
        if not self._peer_typing_clear.isActive():
            self._subtitle.setStyleSheet("")
            self._subtitle.setText(self._base_subtitle)
        self._input.setEnabled(True)
        self._input.setPlaceholderText(
            "Write a message..." if online else "Write a message (device offline — will try last IP)..."
        )
        self._btn_send.setEnabled(True)

    def set_peer_typing(self, is_typing: bool) -> None:
        if is_typing:
            typing_color = "#4EA4F6" if self._is_dark else "#0284C7"
            self._subtitle.setStyleSheet(f"color: {typing_color}; font-weight: 600;")
            self._subtitle.setText("typing...")
            self._peer_typing_clear.start()
        else:
            self._peer_typing_clear.stop()
            self._subtitle.setStyleSheet("")
            if self._base_subtitle:
                self._subtitle.setText(self._base_subtitle)

    def _on_input_text_changed(self, text: str) -> None:
        if self._device_id == ALL_DEVICES_ID or self._device_id.startswith(GROUP_ID_PREFIX):
            return
        import time as _time

        if text.strip():
            now = _time.monotonic()
            if not self._local_typing_active or (now - self._last_typing_sent) >= 2.5:
                self._local_typing_active = True
                self._last_typing_sent = now
                self.typing_state_changed.emit(self._device_id, True)
            self._local_typing_idle.start()
        elif self._local_typing_active:
            self._on_local_typing_idle()

    def _on_local_typing_idle(self) -> None:
        self._local_typing_idle.stop()
        if self._local_typing_active:
            self._local_typing_active = False
            if self._device_id != ALL_DEVICES_ID and not self._device_id.startswith(GROUP_ID_PREFIX):
                self.typing_state_changed.emit(self._device_id, False)

    def render_history(self, messages: list[Message], transfers_map: dict[str, Transfer]) -> None:
        self._bubbles.clear()
        self._msg_status_labels.clear()
        while self._msg_layout.count() > 1:
            item = self._msg_layout.takeAt(0)
            w = item.widget()
            if w is not None:
                w.deleteLater()

        if not messages and not transfers_map:
            hint = QLabel("No messages or transfers yet.\nSend files, a folder, or drag and drop them here.")
            hint.setObjectName("Muted")
            hint.setAlignment(Qt.AlignmentFlag.AlignCenter)
            hint.setStyleSheet("padding: 40px; font-size: 13px;")
            self._msg_layout.insertWidget(0, hint)
            return

        if messages:
            last_date = ""
            for msg in messages:
                d_label = _format_date_divider(msg.created_at)
                if d_label and d_label != last_date:
                    self._insert_date_divider(d_label)
                    last_date = d_label
                if msg.message_type == "transfer" and msg.transfer_id in transfers_map:
                    self._insert_transfer_bubble(transfers_map[msg.transfer_id])
                elif msg.message_type == "call":
                    self._insert_call_pill(msg)
                else:
                    self._insert_text_bubble(msg)
        else:
            last_date = ""
            for tr in sorted(transfers_map.values(), key=lambda t: t.created_at):
                d_label = _format_date_divider(tr.created_at)
                if d_label and d_label != last_date:
                    self._insert_date_divider(d_label)
                    last_date = d_label
                self._insert_transfer_bubble(tr)

        self._scroll_to_bottom(force=True)

    def render_group_history(
        self,
        group_messages: list[GroupMessage],
        transfers: list[Transfer],
        device_names: dict[str, str],
    ) -> None:
        self._bubbles.clear()
        self._msg_status_labels.clear()
        while self._msg_layout.count() > 1:
            item = self._msg_layout.takeAt(0)
            w = item.widget()
            if w is not None:
                w.deleteLater()

        timeline: list[tuple[int, str, object]] = []
        for gm in group_messages:
            timeline.append((gm.created_at, "text", gm))
        for tr in transfers:
            timeline.append((tr.created_at, "transfer", tr))
        timeline.sort(key=lambda x: x[0])

        if not timeline:
            hint = QLabel("Group ready!\nDrop files, folders, or type a message to send to everyone in this group.")
            hint.setObjectName("Muted")
            hint.setAlignment(Qt.AlignmentFlag.AlignCenter)
            hint.setStyleSheet("padding: 40px; font-size: 13px;")
            self._msg_layout.insertWidget(0, hint)
            return

        last_date = ""
        for ts_val, kind, obj in timeline:
            d_label = _format_date_divider(ts_val)
            if d_label and d_label != last_date:
                self._insert_date_divider(d_label)
                last_date = d_label
            if kind == "text" and isinstance(obj, GroupMessage):
                if obj.sent_count < 0:
                    fake_msg = Message(
                        id=obj.id,
                        conversation_id=f"group:{obj.group_id}",
                        device_id="",
                        direction="incoming",
                        message_type="text",
                        body=obj.body,
                        created_at=obj.created_at,
                    )
                    self._insert_text_bubble(fake_msg, is_group=True, raw_body=obj.body)
                else:
                    fake_msg = Message(
                        id=obj.id,
                        conversation_id=f"group:{obj.group_id}",
                        device_id="",
                        direction="outgoing",
                        message_type="text",
                        body=f"{obj.body}\n\n(Sent to {obj.sent_count} device(s))",
                        created_at=obj.created_at,
                    )
                    self._insert_text_bubble(fake_msg, is_group=True, raw_body=obj.body)
            elif kind == "transfer" and isinstance(obj, Transfer):
                if obj.direction == "incoming":
                    src_name = device_names.get(obj.source_device, obj.source_device[:8])
                    self._insert_transfer_bubble(obj, recipient_label=f"From: {src_name}")
                else:
                    dest_name = device_names.get(obj.destination_device, obj.destination_device[:8])
                    self._insert_transfer_bubble(obj, recipient_label=f"To: {dest_name}")
        self._scroll_to_bottom(force=True)

    def set_items_provider(self, provider) -> None:
        self._items_provider = provider

    def upsert_transfer_bubble(self, transfer: Transfer, recipient_label: str = "") -> None:
        items = self._items_provider(transfer.transfer_id) if self._items_provider is not None else None
        existing = self._bubbles.get(transfer.transfer_id)
        if existing is not None:
            existing.update_transfer(transfer, items=items)
            if self._stick_to_bottom:
                self._scroll_to_bottom(force=False)
            return
        self._insert_transfer_bubble(transfer, recipient_label=recipient_label)
        self._scroll_to_bottom(force=(transfer.direction == "outgoing"))

    def update_audio_playback(self, path: str, playing: bool, pos_ms: int, dur_ms: int) -> None:
        for bubble in self._bubbles.values():
            if bubble.local_path == path:
                bubble.set_audio_state(playing, pos_ms, dur_ms)

    def _emit_edit_group(self) -> None:
        if self._device_id.startswith(GROUP_ID_PREFIX):
            self.edit_group_clicked.emit(self._device_id[len(GROUP_ID_PREFIX):])

    @staticmethod
    def _format_outgoing_footer(ts: str, status: str) -> tuple[str, str, str]:
        if status == "pending":
            return (
                f"{ts}  🕒 Pending",
                "color: rgba(255, 255, 255, 0.72); font-size: 10px;",
                "Pending — will deliver when device comes online",
            )
        if status == "seen":
            return (
                f"{ts}  ✓✓ Seen",
                "color: #7DD3FC; font-size: 10px; font-weight: 700;",
                "Seen",
            )
        return (
            f"{ts}  ✓ Delivered",
            "color: rgba(255, 255, 255, 0.88); font-size: 10px;",
            "Delivered",
        )

    def update_message_status(self, message_id: str, status: str) -> None:
        lbl = self._msg_status_labels.get(message_id)
        if lbl is None:
            return
        ts = str(lbl.property("ts_str") or "")
        text, style, tip = self._format_outgoing_footer(ts, status)
        lbl.setText(text)
        lbl.setStyleSheet(style)
        lbl.setToolTip(tip)

    def append_text_message(self, msg: Message) -> None:
        if msg.id in self._msg_status_labels:
            self.update_message_status(msg.id, msg.status)
            return
        if msg.message_type == "call":
            self._insert_call_pill(msg)
        else:
            self._insert_text_bubble(msg)
        self._scroll_to_bottom(force=(msg.direction == "outgoing"))

    def _insert_date_divider(self, label: str) -> None:
        wrap = QWidget()
        wrap.setProperty("search_text", "")
        wrap.setProperty("is_date_divider", True)
        hl = QHBoxLayout(wrap)
        hl.setContentsMargins(0, 6, 0, 2)
        pill = QLabel(label)
        pill.setObjectName("DateDividerPill")
        hl.addStretch()
        hl.addWidget(pill)
        hl.addStretch()
        self._msg_layout.insertWidget(self._msg_layout.count() - 1, wrap)

    def _insert_call_pill(self, msg: Message) -> None:
        wrap = QWidget()
        wrap.setProperty("search_text", (msg.body or "").lower())
        hl = QHBoxLayout(wrap)
        hl.setContentsMargins(0, 0, 0, 0)
        pill = QFrame()
        pill.setObjectName("CallPill")
        pl = QHBoxLayout(pill)
        pl.setContentsMargins(12, 7, 12, 7)
        lbl = QLabel(f"●  {msg.body}")
        lbl.setObjectName("CallPillLabel")
        pl.addWidget(lbl)
        hl.addWidget(pill)
        hl.addStretch()
        self._msg_layout.insertWidget(self._msg_layout.count() - 1, wrap)

    def _insert_text_bubble(self, msg: Message, is_group: bool = False, raw_body: str | None = None) -> None:
        wrap = QWidget()
        wrap.setProperty("search_text", (raw_body if raw_body is not None else msg.body or "").lower())
        hl = QHBoxLayout(wrap)
        hl.setContentsMargins(0, 0, 0, 0)
        bubble = QFrame()
        bubble.setObjectName("BubbleOut" if msg.direction == "outgoing" else "BubbleIn")
        bubble.setMaximumWidth(460)
        bubble.setContextMenuPolicy(Qt.ContextMenuPolicy.CustomContextMenu)
        copy_edit_text = raw_body if raw_body is not None else msg.body

        def _show_msg_menu(pos: QPoint) -> None:
            menu = QMenu(bubble)
            act_copy = menu.addAction("Copy Text")
            act_forward = menu.addAction("Forward...")
            act_edit = menu.addAction("Edit Message...") if msg.direction == "outgoing" else None
            menu.addSeparator()
            act_del = menu.addAction("Delete Message")
            chosen = menu.exec(bubble.mapToGlobal(pos))
            if chosen == act_copy:
                QApplication.clipboard().setText(copy_edit_text)
            elif chosen == act_forward:
                self.forward_message_requested.emit(copy_edit_text)
            elif chosen is not None and chosen == act_edit:
                self.edit_message_requested.emit(msg.id, copy_edit_text, is_group)
            elif chosen == act_del:
                self.delete_message_requested.emit(msg.id, is_group)

        bubble.customContextMenuRequested.connect(_show_msg_menu)
        bl = QVBoxLayout(bubble)
        bl.setContentsMargins(12, 8, 12, 8)
        bl.setSpacing(3)
        body = QLabel(msg.body)
        body.setWordWrap(True)
        body.setTextInteractionFlags(Qt.TextInteractionFlag.TextSelectableByMouse)
        ts = datetime.fromtimestamp(msg.created_at / 1000.0).strftime("%H:%M") if msg.created_at else ""
        if msg.direction == "outgoing" and not is_group:
            footer_text, footer_style, footer_tip = self._format_outgoing_footer(ts, msg.status)
            t_lbl = QLabel(footer_text)
            t_lbl.setProperty("ts_str", ts)
            t_lbl.setStyleSheet(footer_style)
            t_lbl.setToolTip(footer_tip)
            self._msg_status_labels[msg.id] = t_lbl
        else:
            t_lbl = QLabel(ts)
            t_lbl.setObjectName("Muted")
        t_lbl.setAlignment(Qt.AlignmentFlag.AlignRight)
        bl.addWidget(body)
        bl.addWidget(t_lbl)
        if msg.direction == "outgoing":
            hl.addStretch()
            hl.addWidget(bubble)
        else:
            hl.addWidget(bubble)
            hl.addStretch()
        self._msg_layout.insertWidget(self._msg_layout.count() - 1, wrap)

    def _insert_transfer_bubble(self, transfer: Transfer, recipient_label: str = "") -> None:
        wrap = QWidget()
        wrap.setProperty("search_text", (transfer.file_name or "").lower())
        hl = QHBoxLayout(wrap)
        hl.setContentsMargins(0, 0, 0, 0)
        items = self._items_provider(transfer.transfer_id) if self._items_provider is not None else None
        bubble = TransferBubbleWidget(transfer, recipient_label=recipient_label, items=items)
        bubble.pause_clicked.connect(self.pause_transfer.emit)
        bubble.resume_clicked.connect(self.resume_transfer.emit)
        bubble.cancel_clicked.connect(self.cancel_transfer.emit)
        bubble.retry_clicked.connect(self.retry_transfer.emit)
        bubble.open_file_clicked.connect(self.open_file.emit)
        bubble.open_media_item_clicked.connect(self.open_media_item.emit)
        bubble.open_folder_clicked.connect(self.open_folder.emit)
        bubble.play_audio_clicked.connect(self.play_audio_clicked.emit)
        bubble.seek_audio_requested.connect(self.seek_audio_requested.emit)
        bubble.forward_clicked.connect(self.forward_transfer_requested.emit)
        bubble.delete_clicked.connect(self.delete_transfer_requested.emit)
        if self._compact_mode:
            bubble.set_compact_width(max(240, self.width() - 44))
        self._bubbles[transfer.transfer_id] = bubble
        if transfer.direction == "outgoing":
            hl.addStretch()
            hl.addWidget(bubble)
        else:
            hl.addWidget(bubble)
            hl.addStretch()
        self._msg_layout.insertWidget(self._msg_layout.count() - 1, wrap)

    def _on_scroll_range_changed(self, _min_val: int, max_val: int) -> None:
        if self._stick_to_bottom:
            self._scroll.verticalScrollBar().setValue(max_val)

    def _on_scroll_value_changed(self, value: int) -> None:
        sb = self._scroll.verticalScrollBar()
        at_bottom = (sb.maximum() - value) <= 80
        self._stick_to_bottom = at_bottom
        btn = getattr(self, "_btn_jump_bottom", None)
        if btn is not None:
            btn.setVisible((not at_bottom) and sb.maximum() > 0)

    def _scroll_to_bottom(self, force: bool = True) -> None:
        if force:
            self._stick_to_bottom = True
            btn = getattr(self, "_btn_jump_bottom", None)
            if btn is not None:
                btn.setVisible(False)
        if not self._stick_to_bottom:
            return
        sb = self._scroll.verticalScrollBar()
        sb.setValue(sb.maximum())
        QTimer.singleShot(
            0,
            lambda: self._scroll.verticalScrollBar().setValue(self._scroll.verticalScrollBar().maximum())
            if self._stick_to_bottom
            else None,
        )

    def _pick_files(self) -> None:
        paths, _ = QFileDialog.getOpenFileNames(self, "Select files to send")
        if paths:
            self.send_files_requested.emit(self._device_id, paths)

    def _pick_folder(self) -> None:
        folder = QFileDialog.getExistingDirectory(self, "Select folder to send")
        if folder:
            self.send_files_requested.emit(self._device_id, [folder])

    def _send_text(self) -> None:
        text = self._input.text().strip()
        if not text:
            return
        self._on_local_typing_idle()
        self._input.clear()
        self.send_text_requested.emit(self._device_id, text)

    @staticmethod
    def extract_drop_paths(mime_data) -> list[str]:
        """Extract deduplicated existing local file and folder paths from drag/drop MIME data."""
        if mime_data is None or not mime_data.hasUrls():
            return []
        paths: list[str] = []
        seen: set[str] = set()
        for url in mime_data.urls():
            if not url.isLocalFile():
                continue
            local = url.toLocalFile()
            if not local:
                continue
            p = Path(local)
            if not p.exists():
                continue
            norm = str(p)
            if norm not in seen:
                seen.add(norm)
                paths.append(norm)
        return paths

    def set_dark_mode(self, is_dark: bool) -> None:
        self._is_dark = is_dark
        self._drop_overlay.set_dark_mode(is_dark)
        self._refresh_icons()

    def resizeEvent(self, event) -> None:  # noqa: N802
        super().resizeEvent(event)
        btn = getattr(self, "_btn_jump_bottom", None)
        if btn is not None:
            btn.move(max(12, self.width() - 56), max(76, self.height() - 64 - 52))
            btn.raise_()
        overlay = getattr(self, "_drop_overlay", None)
        if overlay is not None:
            overlay.setGeometry(self.rect())
            overlay.raise_()

    def _describe_drop(self, mime_data) -> tuple[str, str, str]:
        paths = self.extract_drop_paths(mime_data)
        if paths:
            dirs = [p for p in paths if Path(p).is_dir()]
            files = [p for p in paths if not Path(p).is_dir()]
            if dirs and not files:
                mode = "folder"
                title = "Drop folder here" if len(dirs) == 1 else "Drop folders here"
            elif dirs and files:
                mode = "file"
                title = "Drop files & folders here"
            elif len(files) == 1:
                mode = "file"
                title = "Drop file here"
            else:
                mode = "file"
                title = "Drop files here"
        else:
            mode = "file"
            title = "Drop files here"

        target_name = self._title.text().strip()
        if self._device_id == ALL_DEVICES_ID or not target_name:
            subtitle = "to send them without compression"
        else:
            subtitle = f"to send to {target_name} without compression"
        return title, subtitle, mode

    def set_drop_banner_visible(self, visible: bool, mime_data=None) -> None:
        if visible:
            self._drag_leave_timer.stop()
            title, subtitle, mode = self._describe_drop(mime_data)
            self._drop_overlay.set_content(title, subtitle, mode=mode)
            self._drop_overlay.setGeometry(self.rect())
            self._drop_overlay.start_show_animation()
        else:
            self._drag_leave_timer.stop()
            self._drop_overlay.stop_and_hide()

    def schedule_drop_hide(self) -> None:
        self._drag_leave_timer.start()

    def _handle_drag_enter(self, event: QDragEnterEvent) -> bool:
        if event.mimeData() is not None and event.mimeData().hasUrls():
            event.acceptProposedAction()
            self.set_drop_banner_visible(True, event.mimeData())
            return True
        return False

    def _handle_drag_move(self, event: QDragMoveEvent) -> bool:
        if event.mimeData() is not None and event.mimeData().hasUrls():
            event.acceptProposedAction()
            self.set_drop_banner_visible(True, event.mimeData())
            return True
        return False

    def _try_paste_media(self) -> bool:
        clipboard = QApplication.clipboard()
        md = clipboard.mimeData()
        paths = self.extract_drop_paths(md)
        if paths:
            self.send_files_requested.emit(self._device_id, paths)
            return True
        if md is not None and md.hasImage():
            img = clipboard.image()
            if img.isNull():
                pm = clipboard.pixmap()
                img = pm.toImage() if not pm.isNull() else QImage()
            if not img.isNull():
                clip_dir = Path(tempfile.gettempdir()) / "koy_share_clipboard"
                clip_dir.mkdir(parents=True, exist_ok=True)
                try:
                    existing = sorted(clip_dir.glob("*.png"), key=lambda f: f.stat().st_mtime)
                    for old in existing[:-40]:
                        old.unlink(missing_ok=True)
                except Exception:
                    pass
                out_path = clip_dir / f"image_{datetime.now().strftime('%Y%m%d_%H%M%S_%f')[:19]}.png"
                if img.save(str(out_path), "PNG"):
                    self.send_files_requested.emit(self._device_id, [str(out_path)])
                    return True
        return False

    def _on_paste_button_clicked(self) -> None:
        if self._try_paste_media():
            return
        clip_text = (QApplication.clipboard().text() or "").strip()
        if clip_text:
            existing = self._input.text()
            self._input.setText(f"{existing} {clip_text}".strip() if existing else clip_text)
            self._input.setFocus()

    def keyPressEvent(self, event) -> None:
        if event.matches(QKeySequence.StandardKey.Paste) and self._try_paste_media():
            event.accept()
            return
        super().keyPressEvent(event)

    def _handle_drag_leave(self, event) -> bool:
        self.schedule_drop_hide()
        return True

    def _handle_drop(self, event: QDropEvent) -> bool:
        self.set_drop_banner_visible(False)
        paths = self.extract_drop_paths(event.mimeData())
        if paths:
            event.acceptProposedAction()
            self.send_files_requested.emit(self._device_id, paths)
            return True
        return False

    def eventFilter(self, watched, event) -> bool:
        if watched is getattr(self, "_input", None):
            if event.type() == QEvent.Type.KeyPress and event.matches(QKeySequence.StandardKey.Paste):
                if self._try_paste_media():
                    return True
            return super().eventFilter(watched, event)
        if watched in (self._profile_btn, self._avatar, self._title, self._subtitle):
            if event.type() == QEvent.Type.MouseButtonRelease and event.button() == Qt.MouseButton.LeftButton:
                self.profile_clicked.emit(self._device_id)
                return True
            return super().eventFilter(watched, event)
        scroll = getattr(self, "_scroll", None)
        msg_container = getattr(self, "_msg_container", None)
        if scroll is not None and watched in (scroll, scroll.viewport(), msg_container):
            et = event.type()
            if et == QEvent.Type.DragEnter:
                return self._handle_drag_enter(event)
            if et == QEvent.Type.DragMove:
                return self._handle_drag_move(event)
            if et == QEvent.Type.DragLeave:
                return self._handle_drag_leave(event)
            if et == QEvent.Type.Drop:
                return self._handle_drop(event)
        return super().eventFilter(watched, event)

    def dragEnterEvent(self, event: QDragEnterEvent) -> None:
        if not self._handle_drag_enter(event):
            super().dragEnterEvent(event)

    def dragMoveEvent(self, event: QDragMoveEvent) -> None:
        if not self._handle_drag_move(event):
            super().dragMoveEvent(event)

    def dragLeaveEvent(self, event) -> None:
        self._handle_drag_leave(event)
        super().dragLeaveEvent(event)

    def dropEvent(self, event: QDropEvent) -> None:
        if not self._handle_drop(event):
            super().dropEvent(event)
