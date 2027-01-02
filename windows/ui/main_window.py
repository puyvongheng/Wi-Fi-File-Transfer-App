"""Main Telegram-inspired three-column window for KOY SHARE Windows Desktop."""

from __future__ import annotations

import os
import subprocess
import sys
import time
import uuid
from pathlib import Path

from PySide6.QtCore import Qt, QTimer
from PySide6.QtGui import QAction, QDragEnterEvent, QDragMoveEvent, QDropEvent, QIcon, QImage, QKeySequence, QPixmap
from PySide6.QtWidgets import (
    QApplication,
    QDialog,
    QFileDialog,
    QHBoxLayout,
    QInputDialog,
    QLabel,
    QMainWindow,
    QMenu,
    QMessageBox,
    QPushButton,
    QStackedWidget,
    QSystemTrayIcon,
    QVBoxLayout,
    QWidget,
)

from windows.app.controller import KoyShareController
from windows.call.media_io import InlineAudioPlayer, VoicePlayer, VoiceRecorder
from windows.database.models import Device, GroupMessage, Message, Transfer, now_ms
from windows.ui.icons import create_app_logo_pixmap
from windows.ui.theme import build_stylesheet, resolve_palette
from windows.ui.widgets.approval_dialog import ApprovalDialog
from windows.ui.widgets.call_dialog import ActiveCallWindow, IncomingCallDialog
from windows.ui.widgets.conversation_view import ConversationView
from windows.ui.widgets.device_info_panel import DeviceInfoPanel, DeviceProfileDialog
from windows.ui.widgets.folder_browser_dialog import TransferFolderBrowserDialog
from windows.ui.widgets.forward_dialog import ForwardDialog
from windows.ui.widgets.group_dialog import GroupEditorDialog
from windows.ui.widgets.media_player_dialog import MediaLightboxDialog
from windows.ui.widgets.multi_device_dialog import MultiDeviceSendDialog
from windows.ui.widgets.notification_drawer import NotificationCenterView
from windows.ui.widgets.settings_view import SettingsView
from windows.ui.widgets.sidebar import ALL_DEVICES_ID, GROUP_ID_PREFIX, SidebarWidget
from windows.ui.media_preview import AUDIO_EXTS, IMAGE_EXTS, VIDEO_EXTS, is_media_path
from windows.ui.widgets.transfer_bubble import format_bytes
from windows.ui.widgets.transfer_history_view import TransferHistoryView
from windows.ui.win32_drop import (
    install_win32_drop_support,
    is_left_mouse_down,
    is_our_window_foreground,
    is_point_over_window,
    is_windows_elevated,
    parse_wm_dropfiles_message,
)


class ImagePreviewDialog(QDialog):
    """In-app lightbox preview for received/sent images."""

    def __init__(self, image_path: Path, parent=None) -> None:
        super().__init__(parent)
        self.setWindowTitle(image_path.name)
        self.resize(860, 640)
        self.setStyleSheet("QDialog { background: #0B1016; } QLabel { color: #F5F5F5; }")

        layout = QVBoxLayout(self)
        layout.setContentsMargins(14, 12, 14, 12)
        img_lbl = QLabel()
        img_lbl.setAlignment(Qt.AlignmentFlag.AlignCenter)
        pm = QPixmap(str(image_path))
        if not pm.isNull():
            img_lbl.setPixmap(pm.scaled(820, 540, Qt.AspectRatioMode.KeepAspectRatio, Qt.TransformationMode.SmoothTransformation))
        else:
            img_lbl.setText("Preview unavailable")
        layout.addWidget(img_lbl, 1)

        btns = QHBoxLayout()
        btns.addWidget(QLabel(image_path.name))
        btns.addStretch()
        btn_copy = QPushButton("Copy Image")
        btn_copy.clicked.connect(
            lambda: QApplication.clipboard().setImage(QImage(str(image_path)))
            if not QImage(str(image_path)).isNull()
            else None
        )
        btn_ext = QPushButton("Open in Default App")
        btn_ext.clicked.connect(lambda: os.startfile(str(image_path)) if sys.platform == "win32" else subprocess.Popen(["xdg-open", str(image_path)]))
        btn_close = QPushButton("Close")
        btn_close.clicked.connect(self.accept)
        btns.addWidget(btn_copy)
        btns.addWidget(btn_ext)
        btns.addWidget(btn_close)
        layout.addLayout(btns)


class MainWindow(QMainWindow):
    """Three-column desktop layout: Sidebar | Conversation/Pages | Device Info Panel."""

    def __init__(self, controller: KoyShareController) -> None:
        super().__init__()
        self.controller = controller
        self.setWindowTitle("KOY SHARE")
        self.resize(1240, 780)
        self.setMinimumSize(360, 480)
        self.setAcceptDrops(True)
        self._compact_mode = False
        self._medium_mode = False
        self._mobile_showing_sidebar = False
        self._user_info_visible = True

        logo_pm = create_app_logo_pixmap(64)
        self.setWindowIcon(QIcon(logo_pm))

        central = QWidget()
        self.setCentralWidget(central)
        root = QHBoxLayout(central)
        root.setContentsMargins(0, 0, 0, 0)
        root.setSpacing(0)

        # Column 1: Left sidebar
        self._unread_groups: dict[str, int] = {}
        self.sidebar = SidebarWidget(
            controller.config.device_name,
            avatar_lookup=controller.avatars.get_peer_avatar_path,
            self_avatar_lookup=controller.avatars.get_self_avatar_path,
        )
        root.addWidget(self.sidebar)

        # Column 2: Stacked center views
        self.stack = QStackedWidget()
        self.stack.setMinimumWidth(0)
        self.conversation_view = ConversationView()
        self.history_view = TransferHistoryView()
        self.notification_view = NotificationCenterView()
        self.settings_view = SettingsView(
            controller.config,
            controller.identity.fingerprint,
            avatar_path=controller.avatars.get_self_avatar_path(),
            cover_path=controller.avatars.get_self_cover_path(),
        )
        for page in (self.conversation_view, self.history_view, self.notification_view, self.settings_view):
            page.setMinimumWidth(0)
        self._active_profile_dialog: DeviceProfileDialog | None = None

        self.stack.addWidget(self.conversation_view)  # 0
        self.stack.addWidget(self.history_view)  # 1
        self.stack.addWidget(self.notification_view)  # 2
        self.stack.addWidget(self.settings_view)  # 3
        root.addWidget(self.stack, 1)

        # Column 3: Right device info panel
        self.info_panel = DeviceInfoPanel()
        root.addWidget(self.info_panel)

        self._voice_recorder = VoiceRecorder(controller.config.data_path / "voice_notes", self)
        self._voice_player = VoicePlayer(self)
        self._audio_player = InlineAudioPlayer(self)
        self._audio_player.position_changed.connect(
            lambda p, pos, dur: self.conversation_view.update_audio_playback(p, True, pos, dur)
        )
        self._audio_player.playback_changed.connect(
            lambda p, playing: self.conversation_view.update_audio_playback(p, playing, 0, 0) if not playing else None
        )
        self._active_call_window: ActiveCallWindow | None = None
        self._active_call_meta: tuple[str, str, str, float] | None = None  # (peer_id, direction, mode, connected_at)
        self._win32_drop_initialized = False
        self._elevated_drag_mode = False
        self._external_drag_armed = False
        self._elevated_overlay_shown = False
        self._elevated_hover_timer = QTimer(self)
        self._elevated_hover_timer.setInterval(75)
        self._elevated_hover_timer.timeout.connect(self._poll_elevated_drag_hover)
        self._refresh_timer = QTimer(self)
        self._refresh_timer.setSingleShot(True)
        self._refresh_timer.setInterval(90)
        self._refresh_timer.timeout.connect(self._do_refresh_devices)

        for w in (self.sidebar, self.stack, self.info_panel):
            w.setAcceptDrops(True)
            w.installEventFilter(self)

        self._apply_theme(controller.config.theme)
        self.history_view.set_download_dir(controller.config.download_dir)
        self.settings_view.set_transfer_stats(self.controller.get_transfer_stats())
        self._setup_tray(logo_pm)
        self._wire_signals()
        self._refresh_devices()
        self._refresh_active_conversation()

    def _apply_theme(self, mode: str) -> None:
        palette = resolve_palette(mode)
        self.setStyleSheet(build_stylesheet(palette))
        is_dark = palette.name == "dark"
        self.conversation_view.set_dark_mode(is_dark)
        self.sidebar.set_dark_mode(is_dark)

    def _setup_tray(self, logo_pm) -> None:
        if not QSystemTrayIcon.isSystemTrayAvailable():
            return
        self.tray = QSystemTrayIcon(QIcon(logo_pm), self)
        self.tray.setToolTip("KOY SHARE — Local File Sharing")
        menu = QMenu(self)
        act_open = QAction("Open KOY SHARE", self)
        act_open.triggered.connect(self.showNormal)
        act_quit = QAction("Quit", self)
        act_quit.triggered.connect(self.close)
        menu.addAction(act_open)
        menu.addSeparator()
        menu.addAction(act_quit)
        self.tray.setContextMenu(menu)
        self.tray.activated.connect(
            lambda reason: self.showNormal() if reason == QSystemTrayIcon.ActivationReason.DoubleClick else None
        )
        self.tray.show()
        self.controller.notifications.attach_tray(self.tray)

    def _wire_signals(self) -> None:
        # Sidebar
        self.sidebar.device_selected.connect(self._on_device_selected)
        self.sidebar.nav_selected.connect(self._on_nav_selected)
        self.sidebar.refresh_clicked.connect(self.controller.runtime.scan_missing_devices)
        self.sidebar.scan_clicked.connect(self.controller.runtime.scan_missing_devices)
        self.sidebar.window_size_toggled.connect(self._toggle_phone_full_size)
        self.sidebar.multi_send_clicked.connect(self._open_multi_send_dialog)
        self.sidebar.connect_remote_clicked.connect(self._open_connect_remote_dialog)
        self.sidebar.new_group_clicked.connect(lambda: self._open_group_editor(None))
        self.sidebar.edit_group_requested.connect(self._open_group_editor)
        self.sidebar.delete_group_requested.connect(self._confirm_delete_group)
        self.sidebar.send_files_to_group_requested.connect(self._pick_and_send_to_group)
        self.sidebar.rename_device_requested.connect(self._rename_device)
        self.sidebar.view_profile_requested.connect(self._open_device_profile)
        self.sidebar.delete_devices_requested.connect(self._confirm_delete_devices)
        self.sidebar.trust_device_requested.connect(self.controller.set_trust)
        self.sidebar.clear_chat_requested.connect(self._confirm_clear_chat)
        self.sidebar.create_group_from_devices_requested.connect(
            lambda ids: self._open_group_editor(None, initial_member_ids=ids)
        )
        self.sidebar.send_files_to_devices_requested.connect(self._pick_and_send_to_devices)

        # Conversation
        self.conversation_view.send_files_requested.connect(self._on_send_files)
        self.conversation_view.send_text_requested.connect(self._on_send_text)
        self.conversation_view.typing_state_changed.connect(self.controller.send_typing)
        self.conversation_view.call_requested.connect(self._on_start_call)
        self.conversation_view.profile_clicked.connect(self._open_device_profile)
        self.conversation_view.voice_record_toggled.connect(self._on_voice_record_toggled)
        self.conversation_view.edit_group_clicked.connect(self._open_group_editor)
        self.conversation_view.toggle_info_clicked.connect(self._toggle_info_or_profile)
        self.conversation_view.back_clicked.connect(self._show_mobile_sidebar)
        self.conversation_view.window_size_toggled.connect(self._toggle_phone_full_size)
        self.conversation_view.pause_transfer.connect(self.controller.runtime.pause_transfer)
        self.conversation_view.resume_transfer.connect(self.controller.runtime.resume_transfer)
        self.conversation_view.cancel_transfer.connect(self.controller.runtime.cancel_transfer)
        self.conversation_view.retry_transfer.connect(self.controller.runtime.retry_transfer)
        self.conversation_view.set_items_provider(self.controller.list_transfer_items)
        self.conversation_view.open_file.connect(self._open_transfer_file)
        self.conversation_view.open_media_item.connect(self._open_transfer_media_item)
        self.conversation_view.open_folder.connect(self._open_transfer_folder)
        self.conversation_view.play_audio_clicked.connect(self._on_play_audio)
        self.conversation_view.seek_audio_requested.connect(self._on_seek_audio)
        self.conversation_view.edit_message_requested.connect(self._edit_message)
        self.conversation_view.delete_message_requested.connect(self._delete_message)
        self.conversation_view.forward_message_requested.connect(self._forward_message)
        self.conversation_view.forward_transfer_requested.connect(self._forward_transfer)
        self.conversation_view.delete_transfer_requested.connect(self._delete_transfer)

        # History
        self.history_view.clear_history_clicked.connect(self._on_clear_history)
        self.history_view.pause_transfer.connect(self.controller.runtime.pause_transfer)
        self.history_view.resume_transfer.connect(self.controller.runtime.resume_transfer)
        self.history_view.cancel_transfer.connect(self.controller.runtime.cancel_transfer)
        self.history_view.retry_transfer.connect(self.controller.runtime.retry_transfer)
        self.history_view.open_file.connect(self._open_transfer_file)
        self.history_view.open_folder.connect(self._open_transfer_folder)
        self.history_view.back_clicked.connect(self._show_mobile_sidebar)

        # Notifications
        self.notification_view.clear_clicked.connect(self._on_clear_notifications)
        self.notification_view.back_clicked.connect(self._show_mobile_sidebar)

        # Info panel
        self.info_panel.trust_changed.connect(self.controller.set_trust)
        self.info_panel.edit_group_clicked.connect(self._open_group_editor)
        self.info_panel.delete_group_clicked.connect(self._on_delete_group)
        self.info_panel.open_transfer_clicked.connect(self._open_transfer_file)
        self.info_panel.avatar_clicked.connect(self._on_info_avatar_clicked)
        self.info_panel.call_requested.connect(self._on_start_call)
        self.info_panel.ping_requested.connect(self.controller.ping_device)

        # Settings
        self.settings_view.save_requested.connect(self.controller.update_config)
        self.settings_view.clear_history_requested.connect(self._on_clear_history)
        self.settings_view.avatar_changed.connect(self._on_self_avatar_changed)
        self.settings_view.cover_changed.connect(self._on_self_cover_changed)
        self.settings_view.connect_remote_requested.connect(self.controller.connect_remote_peer)
        self.settings_view.remove_remote_requested.connect(self.controller.remove_remote_peer)
        self.settings_view.back_clicked.connect(self._show_mobile_sidebar)

        # Controller -> UI
        self.controller.devices_changed.connect(self._schedule_refresh_devices)
        self.controller.device_updated.connect(self._on_device_updated)
        self.controller.groups_changed.connect(self._refresh_groups)
        self.controller.message_received.connect(self._on_message_received)
        self.controller.message_updated.connect(self._on_message_updated)
        self.controller.peer_typing.connect(self._on_peer_typing)
        self.controller.message_deleted.connect(self._on_message_deleted)
        self.controller.group_message_received.connect(self._on_group_message_received)
        self.controller.transfer_updated.connect(self._on_transfer_updated)
        self.controller.notification_added.connect(self._on_notification_added)
        self.controller.approval_requested.connect(self._on_approval_requested)
        self.controller.incoming_call.connect(self._on_incoming_call)
        self.controller.call_connected.connect(self._on_call_connected)
        self.controller.call_audio_received.connect(self._on_call_audio)
        self.controller.call_video_received.connect(self._on_call_video)
        self.controller.call_state_changed.connect(self._on_call_state)
        self.controller.call_telemetry.connect(self._on_call_telemetry)
        self.controller.call_ended.connect(self._on_call_ended)
        self.controller.remote_peers_changed.connect(
            lambda: self.settings_view.set_remote_peers(self.controller.config.remote_peers)
        )
        self.controller.theme_changed.connect(self._apply_theme)
        self.controller.settings_saved.connect(lambda cfg: self.sidebar.set_local_name(cfg.device_name))
        self.controller.profile_changed.connect(self._on_profile_changed)
        self.controller.ping_result.connect(self._on_ping_result)
        self.controller.runtime.bridge.scan_status_changed.connect(self._on_scan_status_changed)

    def _on_scan_status_changed(self, scanning: bool, status_text: str) -> None:
        self.sidebar.set_scan_status(scanning, status_text)
        if not scanning:
            self._schedule_refresh_devices()

    def _show_mobile_sidebar(self) -> None:
        if self._compact_mode:
            self._mobile_showing_sidebar = True
            self._update_responsive_layout()

    def _toggle_info_or_profile(self) -> None:
        if self._compact_mode or self._medium_mode:
            cur = self.conversation_view.current_device_id()
            if cur and cur != ALL_DEVICES_ID and not cur.startswith(GROUP_ID_PREFIX):
                self._open_device_profile(cur)
            return
        self._user_info_visible = not self._user_info_visible
        self.info_panel.setVisible(self._user_info_visible)

    def _toggle_phone_full_size(self) -> None:
        if self._compact_mode or self.width() < 640:
            self.showMaximized()
            if self.width() < 1020:
                self.resize(1240, 780)
        else:
            if self.isMaximized():
                self.showNormal()
            target_h = 760
            scr = self.screen()
            if scr is not None:
                avail = scr.availableGeometry()
                target_h = min(760, max(560, avail.height() - 60))
                self.resize(420, target_h)
                self.move(max(avail.left(), avail.right() - 420 - 12), avail.top() + 24)
            else:
                self.resize(420, target_h)
        self._update_responsive_layout()

    def _update_responsive_layout(self) -> None:
        w = self.width()
        if w < 640:
            self._compact_mode = True
            self._medium_mode = False
            self.sidebar.set_compact_mode(True)
            self.conversation_view.set_compact_mode(True)
            self.history_view.set_compact_mode(True)
            self.notification_view.set_compact_mode(True)
            self.settings_view.set_compact_mode(True)
            self.info_panel.setVisible(False)
            self.sidebar.setVisible(self._mobile_showing_sidebar)
            self.stack.setVisible(not self._mobile_showing_sidebar)
        elif w < 1020:
            self._compact_mode = False
            self._medium_mode = True
            self._mobile_showing_sidebar = False
            self.sidebar.set_compact_mode(False)
            self.conversation_view.set_compact_mode(False)
            self.history_view.set_compact_mode(False)
            self.notification_view.set_compact_mode(False)
            self.settings_view.set_compact_mode(False)
            self.sidebar.setVisible(True)
            self.stack.setVisible(True)
            self.info_panel.setVisible(False)
        else:
            self._compact_mode = False
            self._medium_mode = False
            self._mobile_showing_sidebar = False
            self.sidebar.set_compact_mode(False)
            self.conversation_view.set_compact_mode(False)
            self.history_view.set_compact_mode(False)
            self.notification_view.set_compact_mode(False)
            self.settings_view.set_compact_mode(False)
            self.sidebar.setVisible(True)
            self.stack.setVisible(True)
            self.info_panel.setVisible(self.stack.currentIndex() == 0 and self._user_info_visible)
        self.sidebar.set_phone_size_active(self._compact_mode)
        self.conversation_view.set_phone_size_active(self._compact_mode)

    def resizeEvent(self, event) -> None:  # noqa: N802
        super().resizeEvent(event)
        self._update_responsive_layout()

    def _on_nav_selected(self, page: str) -> None:
        if page == "chat":
            self.stack.setCurrentIndex(0)
        elif page == "history":
            self.history_view.set_download_dir(self.controller.config.download_dir)
            self.history_view.set_transfers(self.controller.list_transfers())
            self.stack.setCurrentIndex(1)
        elif page == "notifications":
            self.controller.notifications.mark_all_read()
            self.sidebar.set_unread_notifications(0)
            self.notification_view.set_notifications(self.controller.notifications.items)
            self.stack.setCurrentIndex(2)
        elif page == "settings":
            self.settings_view.set_transfer_stats(self.controller.get_transfer_stats())
            self.stack.setCurrentIndex(3)
        if self._compact_mode:
            self._mobile_showing_sidebar = False
        self._update_responsive_layout()

    def _on_device_selected(self, device_id: str) -> None:
        self.stack.setCurrentIndex(0)
        if self._compact_mode:
            self._mobile_showing_sidebar = False
        self._update_responsive_layout()
        if device_id == ALL_DEVICES_ID:
            self.conversation_view.set_all_devices_mode(len(self.controller.list_online_devices()))
            all_transfers = self.controller.list_transfers()
            self.conversation_view.render_history([], {t.transfer_id: t for t in all_transfers if t.group_id})
            self.info_panel.show_device(None, all_transfers)
        elif device_id.startswith(GROUP_ID_PREFIX):
            gid = device_id[len(GROUP_ID_PREFIX):]
            self._unread_groups.pop(gid, None)
            group = self.controller.get_group(gid)
            if group is not None:
                members = self.controller.list_group_members(gid)
                g_msgs = self.controller.list_group_messages(gid)
                g_trs = self.controller.list_group_transfers(gid)
                names_map = {d.id: d.device_name for d in self.controller.list_devices()}
                self.conversation_view.set_group(group, members)
                self.conversation_view.render_group_history(g_msgs, g_trs, names_map)
                self.info_panel.show_group(group, members, g_trs)
            self._refresh_sidebar_summaries()
        else:
            self.controller.mark_chat_seen(device_id)
            dev = self.controller.get_device(device_id)
            if dev is not None:
                av = self.controller.avatars.get_peer_avatar_path(dev.id)
                self.conversation_view.set_device(dev, avatar_path=av)
                msgs = self.controller.list_messages(device_id)
                trs = self.controller.list_transfers(device_id=device_id)
                self.conversation_view.render_history(msgs, {t.transfer_id: t for t in trs})
                self.info_panel.show_device(
                    dev,
                    trs,
                    avatar_path=av,
                    cover_path=self.controller.avatars.get_peer_cover_path(dev.id),
                    bio=self.controller.avatars.get_peer_bio(dev.id),
                )
            self._refresh_sidebar_summaries()

    def _on_self_avatar_changed(self, image_path: str) -> None:
        if image_path:
            self.controller.update_self_avatar(image_path)
        else:
            self.controller.clear_self_avatar()

    def _on_self_cover_changed(self, image_path: str) -> None:
        if image_path:
            self.controller.update_self_cover(image_path)
        else:
            self.controller.clear_self_cover()

    def _on_profile_changed(self) -> None:
        self.settings_view.set_avatar_path(self.controller.avatars.get_self_avatar_path())
        self.settings_view.set_cover_path(self.controller.avatars.get_self_cover_path())
        self.sidebar.refresh_avatars()

    def _on_ping_result(self, device_id: str, ok: bool, message: str) -> None:
        self.info_panel.set_ping_result(device_id, ok, message)
        dlg = self._active_profile_dialog
        if dlg is not None and dlg._device.id == device_id:
            dlg.set_ping_result(ok, message)

    def _refresh_sidebar_summaries(self) -> None:
        self.sidebar.set_chat_summaries(
            self.controller.get_device_chat_summaries(),
            unread_groups=self._unread_groups,
        )

    def _schedule_refresh_devices(self) -> None:
        if not self._refresh_timer.isActive():
            self._refresh_timer.start()

    def _refresh_devices(self) -> None:
        self._refresh_timer.stop()
        self._do_refresh_devices()

    def _do_refresh_devices(self) -> None:
        devices = self.controller.list_devices()
        groups = self.controller.list_groups()
        summaries = self.controller.get_device_chat_summaries()
        self.sidebar.update_state(devices, groups, summaries, unread_groups=self._unread_groups)
        cur = self.conversation_view.current_device_id()
        if cur == ALL_DEVICES_ID:
            self.conversation_view.set_all_devices_mode(len(self.controller.list_online_devices()))
        elif cur.startswith(GROUP_ID_PREFIX):
            gid = cur[len(GROUP_ID_PREFIX):]
            group = self.controller.get_group(gid)
            if group is not None:
                members = self.controller.list_group_members(gid)
                self.conversation_view.set_group(group, members)

    def _refresh_groups(self) -> None:
        self.sidebar.set_groups(self.controller.list_groups())
        cur = self.conversation_view.current_device_id()
        if cur.startswith(GROUP_ID_PREFIX):
            gid = cur[len(GROUP_ID_PREFIX):]
            if self.controller.get_group(gid) is not None:
                self._on_device_selected(cur)
            else:
                self._on_device_selected(ALL_DEVICES_ID)

    def _refresh_active_conversation(self) -> None:
        self._on_device_selected(self.conversation_view.current_device_id())

    def _on_device_updated(self, dev: Device) -> None:
        if self.conversation_view.current_device_id() == dev.id:
            av = self.controller.avatars.get_peer_avatar_path(dev.id)
            self.conversation_view.set_device(dev, avatar_path=av)
            self.info_panel.show_device(
                dev,
                self.controller.list_transfers(device_id=dev.id),
                avatar_path=av,
                cover_path=self.controller.avatars.get_peer_cover_path(dev.id),
                bio=self.controller.avatars.get_peer_bio(dev.id),
            )

    def _on_message_received(self, msg: Message) -> None:
        if self.conversation_view.current_device_id() == msg.device_id and msg.message_type in ("text", "call"):
            self.conversation_view.append_text_message(msg)
            if msg.direction == "incoming" and msg.message_type == "text":
                self.controller.mark_chat_seen(msg.device_id)
        elif msg.direction == "incoming":
            self.controller.increment_unread(msg.device_id)
        self._schedule_refresh_devices()

    def _on_message_updated(self, msg: Message) -> None:
        if self.conversation_view.current_device_id() == msg.device_id:
            self.conversation_view.update_message_status(msg.id, msg.status)

    def _on_peer_typing(self, device_id: str, is_typing: bool) -> None:
        if self.conversation_view.current_device_id() == device_id:
            self.conversation_view.set_peer_typing(is_typing)

    def _on_message_deleted(self, device_id: str, message_id: str) -> None:
        if self.conversation_view.current_device_id() == device_id:
            self._refresh_active_conversation()
        self._refresh_sidebar_summaries()

    def _on_group_message_received(self, gmsg: GroupMessage) -> None:
        if self.conversation_view.current_device_id() == f"{GROUP_ID_PREFIX}{gmsg.group_id}":
            self._on_device_selected(f"{GROUP_ID_PREFIX}{gmsg.group_id}")
        elif gmsg.sent_count < 0:
            self._unread_groups[gmsg.group_id] = self._unread_groups.get(gmsg.group_id, 0) + 1
        self._refresh_sidebar_summaries()

    def _on_transfer_updated(self, tr: Transfer) -> None:
        if self.stack.currentIndex() == 1:
            self.history_view.update_transfer(tr)
        cur = self.conversation_view.current_device_id()
        if cur == ALL_DEVICES_ID:
            if tr.group_id:
                self.conversation_view.upsert_transfer_bubble(tr)
        elif cur.startswith(GROUP_ID_PREFIX):
            gid = cur[len(GROUP_ID_PREFIX):]
            if tr.group_id == gid:
                if tr.direction == "incoming":
                    src_dev = self.controller.get_device(tr.source_device)
                    label = f"From: {src_dev.device_name}" if src_dev else ""
                else:
                    dest_dev = self.controller.get_device(tr.destination_device)
                    label = f"To: {dest_dev.device_name}" if dest_dev else ""
                self.conversation_view.upsert_transfer_bubble(tr, recipient_label=label)
        elif cur in (tr.source_device, tr.destination_device):
            self.conversation_view.upsert_transfer_bubble(tr)
            if tr.status == "completed":
                dev = self.controller.get_device(cur)
                if dev is not None:
                    self.info_panel.show_device(
                        dev,
                        self.controller.list_transfers(device_id=cur),
                        avatar_path=self.controller.avatars.get_peer_avatar_path(dev.id),
                        cover_path=self.controller.avatars.get_peer_cover_path(dev.id),
                        bio=self.controller.avatars.get_peer_bio(dev.id),
                    )
        elif tr.direction == "incoming" and tr.status == "completed":
            self.controller.increment_unread(tr.source_device)
            self._schedule_refresh_devices()

    def _on_notification_added(self, note) -> None:
        self.sidebar.set_unread_notifications(self.controller.notifications.unread_count())
        if self.stack.currentIndex() == 2:
            self.notification_view.set_notifications(self.controller.notifications.items)

    def _on_approval_requested(self, req_id: str, offer: dict, sender: Device) -> None:
        dlg = ApprovalDialog(offer, sender, self)
        dlg.exec()
        self.controller.runtime.resolve_approval(
            req_id,
            accepted=dlg.accepted_flag,
            trust=dlg.trust_flag,
            block=dlg.block_flag,
        )

    def _on_send_files(self, device_id: str, paths: list[str]) -> None:
        if device_id == ALL_DEVICES_ID:
            self.controller.send_paths_to_all(paths)
        elif device_id.startswith(GROUP_ID_PREFIX):
            self.controller.send_paths_to_group(device_id[len(GROUP_ID_PREFIX):], paths)
        else:
            self.controller.send_paths_to_device(device_id, paths)

    def eventFilter(self, watched, event) -> bool:
        from PySide6.QtCore import QEvent

        et = event.type()
        if et == QEvent.Type.DragEnter:
            if event.mimeData() is not None and event.mimeData().hasUrls():
                event.acceptProposedAction()
                if self.stack.currentIndex() != 0:
                    self._on_nav_selected("chat")
                self.conversation_view.set_drop_banner_visible(True, event.mimeData())
                return True
        elif et == QEvent.Type.DragMove:
            if event.mimeData() is not None and event.mimeData().hasUrls():
                event.acceptProposedAction()
                self.conversation_view.set_drop_banner_visible(True, event.mimeData())
                return True
        elif et == QEvent.Type.DragLeave:
            self.conversation_view.schedule_drop_hide()
            return False
        elif et == QEvent.Type.Drop:
            self.conversation_view.set_drop_banner_visible(False)
            paths = ConversationView.extract_drop_paths(event.mimeData())
            if paths:
                event.acceptProposedAction()
                if self.stack.currentIndex() != 0:
                    self._on_nav_selected("chat")
                self._on_send_files(self.conversation_view.current_device_id(), paths)
                return True
        return super().eventFilter(watched, event)

    def dragEnterEvent(self, event: QDragEnterEvent) -> None:
        if event.mimeData() is not None and event.mimeData().hasUrls():
            event.acceptProposedAction()
            if self.stack.currentIndex() == 0:
                self.conversation_view.set_drop_banner_visible(True, event.mimeData())
            return
        super().dragEnterEvent(event)

    def dragMoveEvent(self, event: QDragMoveEvent) -> None:
        if event.mimeData() is not None and event.mimeData().hasUrls():
            event.acceptProposedAction()
            if self.stack.currentIndex() == 0:
                self.conversation_view.set_drop_banner_visible(True, event.mimeData())
            return
        super().dragMoveEvent(event)

    def showEvent(self, event) -> None:
        super().showEvent(event)
        if sys.platform == "win32" and not self._win32_drop_initialized:
            self._win32_drop_initialized = True
            hwnd = int(self.winId())
            self._elevated_drag_mode = install_win32_drop_support(hwnd)
            QTimer.singleShot(300, lambda: install_win32_drop_support(int(self.winId())))
            if self._elevated_drag_mode or is_windows_elevated():
                self._elevated_drag_mode = True
                self._elevated_hover_timer.start()

    def _poll_elevated_drag_hover(self) -> None:
        """Show the animated drop overlay while dragging from non-elevated Explorer over an elevated window."""
        if not self._elevated_drag_mode or not self.isVisible() or self.isMinimized():
            if self._elevated_overlay_shown:
                self._elevated_overlay_shown = False
                self.conversation_view.set_drop_banner_visible(False)
            return

        from PySide6.QtGui import QCursor

        if not is_left_mouse_down():
            self._external_drag_armed = False
            if self._elevated_overlay_shown:
                self._elevated_overlay_shown = False
                self.conversation_view.set_drop_banner_visible(False)
            return

        hwnd = int(self.winId())
        pos = QCursor.pos()
        over_us = is_point_over_window(hwnd, pos.x(), pos.y())

        # Arm only when the left-button drag started outside our window (e.g., Explorer / Desktop)
        if not self._external_drag_armed:
            if not is_our_window_foreground(hwnd) and not over_us:
                self._external_drag_armed = True
            return

        if over_us and self.stack.currentIndex() == 0:
            if not self._elevated_overlay_shown:
                self._elevated_overlay_shown = True
                self.conversation_view.set_drop_banner_visible(True)
        elif self._elevated_overlay_shown:
            self._elevated_overlay_shown = False
            self.conversation_view.set_drop_banner_visible(False)

    def keyPressEvent(self, event) -> None:
        if (
            self.stack.currentIndex() == 0
            and event.matches(QKeySequence.StandardKey.Paste)
            and self.conversation_view._try_paste_media()
        ):
            event.accept()
            return
        super().keyPressEvent(event)

    def nativeEvent(self, eventType, message):
        if sys.platform == "win32" and bytes(eventType) in (b"windows_generic_MSG", b"windows_dispatcher_MSG"):
            paths = parse_wm_dropfiles_message(message)
            if paths is not None:
                self.conversation_view.set_drop_banner_visible(False)
                if self.stack.currentIndex() != 0:
                    self._on_nav_selected("chat")
                if paths:
                    self._on_send_files(self.conversation_view.current_device_id(), paths)
                return True, 0
        return super().nativeEvent(eventType, message)

    def dragLeaveEvent(self, event) -> None:
        self.conversation_view.schedule_drop_hide()
        super().dragLeaveEvent(event)

    def dropEvent(self, event: QDropEvent) -> None:
        self.conversation_view.set_drop_banner_visible(False)
        paths = ConversationView.extract_drop_paths(event.mimeData())
        if paths:
            event.acceptProposedAction()
            if self.stack.currentIndex() != 0:
                self._on_nav_selected("chat")
            self._on_send_files(self.conversation_view.current_device_id(), paths)
            return
        super().dropEvent(event)

    def _on_send_text(self, device_id: str, text: str) -> None:
        if device_id == ALL_DEVICES_ID:
            self.controller.send_text_to_all(text)
        elif device_id.startswith(GROUP_ID_PREFIX):
            self.controller.send_text_to_group(device_id[len(GROUP_ID_PREFIX):], text)
        else:
            self.controller.send_text(device_id, text)

    def _open_group_editor(self, group_id: str | None, initial_member_ids: list[str] | None = None) -> None:
        existing = self.controller.get_group(group_id) if group_id else None
        dlg = GroupEditorDialog(
            self.controller.list_devices(),
            existing_group=existing,
            initial_member_ids=initial_member_ids,
            parent=self,
        )
        if dlg.exec() == GroupEditorDialog.DialogCode.Accepted:
            if dlg.delete_requested and existing is not None:
                self.controller.delete_group(existing.id)
                return
            grp = self.controller.save_group(
                dlg.group_name,
                dlg.selected_member_ids,
                group_id=existing.id if existing else None,
            )
            self.sidebar.exit_select_mode()
            self._on_device_selected(f"{GROUP_ID_PREFIX}{grp.id}")

    def _confirm_delete_group(self, group_id: str) -> None:
        grp = self.controller.get_group(group_id)
        if grp is None:
            return
        reply = QMessageBox.question(self, "Delete Group", f'Delete group "{grp.name}"?')
        if reply == QMessageBox.StandardButton.Yes:
            self.controller.delete_group(group_id)

    def _rename_device(self, device_id: str) -> None:
        dev = self.controller.get_device(device_id)
        if dev is None:
            return
        new_name, ok = QInputDialog.getText(self, "Edit Device Name", "Display name:", text=dev.device_name)
        if ok and new_name.strip():
            self.controller.rename_device(device_id, new_name.strip())

    def _confirm_delete_devices(self, device_ids: list[str]) -> None:
        if not device_ids:
            return
        msg = f"Delete {len(device_ids)} selected device(s) and their chat history?" if len(device_ids) > 1 else "Delete this device and its chat history?"
        reply = QMessageBox.question(self, "Delete Device", msg)
        if reply == QMessageBox.StandardButton.Yes:
            self.controller.delete_devices(device_ids)
            self.sidebar.exit_select_mode()
            if self.conversation_view.current_device_id() in device_ids:
                self._on_device_selected(ALL_DEVICES_ID)

    def _confirm_clear_chat(self, device_id: str) -> None:
        dev = self.controller.get_device(device_id)
        if dev is None:
            return
        reply = QMessageBox.question(self, "Clear Chat", f'Clear chat messages with "{dev.device_name}"?')
        if reply == QMessageBox.StandardButton.Yes:
            self.controller.clear_device_messages(device_id)
            if self.conversation_view.current_device_id() == device_id:
                self._on_device_selected(device_id)

    def _pick_and_send_to_group(self, group_id: str) -> None:
        paths, _ = QFileDialog.getOpenFileNames(self, "Select files to send to group")
        if paths:
            self.controller.send_paths_to_group(group_id, paths)

    def _pick_and_send_to_devices(self, device_ids: list[str]) -> None:
        paths, _ = QFileDialog.getOpenFileNames(self, "Select files to send to selected devices")
        if paths:
            self.controller.send_paths_to_selected(device_ids, paths)
            self.sidebar.exit_select_mode()

    def _edit_message(self, msg_id: str, current_body: str, is_group: bool) -> None:
        new_body, ok = QInputDialog.getText(self, "Edit Message", "Message:", text=current_body)
        if ok and new_body.strip():
            if is_group:
                self.controller.edit_group_message(msg_id, new_body.strip())
            else:
                self.controller.edit_message(msg_id, new_body.strip())
            self._refresh_active_conversation()

    def _delete_message(self, msg_id: str, is_group: bool) -> None:
        if is_group:
            self.controller.delete_group_message(msg_id)
            self._refresh_active_conversation()
            return
        cur_id = self.conversation_view.current_device_id()
        dev = self.controller.get_device(cur_id)
        peer_name = dev.device_name if dev is not None else "peer"
        box = QMessageBox(self)
        box.setWindowTitle("Delete Message")
        box.setText("How would you like to delete this message?")
        btn_me = box.addButton("Delete for me", QMessageBox.ButtonRole.AcceptRole)
        btn_both = box.addButton(f"Delete for me & {peer_name}", QMessageBox.ButtonRole.DestructiveRole)
        box.addButton(QMessageBox.StandardButton.Cancel)
        box.exec()
        clicked = box.clickedButton()
        if clicked == btn_me:
            self.controller.delete_message(msg_id)
            self._refresh_active_conversation()
        elif clicked == btn_both:
            self.controller.delete_message_for_everyone(cur_id, msg_id)
            self._refresh_active_conversation()

    def _forward_message(self, body: str) -> None:
        text = body.strip()
        if not text:
            return
        preview = text if len(text) <= 120 else text[:117] + "..."
        dlg = ForwardDialog(
            preview_title="Forward Message",
            preview_subtitle=preview,
            devices=self.controller.list_devices(),
            groups=self.controller.list_groups(),
            parent=self,
        )
        if dlg.exec() != QDialog.DialogCode.Accepted:
            return
        to_all, group_ids, device_ids = dlg.selected_targets()
        if to_all:
            self.controller.send_text_to_all(text)
        for gid in group_ids:
            self.controller.send_text_to_group(gid, text)
        for did in device_ids:
            self.controller.send_text(did, text)
        self._refresh_active_conversation()
        self._schedule_refresh_devices()

    def _forward_transfer(self, transfer_id: str) -> None:
        tr = self.controller.get_transfer(transfer_id)
        if tr is None:
            return
        items = self.controller.list_transfer_items(transfer_id)
        paths: list[str] = []
        root_p = Path(tr.local_root_path) if tr.local_root_path else None
        if tr.is_folder and root_p is not None and root_p.is_dir():
            paths = [str(root_p)]
        else:
            for it in items:
                if it.local_path and Path(it.local_path).exists():
                    paths.append(it.local_path)
            if not paths and root_p is not None and root_p.exists():
                paths = [str(root_p)]
        if not paths:
            QMessageBox.warning(
                self,
                "Forward File",
                f'Cannot forward "{tr.file_name}" because the local file was moved or deleted.',
            )
            return
        kind_label = "Folder" if tr.is_folder else ("Files" if tr.item_count > 1 else "File")
        dlg = ForwardDialog(
            preview_title=f"Forward {kind_label}: {tr.file_name}",
            preview_subtitle=f"{tr.item_count} item(s) • {format_bytes(tr.file_size)}",
            devices=self.controller.list_devices(),
            groups=self.controller.list_groups(),
            parent=self,
        )
        if dlg.exec() != QDialog.DialogCode.Accepted:
            return
        to_all, group_ids, device_ids = dlg.selected_targets()
        if to_all:
            self.controller.send_paths_to_all(paths)
        for gid in group_ids:
            self.controller.send_paths_to_group(gid, paths)
        for did in device_ids:
            self.controller.send_paths_to_device(did, paths)
        self._refresh_active_conversation()

    def _delete_transfer(self, transfer_id: str) -> None:
        self.controller.delete_transfer(transfer_id)
        self.history_view.set_transfers(self.controller.list_transfers())
        self._refresh_active_conversation()

    def _open_device_profile(self, device_id: str) -> None:
        if device_id == ALL_DEVICES_ID or device_id.startswith(GROUP_ID_PREFIX):
            self.info_panel.setVisible(True)
            return
        dev = self.controller.get_device(device_id)
        if dev is None:
            return
        self.info_panel.setVisible(True)
        trs = self.controller.list_transfers(device_id=device_id)
        av = self.controller.avatars.get_peer_avatar_path(dev.id)
        cov = self.controller.avatars.get_peer_cover_path(dev.id)
        bio = self.controller.avatars.get_peer_bio(dev.id)
        self.info_panel.show_device(dev, trs, avatar_path=av, cover_path=cov, bio=bio)
        dlg = DeviceProfileDialog(dev, trs, avatar_path=av, cover_path=cov, bio=bio, parent=self)
        dlg.call_requested.connect(self._on_start_call)
        dlg.trust_changed.connect(self.controller.set_trust)
        dlg.open_transfer_clicked.connect(self._open_transfer_file)
        dlg.ping_requested.connect(self.controller.ping_device)
        self._active_profile_dialog = dlg
        try:
            dlg.exec()
        finally:
            self._active_profile_dialog = None

    def _on_info_avatar_clicked(self, device_id: str) -> None:
        av = self.controller.avatars.get_peer_avatar_path(device_id)
        if av is not None and av.is_file():
            ImagePreviewDialog(av, self).exec()
        else:
            self._open_device_profile(device_id)

    def _on_delete_group(self, group_id: str) -> None:
        self.controller.delete_group(group_id)

    def _open_multi_send_dialog(self) -> None:
        dlg = MultiDeviceSendDialog(self.controller.list_devices(), self)
        if dlg.exec() == MultiDeviceSendDialog.DialogCode.Accepted:
            self.controller.send_paths_to_selected(dlg.selected_device_ids, dlg.selected_paths)

    def _open_connect_remote_dialog(self) -> None:
        from PySide6.QtWidgets import (
            QDialog,
            QDialogButtonBox,
            QFormLayout,
            QHBoxLayout,
            QLabel,
            QLineEdit,
            QPushButton,
            QSpinBox,
            QVBoxLayout,
        )
        from windows.discovery.interfaces import list_reachable_endpoints

        dlg = QDialog(self)
        dlg.setWindowTitle("Add Contact by IP")
        dlg.setMinimumWidth(420)
        v = QVBoxLayout(dlg)
        v.setSpacing(10)

        info = QLabel(
            "Enter the other device's Wi-Fi / LAN IP (e.g. 192.168.1.50 or 10.x.x.x) "
            "or Virtual VPN IP to connect and add it directly to your contacts."
        )
        info.setWordWrap(True)
        v.addWidget(info)

        eps = list_reachable_endpoints(self.controller.config.tcp_port)
        if eps:
            hdr = QLabel("This Computer's IP Address(es):")
            hdr.setStyleSheet("font-weight: 700;")
            v.addWidget(hdr)
            for lbl_txt, ep_val in eps[:4]:
                row = QHBoxLayout()
                row.addWidget(QLabel(f"{lbl_txt}:  {ep_val}"), 1)
                btn_cp = QPushButton("Copy")
                btn_cp.setFixedWidth(64)
                btn_cp.clicked.connect(lambda _=False, val=ep_val: QApplication.clipboard().setText(val))
                row.addWidget(btn_cp)
                v.addLayout(row)

        form = QFormLayout()
        host_edit = QLineEdit()
        host_edit.setPlaceholderText("e.g. 192.168.1.50 or 10.158.171.248")
        port_spin = QSpinBox()
        port_spin.setRange(1, 65535)
        port_spin.setValue(self.controller.config.tcp_port or 47890)
        form.addRow("Device IP:", host_edit)
        form.addRow("Port:", port_spin)
        v.addLayout(form)

        buttons = QDialogButtonBox(
            QDialogButtonBox.StandardButton.Ok | QDialogButtonBox.StandardButton.Cancel
        )
        buttons.button(QDialogButtonBox.StandardButton.Ok).setText("Connect & Add")
        buttons.accepted.connect(dlg.accept)
        buttons.rejected.connect(dlg.reject)
        v.addWidget(buttons)

        if dlg.exec() != QDialog.DialogCode.Accepted:
            return
        raw = host_edit.text().strip()
        if not raw:
            return
        port = int(port_spin.value())
        if ":" in raw and raw.count(":") == 1:
            h, p = raw.rsplit(":", 1)
            raw = h.strip()
            if p.isdigit():
                port = max(1, min(65535, int(p)))
        self.controller.connect_remote_peer(raw, port)

    def _on_clear_history(self) -> None:
        self.controller.clear_transfer_history()
        self.history_view.set_transfers(self.controller.list_transfers())
        self._refresh_active_conversation()

    def _on_clear_notifications(self) -> None:
        self.controller.notifications.clear()
        self.sidebar.set_unread_notifications(0)
        self.notification_view.set_notifications([])

    def _on_start_call(self, device_id: str, mode: str) -> None:
        if device_id == ALL_DEVICES_ID:
            return
        if device_id.startswith(GROUP_ID_PREFIX):
            gid = device_id[len(GROUP_ID_PREFIX):]
            online_members = [
                m for m in self.controller.list_group_members(gid)
                if m.connection_status == "online"
            ]
            if not online_members:
                QMessageBox.information(self, "Group Call", "No online members in this group right now.")
                return
            if len(online_members) == 1:
                target = online_members[0]
            else:
                names = [m.device_name for m in online_members]
                chosen, ok = QInputDialog.getItem(
                    self,
                    "Group Call",
                    "Choose online member to call:",
                    names,
                    0,
                    False,
                )
                if not ok:
                    return
                target = online_members[names.index(chosen)]
            self._active_call_meta = (target.id, "outgoing", mode, 0.0)
            self._open_call_window(target.device_name, mode)
            self.controller.start_call(target.id, mode)
            return
        dev = self.controller.get_device(device_id)
        if dev is None:
            return
        self._active_call_meta = (dev.id, "outgoing", mode, 0.0)
        self._open_call_window(dev.device_name, mode)
        self.controller.start_call(device_id, mode)

    def _on_incoming_call(self, call_id: str, sender: Device, mode: str) -> None:
        dlg = IncomingCallDialog(sender, mode, self)
        accepted = dlg.exec() == IncomingCallDialog.DialogCode.Accepted
        if accepted:
            self._active_call_meta = (sender.id, "incoming", mode, 0.0)
            self._open_call_window(sender.device_name, mode)
        self.controller.runtime.resolve_call_approval(call_id, accepted)

    def _open_call_window(self, peer_name: str, mode: str) -> None:
        if self._active_call_window is not None:
            self._active_call_window.stop_media()
            self._active_call_window.close()
        win = ActiveCallWindow(self.controller, peer_name, initial_mode=mode)
        self._active_call_window = win
        win.show()

    def _on_call_connected(self, call_id: str, peer: Device, mode: str) -> None:
        if self._active_call_meta is not None:
            pid, direction, cmode, _ = self._active_call_meta
            self._active_call_meta = (pid, direction, cmode, time.monotonic())
        if self._active_call_window is not None:
            self._active_call_window.on_connected()

    def _on_call_audio(self, call_id: str, pcm: bytes) -> None:
        if self._active_call_window is not None:
            self._active_call_window.on_remote_audio(pcm)

    def _on_call_video(self, call_id: str, src: int, w: int, h: int, jpeg: bytes) -> None:
        if self._active_call_window is not None:
            self._active_call_window.on_remote_video(src, w, h, jpeg)

    def _on_call_state(self, call_id: str, muted: bool, vsrc: str) -> None:
        if self._active_call_window is not None:
            self._active_call_window.on_remote_state(muted, vsrc)

    def _on_call_telemetry(self, call_id: str, tel, profile) -> None:
        if self._active_call_window is not None:
            self._active_call_window.on_telemetry(tel, profile)

    def _on_call_ended(self, call_id: str, reason: str) -> None:
        if self._active_call_meta is not None:
            pid, direction, cmode, started = self._active_call_meta
            self._active_call_meta = None
            if started > 0.0:
                dur = max(1, int(time.monotonic() - started))
                m, s = divmod(dur, 60)
                dur_text = f"{m}m {s}s" if m > 0 else f"{s}s"
                dir_lbl = "Incoming" if direction == "incoming" else "Outgoing"
                mode_lbl = {"video": "Video Call", "screen": "Screen Share"}.get(cmode, "Voice Call")
                conv = self.controller.repo.get_or_create_conversation(pid)
                msg = Message(
                    id=f"call:{uuid.uuid4()}",
                    conversation_id=conv.id,
                    device_id=pid,
                    direction=direction,
                    message_type="call",
                    body=f"{dir_lbl} {mode_lbl} • {dur_text}",
                    created_at=now_ms(),
                )
                self.controller.repo.add_message(msg)
                if self.conversation_view.current_device_id() == pid:
                    self.conversation_view.append_text_message(msg)

        if self._active_call_window is not None:
            win = self._active_call_window
            self._active_call_window = None
            win.stop_media()
            win.close()
        self.controller.notifications.push("Call ended", reason, level="info")

    def _on_voice_record_toggled(self, target_id: str) -> None:
        if self._voice_recorder.is_recording:
            wav_path = self._voice_recorder.stop_and_save()
            self.conversation_view.set_voice_recording_state(False)
            if wav_path is not None:
                self._on_send_files(target_id, [str(wav_path)])
        else:
            if self._voice_recorder.start():
                self.conversation_view.set_voice_recording_state(True)

    def _on_play_audio(self, transfer_id: str) -> None:
        tr = self.controller.get_transfer(transfer_id)
        if not tr or not tr.local_root_path:
            return
        target = Path(tr.local_root_path)
        if target.is_file():
            playing = self._audio_player.toggle_play(target)
            self.conversation_view.update_audio_playback(str(target), playing, 0, 0)

    def _on_seek_audio(self, transfer_id: str, pos_ms: int) -> None:
        tr = self.controller.get_transfer(transfer_id)
        if not tr or not tr.local_root_path:
            return
        self._audio_player.seek(Path(tr.local_root_path), pos_ms)

    def _open_transfer_media_item(self, transfer_id: str, media_index: int) -> None:
        tr = self.controller.get_transfer(transfer_id)
        if not tr:
            return
        media_paths: list[Path] = []
        items = self.controller.list_transfer_items(transfer_id)
        for it in items:
            if it.local_path:
                p = Path(it.local_path)
                if is_media_path(p) and p.is_file():
                    media_paths.append(p)
        if not media_paths and tr.local_root_path:
            rp = Path(tr.local_root_path)
            if rp.is_file() and is_media_path(rp):
                media_paths.append(rp)
            elif rp.is_dir():
                media_paths = [c for c in sorted(rp.rglob("*")) if c.is_file() and is_media_path(c)]
        if media_paths:
            MediaLightboxDialog(media_paths, start_index=media_index, parent=self).exec()
        else:
            self._open_transfer_file(transfer_id)

    def _open_transfer_file(self, transfer_id: str) -> None:
        if transfer_id.startswith("disk:"):
            target = self.controller.config.download_path / transfer_id[5:]
            if target.is_dir():
                if sys.platform == "win32":
                    os.startfile(str(target))
                elif sys.platform == "darwin":
                    subprocess.Popen(["open", str(target)])
                else:
                    subprocess.Popen(["xdg-open", str(target)])
                return
            if target.is_file():
                ext = target.suffix.lower()
                if ext in IMAGE_EXTS or ext in VIDEO_EXTS:
                    MediaLightboxDialog([target], 0, self).exec()
                    return
                if sys.platform == "win32":
                    os.startfile(str(target))
                elif sys.platform == "darwin":
                    subprocess.Popen(["open", str(target)])
                else:
                    subprocess.Popen(["xdg-open", str(target)])
            return
        tr = self.controller.get_transfer(transfer_id)
        if not tr:
            return
        if tr.is_folder or tr.item_count > 1:
            items = self.controller.list_transfer_items(transfer_id)
            dlg = TransferFolderBrowserDialog(
                transfer=tr,
                items=items,
                audio_player=self._audio_player,
                on_open_image=lambda img_p: MediaLightboxDialog([img_p], 0, self).exec(),
                on_open_video=lambda vid_p: MediaLightboxDialog([vid_p], 0, self).exec(),
                on_open_explorer=lambda folder_p: os.startfile(str(folder_p)) if sys.platform == "win32" else subprocess.Popen(["xdg-open", str(folder_p)]),
                parent=self,
            )
            dlg.exec()
            return
        if not tr.local_root_path:
            self._open_transfer_folder(transfer_id)
            return
        target = Path(tr.local_root_path)
        if target.is_file():
            ext = target.suffix.lower()
            if ext in AUDIO_EXTS:
                self._on_play_audio(transfer_id)
                return
            if ext in IMAGE_EXTS or ext in VIDEO_EXTS:
                MediaLightboxDialog([target], 0, self).exec()
                return
            if sys.platform == "win32":
                os.startfile(str(target))
            elif sys.platform == "darwin":
                subprocess.Popen(["open", str(target)])
            else:
                subprocess.Popen(["xdg-open", str(target)])
        else:
            self._open_transfer_folder(transfer_id)

    def _open_transfer_folder(self, transfer_id: str) -> None:
        if transfer_id.startswith("disk:"):
            target = self.controller.config.download_path / transfer_id[5:]
        else:
            tr = self.controller.get_transfer(transfer_id)
            target = Path(tr.local_root_path) if tr and tr.local_root_path else self.controller.config.download_path
        folder = target if target.is_dir() else target.parent
        if not folder.exists():
            folder = self.controller.config.download_path
            folder.mkdir(parents=True, exist_ok=True)
        if sys.platform == "win32":
            os.startfile(str(folder))
        elif sys.platform == "darwin":
            subprocess.Popen(["open", str(folder)])
        else:
            subprocess.Popen(["xdg-open", str(folder)])

    def closeEvent(self, event) -> None:
        self.controller.shutdown()
        super().closeEvent(event)
