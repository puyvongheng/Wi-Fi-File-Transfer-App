"""Domain dataclasses matching KOY SHARE SQLite and Room schemas."""

from __future__ import annotations

import time
from dataclasses import dataclass, field


def now_ms() -> int:
    return int(time.time() * 1000)


@dataclass
class Device:
    id: str
    device_name: str
    device_type: str = "unknown"  # desktop | laptop | phone | tablet | unknown
    operating_system: str = "unknown"
    os_version: str = ""
    network_address: str = ""
    port: int = 47890
    quic_port: int = 0
    public_identity: str = ""  # 64-char SHA-256 fingerprint (or short preview from mDNS)
    last_seen: int = field(default_factory=now_ms)
    connection_status: str = "offline"  # online | offline | connecting
    trust_status: str = "unknown"  # unknown | trusted | blocked
    storage_free_bytes: int = 0
    storage_total_bytes: int = 0
    capabilities: str = ""
    active_transfer_status: str = ""
    discovery_source: str = ""  # mdns | udp | direct


@dataclass
class Conversation:
    id: str
    device_id: str
    last_activity: int = field(default_factory=now_ms)
    unread_count: int = 0


@dataclass
class Message:
    id: str
    conversation_id: str
    device_id: str
    direction: str  # outgoing | incoming | system
    message_type: str  # text | transfer
    body: str = ""
    transfer_id: str = ""
    status: str = "delivered"  # pending | delivered | seen | seen_pending
    created_at: int = field(default_factory=now_ms)


@dataclass
class Transfer:
    transfer_id: str
    file_name: str
    file_size: int
    transferred_bytes: int = 0
    progress: float = 0.0
    speed: float = 0.0  # bytes per second
    eta_seconds: float = 0.0
    direction: str = "outgoing"  # outgoing | incoming
    status: str = "queued"
    source_device: str = ""
    destination_device: str = ""
    group_id: str = ""
    is_folder: bool = False
    item_count: int = 1
    local_root_path: str = ""
    error_message: str = ""
    created_at: int = field(default_factory=now_ms)
    completed_at: int = 0
    id: int = 0


@dataclass
class TransferItem:
    transfer_id: str
    item_index: int
    relative_path: str
    file_size: int
    transferred_bytes: int = 0
    checksum: str = ""
    status: str = "pending"  # pending | transferring | completed | failed | cancelled
    local_path: str = ""
    mtime_ms: int = 0
    mime_type: str = "application/octet-stream"
    id: int = 0


@dataclass
class DeviceGroup:
    id: str
    name: str
    member_ids: list[str] = field(default_factory=list)
    created_at: int = field(default_factory=now_ms)
    updated_at: int = field(default_factory=now_ms)


@dataclass
class GroupMessage:
    id: str
    group_id: str
    body: str
    sent_count: int = 0
    created_at: int = field(default_factory=now_ms)
