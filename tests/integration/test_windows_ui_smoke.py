"""Headless Qt smoke test verifying MainWindow, themes, navigation, and device/transfer rendering."""

from __future__ import annotations

import os
from pathlib import Path

import pytest

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")


def test_windows_ui_headless_smoke(tmp_path: Path) -> None:
    from PySide6.QtWidgets import QApplication

    from windows.app.config import AppConfig
    from windows.app.controller import KoyShareController
    from windows.database.models import Device, Transfer, now_ms
    from windows.ui.main_window import MainWindow

    app = QApplication.instance() or QApplication([])
    cfg = AppConfig.load(tmp_path / "ui_data")
    cfg.download_dir = str(tmp_path / "ui_downloads")
    controller = KoyShareController(cfg, start_network=False)
    window = MainWindow(controller)

    try:
        # Insert a real DB device and transfer row to exercise rendering
        dev = Device(
            id="ui-dev-001",
            device_name="Pixel 9 Pro",
            device_type="phone",
            operating_system="android",
            os_version="15",
            network_address="192.168.1.42",
            port=47890,
            public_identity="e" * 64,
            last_seen=now_ms(),
            connection_status="online",
            trust_status="trusted",
            storage_free_bytes=64 * 1024**3,
            storage_total_bytes=128 * 1024**3,
        )
        controller.repo.upsert_device(dev, preserve_trust=False)
        tr = Transfer(
            transfer_id="ui-tr-001",
            file_name="project.zip",
            file_size=100 * 1024 * 1024,
            transferred_bytes=72 * 1024 * 1024,
            progress=72.0,
            speed=85 * 1024 * 1024,
            eta_seconds=0.35,
            direction="outgoing",
            status="transferring",
            source_device=cfg.device_id,
            destination_device=dev.id,
        )
        controller.repo.upsert_transfer(tr)

        window._refresh_devices()
        # Chat input must remain enabled and typeable in All Devices mode
        assert window.conversation_view._input.isEnabled() is True

        grp = controller.save_group("Design Team", [dev.id])
        window._refresh_groups()
        window._on_device_selected(f"group:{grp.id}")
        assert window.conversation_view.current_device_id() == f"group:{grp.id}"
        assert window.conversation_view._input.isEnabled() is True
        assert window.conversation_view._btn_more.isHidden() is False
        assert window.conversation_view._btn_call_audio.isHidden() is True
        assert window.conversation_view._btn_call_video.isHidden() is True
        assert window.conversation_view._btn_call_screen.isHidden() is True

        # Offline device mode: input must still remain enabled and accept typing
        offline_dev = Device(
            id="ui-dev-offline",
            device_name="Offline Phone",
            device_type="phone",
            operating_system="android",
            os_version="14",
            network_address="192.168.1.99",
            port=47890,
            public_identity="f" * 64,
            last_seen=now_ms() - 60000,
            connection_status="offline",
            trust_status="trusted",
        )
        controller.repo.upsert_device(offline_dev, preserve_trust=False)
        window._on_device_selected(offline_dev.id)
        assert window.conversation_view._input.isEnabled() is True

        # Offline group mode: input must still remain enabled
        offline_grp = controller.save_group("Offline Team", [offline_dev.id])
        window._refresh_groups()
        window._on_device_selected(f"group:{offline_grp.id}")
        assert window.conversation_view._input.isEnabled() is True

        window._on_device_selected(dev.id)
        assert window.conversation_view._input.isEnabled() is True
        from PySide6.QtCore import Qt
        from PySide6.QtGui import QKeyEvent

        for ch, key in (("h", Qt.Key.Key_H), ("i", Qt.Key.Key_I)):
            ev = QKeyEvent(QKeyEvent.Type.KeyPress, key, Qt.KeyboardModifier.NoModifier, ch)
            QApplication.sendEvent(window.conversation_view._input, ev)
        assert window.conversation_view._input.text() == "hi"
        window.conversation_view._input.clear()

        assert window.conversation_view._btn_more.isHidden() is False
        assert window.conversation_view._btn_call_audio.isHidden() is True
        assert window.conversation_view._btn_call_video.isHidden() is True
        assert window.conversation_view._btn_call_screen.isHidden() is True
        assert window.conversation_view._btn_call_audio.isEnabled() is True
        assert window.conversation_view._btn_call_video.isEnabled() is True
        assert window.conversation_view._btn_call_screen.isEnabled() is True
        # Window must smoothly resize down to 720x1080 split-screen and 420x760 phone size
        window.resize(720, 1080)
        window._update_responsive_layout()
        app.processEvents()
        assert window.width() <= 720
        assert window.minimumWidth() <= 420
        assert window._medium_mode is True
        window.resize(420, 760)
        window._update_responsive_layout()
        app.processEvents()
        assert window.width() <= 420
        assert window._compact_mode is True
        window.resize(1240, 780)
        window._update_responsive_layout()
        app.processEvents()
        window._on_transfer_updated(tr)

        # Verify outgoing message status transitions: pending -> delivered -> seen
        from windows.database.models import Message

        sample_msg = Message(
            id="ui-msg-status-1",
            conversation_id=f"conv:{dev.id}",
            device_id=dev.id,
            direction="outgoing",
            message_type="text",
            body="Offline test message",
            status="pending",
            created_at=now_ms(),
        )
        window.conversation_view.append_text_message(sample_msg)
        lbl = window.conversation_view._msg_status_labels["ui-msg-status-1"]
        assert "Pending" in lbl.text()
        window.conversation_view.update_message_status("ui-msg-status-1", "delivered")
        assert "Delivered" in lbl.text()
        window.conversation_view.update_message_status("ui-msg-status-1", "seen")
        assert "Seen" in lbl.text()

        # Verify smart auto-scroll stick-to-bottom + jump-to-bottom button
        cv = window.conversation_view
        assert cv._stick_to_bottom is True
        sb = cv._scroll.verticalScrollBar()
        sb.setRange(0, 500)
        cv._on_scroll_value_changed(100)
        assert cv._stick_to_bottom is False
        assert cv._btn_jump_bottom.isHidden() is False
        cv._scroll_to_bottom(force=True)
        assert cv._stick_to_bottom is True
        assert cv._btn_jump_bottom.isHidden() is True
        assert sb.value() == sb.maximum()
        sb.setRange(0, 720)
        assert sb.value() == 720

        # Verify DeviceInfoPanel last_seen & transfer_id metadata + DeviceProfileDialog
        from windows.ui.widgets.device_info_panel import DeviceProfileDialog

        assert "Online" in window.info_panel._seen_lbl.text()
        assert window.info_panel._shared_list.count() >= 1
        assert window.info_panel._shared_list.item(0).data(Qt.ItemDataRole.UserRole) == tr.transfer_id

        clicked_profiles: list[str] = []
        window.conversation_view.profile_clicked.disconnect(window._open_device_profile)
        window.conversation_view.profile_clicked.connect(clicked_profiles.append)
        window.conversation_view.profile_clicked.emit(dev.id)
        assert clicked_profiles == [dev.id]

        profile_dlg = DeviceProfileDialog(dev, [tr], parent=window)
        assert "Pixel 9 Pro" in profile_dlg.windowTitle()
        profile_dlg.close()

        # Exercise DeviceInfoPanel cover/bio/ping + SettingsView cover preview
        cover_img_path = tmp_path / "cover.png"
        from PySide6.QtGui import QColor, QImage

        cov_img = QImage(320, 120, QImage.Format.Format_ARGB32)
        cov_img.fill(QColor(37, 99, 235))
        assert cov_img.save(str(cover_img_path), "PNG")
        window.settings_view.set_cover_path(cover_img_path)
        assert window.settings_view._cover_preview.pixmap() is not None
        assert not window.settings_view._cover_preview.pixmap().isNull()
        window.info_panel.show_device(dev, [tr], cover_path=cover_img_path, bio="Designer • Wi-Fi 6")
        assert window.info_panel._bio_lbl.isHidden() is False
        assert "Designer" in window.info_panel._bio_lbl.text()
        assert window.info_panel._cover_banner.isHidden() is False
        window.info_panel.set_ping_result(dev.id, True, "Pong • 1.2 ms (direct)")
        assert "1.2 ms" in window.info_panel._ping_status_lbl.text()

        # Verify real Transfer Statistics dashboard card
        completed_tr = Transfer(
            transfer_id="ui-tr-done-1",
            file_name="archive.zip",
            file_size=10 * 1024 * 1024,
            transferred_bytes=10 * 1024 * 1024,
            progress=100.0,
            speed=50 * 1024 * 1024,
            eta_seconds=0.2,
            direction="outgoing",
            status="completed",
            source_device=cfg.device_id,
            destination_device=dev.id,
        )
        controller.repo.upsert_transfer(completed_tr)
        stats = controller.get_transfer_stats()
        assert stats["completed_count"] == 1
        assert stats["total_sent_bytes"] == 10 * 1024 * 1024
        assert stats["peak_speed_bps"] == 50 * 1024 * 1024
        window.settings_view.set_transfer_stats(stats)
        assert "1" in window.settings_view._stat_completed.text()
        assert "10.0 MB" in window.settings_view._stat_sent.text()
        assert "50.0 MB/s" in window.settings_view._stat_peak.text()

        # Verify real-time in-chat search filter and Paste button
        window.conversation_view.upsert_transfer_bubble(tr)
        window.conversation_view.apply_search_filter("project")
        assert "1 match" in window.conversation_view._search_count_lbl.text()
        window.conversation_view.apply_search_filter("nonexistent-xyz")
        assert "0 match" in window.conversation_view._search_count_lbl.text()
        window.conversation_view.apply_search_filter("")
        assert window.conversation_view._search_count_lbl.text() == ""

        window.conversation_view._input.clear()
        app.clipboard().setText("Hello from clipboard!")
        window.conversation_view._on_paste_button_clicked()
        assert window.conversation_view._input.text() == "Hello from clipboard!"
        window.conversation_view._input.clear()
        app.clipboard().clear()

        # Verify real-time history search, file-type filter, and chat date divider helper
        from windows.ui.widgets.conversation_view import _format_date_divider

        assert _format_date_divider(now_ms()) == "Today"
        window.history_view.set_transfers([tr, completed_tr])
        window.history_view._search.setText("archive")
        assert len(window.history_view._bubbles) == 1
        assert "ui-tr-done-1" in window.history_view._bubbles
        window.history_view._search.clear()
        window.history_view._type_filter.setCurrentText("Docs")
        assert len(window.history_view._bubbles) == 2
        window.history_view._type_filter.setCurrentText("Photos")
        assert len(window.history_view._bubbles) == 0
        window.history_view._type_filter.setCurrentText("All Types")

        # Verify disk recovery shows old files from download_dir even when DB is empty
        old_disk_file = Path(cfg.download_dir) / "old_backup_notes.txt"
        old_disk_file.parent.mkdir(parents=True, exist_ok=True)
        old_disk_file.write_text("recovered after reinstall", encoding="utf-8")
        window.history_view.set_download_dir(cfg.download_dir)
        window.history_view.set_transfers([])
        assert "disk:old_backup_notes.txt" in window.history_view._bubbles
        old_disk_file.unlink(missing_ok=True)

        # Verify responsive mobile-like compact layout & desktop restoration
        window.resize(420, 680)
        window._update_responsive_layout()
        assert window._compact_mode is True
        assert window.info_panel.isHidden() is True
        assert window.conversation_view._btn_back.isHidden() is False
        assert window.conversation_view._btn_more.isHidden() is False
        window._show_mobile_sidebar()
        assert window.sidebar.isHidden() is False
        assert window.stack.isHidden() is True
        window._on_device_selected(dev.id)
        assert window.sidebar.isHidden() is True
        assert window.stack.isHidden() is False
        window.resize(1240, 780)
        window._update_responsive_layout()
        assert window._compact_mode is False
        assert window.sidebar.isHidden() is False
        assert window.stack.isHidden() is False
        assert window.info_panel.isHidden() is False

        # Verify 1-click Phone Size <-> Full Size toggle from both Sidebar & Chat header
        window._toggle_phone_full_size()
        assert window._compact_mode is True
        assert window.width() <= 460
        assert not window.sidebar._btn_size_mode.icon().isNull()
        assert not window.conversation_view._btn_size_mode.icon().isNull()
        assert "Full Size" in window.sidebar._btn_size_mode.toolTip()
        window._toggle_phone_full_size()
        assert window._compact_mode is False
        assert window.width() >= 1020
        assert not window.sidebar._btn_size_mode.icon().isNull()
        assert not window.conversation_view._btn_size_mode.icon().isNull()
        assert "Phone Size" in window.sidebar._btn_size_mode.toolTip()

        # Exercise all pages & theme toggle
        window._on_nav_selected("history")
        window._on_nav_selected("notifications")
        window._on_nav_selected("settings")
        window._apply_theme("light")
        light_qss = window.styleSheet()
        for token in (
            "DateDividerPill",
            "CallPillLabel",
            'TransferCard[direction="outgoing"]',
            "WifiPill",
        ):
            assert token in light_qss
        window._apply_theme("dark")
        window._on_nav_selected("chat")
        app.processEvents()

        assert window.conversation_view.current_device_id() == dev.id
    finally:
        window.close()
        _ = app


def test_windows_drag_and_drop_file_and_folder(tmp_path: Path) -> None:
    from PySide6.QtCore import QMimeData, QPointF, Qt, QUrl
    from PySide6.QtGui import QDragEnterEvent, QDragMoveEvent, QDropEvent
    from PySide6.QtWidgets import QApplication

    from windows.app.config import AppConfig
    from windows.app.controller import KoyShareController
    from windows.ui.main_window import MainWindow

    app = QApplication.instance() or QApplication([])
    cfg = AppConfig.load(tmp_path / "dnd_data")
    cfg.download_dir = str(tmp_path / "dnd_downloads")
    controller = KoyShareController(cfg, start_network=False)
    window = MainWindow(controller)

    sample_file = tmp_path / "sample.txt"
    sample_file.write_text("hello ksp", encoding="utf-8")
    sample_dir = tmp_path / "my_folder"
    sample_dir.mkdir()
    (sample_dir / "nested.txt").write_text("inside folder", encoding="utf-8")

    emitted: list[tuple[str, list[str]]] = []
    window.conversation_view.send_files_requested.connect(
        lambda dev_id, paths: emitted.append((dev_id, paths))
    )

    def _make_mime() -> QMimeData:
        md = QMimeData()
        md.setUrls([QUrl.fromLocalFile(str(sample_file)), QUrl.fromLocalFile(str(sample_dir))])
        return md

    try:
        overlay = window.conversation_view._drop_overlay
        assert overlay.testAttribute(Qt.WidgetAttribute.WA_TransparentForMouseEvents) is True
        assert overlay.isHidden() is True

        for target in (window.conversation_view, window.conversation_view._scroll.viewport()):
            md = _make_mime()
            pos = QPointF(20.0, 20.0)

            enter_ev = QDragEnterEvent(
                pos,
                Qt.DropAction.CopyAction,
                md,
                Qt.MouseButton.LeftButton,
                Qt.KeyboardModifier.NoModifier,
            )
            QApplication.sendEvent(target, enter_ev)
            assert enter_ev.isAccepted(), f"DragEnter not accepted on {target}"
            assert overlay.isHidden() is False
            assert "Drop files & folders here" in overlay._title

            move_ev = QDragMoveEvent(
                pos,
                Qt.DropAction.CopyAction,
                md,
                Qt.MouseButton.LeftButton,
                Qt.KeyboardModifier.NoModifier,
            )
            QApplication.sendEvent(target, move_ev)
            assert move_ev.isAccepted(), f"DragMove not accepted on {target}"

            drop_ev = QDropEvent(
                pos,
                Qt.DropAction.CopyAction,
                md,
                Qt.MouseButton.LeftButton,
                Qt.KeyboardModifier.NoModifier,
            )
            QApplication.sendEvent(target, drop_ev)
            assert drop_ev.isAccepted(), f"Drop not accepted on {target}"
            assert overlay.isHidden() is True

        # Verify folder-only drag switches overlay mode and title
        folder_md = QMimeData()
        folder_md.setUrls([QUrl.fromLocalFile(str(sample_dir))])
        f_pos = QPointF(20.0, 20.0)
        f_enter = QDragEnterEvent(
            f_pos,
            Qt.DropAction.CopyAction,
            folder_md,
            Qt.MouseButton.LeftButton,
            Qt.KeyboardModifier.NoModifier,
        )
        QApplication.sendEvent(window.conversation_view, f_enter)
        assert f_enter.isAccepted()
        assert overlay.isHidden() is False
        assert overlay._mode == "folder"
        assert overlay._title == "Drop folder here"
        f_drop = QDropEvent(
            f_pos,
            Qt.DropAction.CopyAction,
            folder_md,
            Qt.MouseButton.LeftButton,
            Qt.KeyboardModifier.NoModifier,
        )
        QApplication.sendEvent(window.conversation_view, f_drop)
        assert f_drop.isAccepted()
        assert overlay.isHidden() is True

        assert len(emitted) == 3
        for _, paths in emitted[:2]:
            assert str(sample_file) in paths
            assert str(sample_dir) in paths
        assert emitted[2][1] == [str(sample_dir)]
        assert window.conversation_view._input.acceptDrops() is False

        # Verify Ctrl+V file/folder paste in chat input works
        from PySide6.QtGui import QKeyEvent

        clip_md = _make_mime()
        app.clipboard().setMimeData(clip_md)
        paste_ev = QKeyEvent(
            QKeyEvent.Type.KeyPress,
            Qt.Key.Key_V,
            Qt.KeyboardModifier.ControlModifier,
        )
        QApplication.sendEvent(window.conversation_view._input, paste_ev)
        assert len(emitted) == 4
        assert str(sample_file) in emitted[3][1]
        assert str(sample_dir) in emitted[3][1]

        # Verify Ctrl+V raw QImage paste saves PNG and emits send_files_requested
        from PySide6.QtGui import QColor, QImage

        img = QImage(32, 32, QImage.Format.Format_ARGB32)
        img.fill(QColor(51, 144, 236))
        app.clipboard().setImage(img)
        paste_img_ev = QKeyEvent(
            QKeyEvent.Type.KeyPress,
            Qt.Key.Key_V,
            Qt.KeyboardModifier.ControlModifier,
        )
        QApplication.sendEvent(window.conversation_view._input, paste_img_ev)
        assert len(emitted) == 5
        pasted_path = Path(emitted[4][1][0])
        assert pasted_path.is_file() and pasted_path.suffix.lower() == ".png"
        pasted_path.unlink(missing_ok=True)
        app.clipboard().clear()

        # Verify win32_drop helper handles non-drop input safely
        from windows.ui import win32_drop

        assert isinstance(win32_drop.is_windows_elevated(), bool)
        assert win32_drop.parse_wm_dropfiles_message(None) is None
    finally:
        window.close()
        _ = app


def test_windows_media_album_mosaic_and_video_lightbox(tmp_path: Path) -> None:
    from PySide6.QtCore import QPointF, Qt
    from PySide6.QtGui import QColor, QImage, QMouseEvent
    from PySide6.QtWidgets import QApplication

    from windows.database.models import Transfer, TransferItem
    from windows.ui.widgets.media_player_dialog import MediaLightboxDialog
    from windows.ui.widgets.transfer_bubble import TransferBubbleWidget

    app = QApplication.instance() or QApplication([])

    # Create 5 real PNG images (2 + 3 Telegram mosaic layout)
    items: list[TransferItem] = []
    img_paths: list[Path] = []
    for i in range(5):
        p = tmp_path / f"photo_{i}.png"
        img = QImage(160, 120, QImage.Format.Format_ARGB32)
        img.fill(QColor(40 * i + 20, 120, 220))
        assert img.save(str(p), "PNG")
        img_paths.append(p)
        items.append(
            TransferItem(
                transfer_id="album-tr-5",
                item_index=i,
                relative_path=p.name,
                file_size=p.stat().st_size,
                transferred_bytes=p.stat().st_size,
                status="completed",
                local_path=str(p),
            )
        )

    tr_album = Transfer(
        transfer_id="album-tr-5",
        file_name="5 files",
        file_size=sum(it.file_size for it in items),
        transferred_bytes=sum(it.file_size for it in items),
        progress=100.0,
        direction="incoming",
        status="completed",
        source_device="peer-1",
        destination_device="me",
        is_folder=False,
        item_count=5,
        local_root_path=str(tmp_path),
    )

    clicked_media: list[tuple[str, int]] = []
    bubble = TransferBubbleWidget(tr_album, items=items)
    bubble.open_media_item_clicked.connect(lambda tid, idx: clicked_media.append((tid, idx)))
    try:
        assert len(bubble._tiles) == 5
        assert bubble.property("mosaic") is True
        assert bubble._root_layout.contentsMargins().isNull() is True
        assert bubble._mosaic_host.isHidden() is False
        assert bubble._header_widget.isHidden() is True
        assert bubble._compact_stats_lbl.isHidden() is True
        assert bubble._info_widget.isHidden() is True
        # Simulate clicking tile #2
        tile2 = bubble._tiles[2]
        ev = QMouseEvent(
            QMouseEvent.Type.MouseButtonRelease,
            QPointF(10.0, 10.0),
            QPointF(10.0, 10.0),
            Qt.MouseButton.LeftButton,
            Qt.MouseButton.LeftButton,
            Qt.KeyboardModifier.NoModifier,
        )
        QApplication.sendEvent(tile2, ev)
        assert clicked_media == [("album-tr-5", 2)]

        # Verify single video bubble renders video tile and lightbox opens safely offscreen
        vid_path = tmp_path / "clip.mp4"
        vid_path.write_bytes(b"\x00\x00\x00\x18ftypmp42\x00\x00\x00\x00mp42isom")
        tr_vid = Transfer(
            transfer_id="vid-tr-1",
            file_name="clip.mp4",
            file_size=vid_path.stat().st_size,
            transferred_bytes=vid_path.stat().st_size,
            progress=100.0,
            direction="incoming",
            status="completed",
            source_device="peer-1",
            destination_device="me",
            is_folder=False,
            item_count=1,
            local_root_path=str(vid_path),
        )
        vid_bubble = TransferBubbleWidget(tr_vid)
        assert len(vid_bubble._tiles) == 1
        assert vid_bubble._tiles[0]._is_video is True

        dlg = MediaLightboxDialog(img_paths + [vid_path], start_index=0)
        assert dlg._counter_lbl.text() == "1 / 6"
        dlg._step(5)
        assert dlg._counter_lbl.text() == "6 / 6"
        assert dlg._video_controls.isHidden() is False
        dlg.close()
        vid_bubble.close()

        # Verify APK icon extraction from real ZIP/APK archive
        import zipfile
        from windows.ui.media_preview import extract_apk_icon

        apk_path = tmp_path / "sample_app.apk"
        with zipfile.ZipFile(apk_path, "w") as zf:
            zf.write(img_paths[0], "res/mipmap-xxxhdpi-v4/ic_launcher.png")
        apk_pm = extract_apk_icon(apk_path, size=40)
        assert not apk_pm.isNull()
        assert apk_pm.width() == 40 and apk_pm.height() == 40

        # Verify pure-Python ID3v2.3 APIC MP3 album cover art extraction
        from windows.ui.media_preview import extract_audio_cover_art

        png_bytes = img_paths[0].read_bytes()
        apic_payload = b"\x00image/png\x00\x03cover\x00" + png_bytes
        frame_hdr = b"APIC" + len(apic_payload).to_bytes(4, "big") + b"\x00\x00"
        tag_body = frame_hdr + apic_payload
        n = len(tag_body)
        syncsafe = bytes([(n >> 21) & 0x7F, (n >> 14) & 0x7F, (n >> 7) & 0x7F, n & 0x7F])
        mp3_path = tmp_path / "song_with_cover.mp3"
        mp3_path.write_bytes(b"ID3\x03\x00\x00" + syncsafe + tag_body + b"\xff\xfb\x90\x00" * 4)
        cov_pm = extract_audio_cover_art(mp3_path, size=42)
        assert not cov_pm.isNull()
        assert cov_pm.width() == 42 and cov_pm.height() == 42
    finally:
        bubble.close()
        _ = app
