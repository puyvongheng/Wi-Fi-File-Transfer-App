"""Central controller connecting AppConfig, DatabaseRepository, NotificationManager, and Runtime."""

from __future__ import annotations

import logging
import uuid

from PySide6.QtCore import QObject, Signal

from windows.app.avatar_store import AvatarStore
from windows.app.config import AppConfig, set_windows_autostart
from windows.app.runtime import AsyncNetworkRuntime, RuntimeBridge
from windows.database.models import Device, DeviceGroup, GroupMessage, Message, Transfer, TransferItem, now_ms
from windows.database.repository import DatabaseRepository
from windows.network.security import DeviceIdentity, load_or_create_identity
from windows.notifications.manager import AppNotification, NotificationManager

logger = logging.getLogger("koyshare.controller")


def format_bytes(num_bytes: int | float) -> str:
    val = float(max(0, num_bytes))
    for unit in ("B", "KB", "MB", "GB", "TB"):
        if val < 1024.0 or unit == "TB":
            return f"{int(val)} B" if unit == "B" else f"{val:.1f} {unit}"
        val /= 1024.0
    return "0 B"


def format_speed(bps: float) -> str:
    return f"{format_bytes(bps)}/s"


def format_eta(seconds: float) -> str:
    if seconds <= 0:
        return "--"
    s = int(seconds)
    if s < 60:
        return f"{s}s"
    m, rem = divmod(s, 60)
    if m < 60:
        return f"{m}m {rem}s"
    h, m = divmod(m, 60)
    return f"{h}h {m}m"


def format_duration(seconds: float) -> str:
    if seconds <= 0:
        return "0.1s"
    if seconds < 60.0:
        return f"{max(0.1, seconds):.1f}s"
    total = int(seconds)
    m, rem = divmod(total, 60)
    if m < 60:
        return f"{m}m {rem}s"
    h, m = divmod(m, 60)
    return f"{h}h {m}m"


class KoyShareController(QObject):
    """Owns app lifecycle and exposes clean signals/actions to the PySide6 UI."""

    devices_changed = Signal()
    device_updated = Signal(object)
    groups_changed = Signal()
    message_received = Signal(object)
    message_updated = Signal(object)
    peer_typing = Signal(str, bool)
    message_deleted = Signal(str, str)
    group_message_received = Signal(object)
    transfer_updated = Signal(object)
    notification_added = Signal(object)
    approval_requested = Signal(str, object, object)
    incoming_call = Signal(str, object, str)
    call_connected = Signal(str, object, str)
    call_audio_received = Signal(str, bytes)
    call_video_received = Signal(str, int, int, int, bytes)
    call_state_changed = Signal(str, bool, str)
    call_telemetry = Signal(str, object, object)
    call_ended = Signal(str, str)
    remote_peers_changed = Signal()
    theme_changed = Signal(str)
    settings_saved = Signal(object)
    profile_changed = Signal()
    ping_result = Signal(str, bool, str)  # device_id, ok, message

    def __init__(self, config: AppConfig, start_network: bool = True) -> None:
        super().__init__()
        self.config = config
        self.config.ensure_dirs()
        self.repo = DatabaseRepository(self.config.db_path)
        self.repo.mark_all_devices_offline()
        self.avatars = AvatarStore(self.config.data_path / "avatars")
        self.avatars.restore_self_profile_if_missing(self.config.download_path, self.config)

        self.identity: DeviceIdentity = load_or_create_identity(
            self.config.identity_dir, self.config.device_id, self.config.device_name
        )

        self.notifications = NotificationManager(
            enabled=self.config.notifications_enabled,
            notify_on_start=self.config.notify_on_start,
            notify_on_complete=self.config.notify_on_complete,
            notify_on_error=self.config.notify_on_error,
            on_added=self._on_notification_added,
        )

        self.bridge = RuntimeBridge()
        self.bridge.device_updated.connect(self._on_device_updated)
        self.bridge.message_received.connect(self.message_received.emit)
        self.bridge.message_updated.connect(self.message_updated.emit)
        self.bridge.peer_typing.connect(self.peer_typing.emit)
        self.bridge.message_deleted.connect(self.message_deleted.emit)
        self.bridge.group_message_received.connect(self.group_message_received.emit)
        self.bridge.groups_changed.connect(self.groups_changed.emit)
        self.bridge.transfer_updated.connect(self.transfer_updated.emit)
        self.bridge.transfer_started.connect(self._on_transfer_started)
        self.bridge.transfer_finished.connect(self._on_transfer_finished)
        self.bridge.approval_requested.connect(self.approval_requested.emit)
        self.bridge.incoming_call.connect(self.incoming_call.emit)
        self.bridge.call_connected.connect(self.call_connected.emit)
        self.bridge.call_audio_received.connect(self.call_audio_received.emit)
        self.bridge.call_video_received.connect(self.call_video_received.emit)
        self.bridge.call_state_changed.connect(self.call_state_changed.emit)
        self.bridge.call_telemetry.connect(self.call_telemetry.emit)
        self.bridge.call_ended.connect(self.call_ended.emit)
        self.bridge.remote_peer_connected.connect(self._on_remote_peer_connected)
        self.bridge.remote_peer_failed.connect(self._on_remote_peer_failed)
        self.bridge.ping_result.connect(self.ping_result.emit)
        self.bridge.runtime_error.connect(
            lambda msg: self.notifications.push("Network Error", msg, level="error", category="error")
        )

        self.runtime = AsyncNetworkRuntime(
            self.config, self.identity, self.repo, self.bridge, avatar_store=self.avatars
        )
        if start_network:
            self.runtime.start()

    def shutdown(self) -> None:
        self.runtime.stop()
        self.repo.mark_all_devices_offline()
        self.repo.close()

    def _on_notification_added(self, note: AppNotification) -> None:
        self.notification_added.emit(note)

    def _on_device_updated(self, device: Device) -> None:
        self.device_updated.emit(device)
        self.devices_changed.emit()

    def _on_transfer_started(self, transfer: Transfer) -> None:
        verb = "Sending" if transfer.direction == "outgoing" else "Receiving"
        self.notifications.push(
            f"{verb} started",
            f"{transfer.file_name} ({format_bytes(transfer.file_size)})",
            level="info",
            category="start",
        )

    def _on_transfer_finished(self, transfer: Transfer) -> None:
        if transfer.status == "completed":
            self.notifications.push(
                "Transfer complete",
                f"{transfer.file_name} ({format_bytes(transfer.file_size)})",
                level="success",
                category="complete",
            )
        elif transfer.status == "cancelled":
            self.notifications.push(
                "Transfer cancelled",
                transfer.file_name,
                level="warning",
                category="error",
            )
        elif transfer.status == "rejected":
            self.notifications.push(
                "Transfer declined",
                f"{transfer.file_name}: {transfer.error_message}",
                level="warning",
                category="error",
            )
        elif transfer.status == "failed":
            self.notifications.push(
                "Transfer failed",
                f"{transfer.file_name}: {transfer.error_message}",
                level="error",
                category="error",
            )

    # ── Queries ────────────────────────────────────────────────────────────────

    def list_devices(self) -> list[Device]:
        return self.repo.list_devices()

    def get_device_chat_summaries(self) -> dict[str, tuple[str, int, int]]:
        return self.repo.get_device_chat_summaries()

    def increment_unread(self, device_id: str) -> None:
        self.repo.increment_unread(device_id)

    def clear_unread(self, device_id: str) -> None:
        self.repo.clear_unread(device_id)

    def update_self_avatar(self, image_path: str) -> bool:
        from pathlib import Path

        try:
            self.avatars.save_self_avatar_from_file(Path(image_path))
            self.avatars.backup_self_profile(self.config.download_path, self.config.device_name, self.config.user_bio)
            self.profile_changed.emit()
            self.sync_profile_to_online_peers()
            return True
        except Exception as exc:
            logger.warning("Failed to save self avatar: %s", exc)
            self.notifications.push("Avatar Error", str(exc), level="error")
            return False

    def clear_self_avatar(self) -> None:
        self.avatars.clear_self_avatar()
        self.avatars.backup_self_profile(self.config.download_path, self.config.device_name, self.config.user_bio)
        self.profile_changed.emit()
        self.sync_profile_to_online_peers()

    def update_self_cover(self, image_path: str) -> bool:
        from pathlib import Path

        try:
            self.avatars.save_self_cover_from_file(Path(image_path))
            self.avatars.backup_self_profile(self.config.download_path, self.config.device_name, self.config.user_bio)
            self.profile_changed.emit()
            self.sync_profile_to_online_peers()
            return True
        except Exception as exc:
            logger.warning("Failed to save self cover: %s", exc)
            self.notifications.push("Cover Error", str(exc), level="error")
            return False

    def clear_self_cover(self) -> None:
        self.avatars.clear_self_cover()
        self.avatars.backup_self_profile(self.config.download_path, self.config.device_name, self.config.user_bio)
        self.profile_changed.emit()
        self.sync_profile_to_online_peers()

    def sync_profile_to_online_peers(self) -> None:
        online = self.list_online_devices()
        if online:
            self.runtime.sync_profile(online)

    def ping_device(self, device_id: str) -> None:
        dev = self.get_device(device_id)
        if dev is None:
            self.ping_result.emit(device_id, False, "Device not found")
            return
        if self.runtime._loop is None or self.runtime.transfers is None:
            self.ping_result.emit(device_id, False, "Network runtime not started")
            return
        self.runtime.ping_peer(dev)

    def list_online_devices(self) -> list[Device]:
        return [d for d in self.repo.list_devices() if d.connection_status == "online"]

    def get_transfer_stats(self) -> dict[str, int | float]:
        return self.repo.get_transfer_stats()

    def get_device(self, device_id: str) -> Device | None:
        return self.repo.get_device(device_id)

    def list_messages(self, device_id: str) -> list[Message]:
        return self.repo.list_messages(device_id)

    def list_transfers(self, device_id: str | None = None) -> list[Transfer]:
        return self.repo.list_transfers(device_id=device_id)

    def get_transfer(self, transfer_id: str) -> Transfer | None:
        return self.repo.get_transfer(transfer_id)

    def list_transfer_items(self, transfer_id: str) -> list[TransferItem]:
        return self.repo.list_transfer_items(transfer_id)

    # ── Groups ─────────────────────────────────────────────────────────────────

    def list_groups(self) -> list[DeviceGroup]:
        return self.repo.list_groups()

    def get_group(self, group_id: str) -> DeviceGroup | None:
        return self.repo.get_group(group_id)

    def save_group(
        self, name: str, member_ids: list[str], group_id: str | None = None
    ) -> DeviceGroup:
        clean_name = name.strip()
        if not clean_name:
            raise ValueError("Group name cannot be empty")
        ts = now_ms()
        existing = self.repo.get_group(group_id) if group_id else None
        group = DeviceGroup(
            id=existing.id if existing else str(uuid.uuid4()),
            name=clean_name,
            member_ids=list(dict.fromkeys(member_ids)),
            created_at=existing.created_at if existing else ts,
            updated_at=ts,
        )
        self.repo.create_or_update_group(group)
        self.groups_changed.emit()
        online_members = [
            d for d in self.list_group_members(group.id) if d.connection_status == "online"
        ]
        if online_members:
            self.runtime.sync_group(online_members, group, action="upsert")
        return group

    def delete_group(self, group_id: str) -> None:
        existing = self.repo.get_group(group_id)
        online_members = [
            d for d in self.list_group_members(group_id) if d.connection_status == "online"
        ]
        self.repo.delete_group(group_id)
        self.groups_changed.emit()
        if existing is not None and online_members:
            self.runtime.sync_group(online_members, existing, action="delete")

    def list_group_members(self, group_id: str) -> list[Device]:
        group = self.repo.get_group(group_id)
        if group is None:
            return []
        devices_by_id = {d.id: d for d in self.repo.list_devices()}
        return [devices_by_id[mid] for mid in group.member_ids if mid in devices_by_id]

    def list_group_messages(self, group_id: str) -> list[GroupMessage]:
        return self.repo.list_group_messages(group_id)

    def list_group_transfers(self, group_id: str) -> list[Transfer]:
        return self.repo.list_transfers_by_group(group_id)

    def send_paths_to_group(self, group_id: str, paths: list[str]) -> int:
        online_members = [
            d for d in self.list_group_members(group_id) if d.connection_status == "online"
        ]
        if not online_members:
            self.notifications.push(
                "No online members",
                "None of the devices in this group are currently online.",
                level="warning",
            )
            return 0
        self.runtime.send_to_multiple(online_members, paths, group_id=group_id)
        return len(online_members)

    def send_text_to_group(self, group_id: str, text: str) -> int:
        clean = text.strip()
        if not clean:
            return 0
        online_members = [
            d for d in self.list_group_members(group_id) if d.connection_status == "online"
        ]
        targets = online_members or [
            d for d in self.list_group_members(group_id) if d.network_address
        ]
        if not targets:
            self.notifications.push(
                "No online members",
                "None of the devices in this group are reachable right now.",
                level="warning",
            )
            return 0
        self.runtime.send_text_to_group(targets, clean, group_id)
        return len(targets)

    # ── Actions ────────────────────────────────────────────────────────────────

    def send_text_to_all(self, text: str) -> int:
        clean = text.strip()
        if not clean:
            return 0
        peers = self.list_online_devices()
        if not peers:
            self.notifications.push(
                "No online devices",
                "Connect another device running KOY SHARE to broadcast messages.",
                level="warning",
            )
            return 0
        for peer in peers:
            self.runtime.send_text(peer, clean)
        return len(peers)

    def send_paths_to_device(self, device_id: str, paths: list[str]) -> None:
        peer = self.repo.get_device(device_id)
        if peer is None:
            return
        self.runtime.send_paths(peer, paths)

    def send_paths_to_all(self, paths: list[str]) -> None:
        peers = self.list_online_devices()
        if peers:
            self.runtime.send_to_multiple(peers, paths)
        else:
            self.notifications.push(
                "No online devices",
                "Connect another device running KOY SHARE to the same local network first.",
                level="warning",
            )

    def send_paths_to_selected(self, device_ids: list[str], paths: list[str]) -> None:
        peers = [d for d in (self.repo.get_device(did) for did in device_ids) if d is not None]
        if peers:
            self.runtime.send_to_multiple(peers, paths)

    def send_text(self, device_id: str, text: str) -> None:
        clean = text.strip()
        if not clean:
            return
        peer = self.repo.get_device(device_id)
        if peer is None:
            return
        # Always dispatch so offline messages save immediately as 'pending' and auto-deliver later
        self.runtime.send_text(peer, clean)

    def mark_chat_seen(self, device_id: str) -> None:
        self.repo.clear_unread(device_id)
        peer = self.repo.get_device(device_id)
        if peer is not None:
            self.runtime.mark_chat_seen(peer)

    def send_typing(self, device_id: str, is_typing: bool) -> None:
        peer = self.repo.get_device(device_id)
        if peer is not None and peer.connection_status == "online":
            self.runtime.send_typing(peer, is_typing)

    def delete_message_for_everyone(self, device_id: str, message_id: str) -> None:
        self.repo.delete_message(message_id)
        peer = self.repo.get_device(device_id)
        if peer is not None:
            self.runtime.send_message_delete(peer, [message_id])

    def start_call(self, device_id: str, mode: str = "audio") -> None:
        peer = self.repo.get_device(device_id)
        if peer is not None:
            self.runtime.start_call(peer, mode)

    def set_call_quality(self, mode: str) -> None:
        self.runtime.set_call_quality(mode)

    def connect_remote_peer(self, host: str, port: int = 47890) -> None:
        clean = host.strip()
        if not clean:
            return
        try:
            clean_port = max(1, min(65535, int(port)))
        except ValueError:
            clean_port = 47890
        self.runtime.connect_remote_peer(clean, clean_port)

    def remove_remote_peer(self, host: str, port: int) -> None:
        self.config.remote_peers = [
            p
            for p in (self.config.remote_peers or [])
            if not (str(p.get("host")) == host and int(p.get("port") or 47890) == int(port))
        ]
        self.config.save()
        self.remote_peers_changed.emit()

    def _on_remote_peer_connected(self, dev: Device, rtt_ms: float) -> None:
        peers = list(self.config.remote_peers or [])
        if not any(
            str(p.get("host")) == dev.network_address and int(p.get("port") or 47890) == dev.port
            for p in peers
        ):
            peers.append({"host": dev.network_address, "port": dev.port, "name": dev.device_name})
            self.config.remote_peers = peers
            self.config.save()
        self.remote_peers_changed.emit()
        self.devices_changed.emit()
        self.notifications.push(
            "Online device connected",
            f"{dev.device_name} ({dev.network_address}:{dev.port}) • RTT {rtt_ms:.0f} ms",
            level="success",
        )

    def _on_remote_peer_failed(self, endpoint: str, error: str) -> None:
        self.notifications.push(
            "Remote connection failed",
            f"{endpoint}: {error}",
            level="error",
            category="error",
        )

    def set_trust(self, device_id: str, trust_status: str) -> None:
        self.repo.set_device_trust(device_id, trust_status)
        dev = self.repo.get_device(device_id)
        if dev is not None:
            self.device_updated.emit(dev)
            self.devices_changed.emit()

    def clear_transfer_history(self) -> None:
        self.repo.clear_transfer_history(keep_active=True)

    def rename_device(self, device_id: str, new_name: str) -> None:
        self.repo.rename_device(device_id, new_name)
        dev = self.repo.get_device(device_id)
        if dev is not None:
            self.device_updated.emit(dev)
        self.devices_changed.emit()

    def delete_devices(self, device_ids: list[str]) -> None:
        self.repo.delete_devices(device_ids)
        self.devices_changed.emit()
        self.groups_changed.emit()

    def clear_device_messages(self, device_id: str) -> None:
        self.repo.clear_device_messages(device_id)

    def edit_message(self, message_id: str, new_body: str) -> None:
        self.repo.update_message_body(message_id, new_body)

    def delete_message(self, message_id: str) -> None:
        self.repo.delete_message(message_id)

    def edit_group_message(self, message_id: str, new_body: str) -> None:
        self.repo.update_group_message_body(message_id, new_body)

    def delete_group_message(self, message_id: str) -> None:
        self.repo.delete_group_message(message_id)

    def delete_transfer(self, transfer_id: str) -> None:
        self.repo.delete_transfer(transfer_id)

    def update_config(self, new_config: AppConfig) -> None:
        old_theme = self.config.theme
        old_autostart = self.config.auto_start
        self.config = new_config
        self.config.save()

        self.notifications.enabled = new_config.notifications_enabled
        self.notifications.notify_on_start = new_config.notify_on_start
        self.notifications.notify_on_complete = new_config.notify_on_complete
        self.notifications.notify_on_error = new_config.notify_on_error

        if new_config.auto_start != old_autostart:
            set_windows_autostart(new_config.auto_start)
        if new_config.theme != old_theme:
            self.theme_changed.emit(new_config.theme)

        self.runtime.apply_settings(new_config)
        self.avatars.backup_self_profile(new_config.download_path, new_config.device_name, new_config.user_bio)
        self.profile_changed.emit()
        self.sync_profile_to_online_peers()
        self.settings_saved.emit(new_config)
