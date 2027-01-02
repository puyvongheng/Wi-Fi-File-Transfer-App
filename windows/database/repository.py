"""Thread-safe SQLite repository for devices, conversations, messages, and transfers."""

from __future__ import annotations

import json
import sqlite3
import threading
from pathlib import Path

from windows.database.models import (
    Conversation,
    Device,
    DeviceGroup,
    GroupMessage,
    Message,
    Transfer,
    TransferItem,
    now_ms,
)
from windows.database.schema import apply_migrations


class DatabaseRepository:
    """Thread-safe wrapper around SQLite (WAL mode) shared by UI and asyncio threads."""

    def __init__(self, db_path: Path) -> None:
        self.db_path = Path(db_path)
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self._lock = threading.RLock()
        self._conn = sqlite3.connect(
            str(self.db_path),
            check_same_thread=False,
            timeout=15.0,
        )
        self._conn.row_factory = sqlite3.Row
        with self._lock:
            apply_migrations(self._conn)

    def close(self) -> None:
        with self._lock:
            self._conn.close()

    # ── Devices ────────────────────────────────────────────────────────────────

    def upsert_device(self, device: Device, preserve_trust: bool = True) -> Device:
        with self._lock:
            existing = self._conn.execute(
                "SELECT trust_status, public_identity FROM devices WHERE id = ?",
                (device.id,),
            ).fetchone()
            trust = device.trust_status
            pub_id = device.public_identity
            if existing is not None:
                if preserve_trust:
                    trust = existing["trust_status"]
                if existing["public_identity"] and len(existing["public_identity"]) == 64:
                    if len(pub_id) < 64:
                        pub_id = existing["public_identity"]
            # Reconcile stale offline duplicates (e.g. after app uninstall/reinstall on same LAN IP)
            dupes = []
            if (
                device.connection_status == "online"
                and device.device_name
                and device.network_address
                and device.network_address not in ("127.0.0.1", "::1", "localhost")
            ):
                dupes = self._conn.execute(
                    """
                    SELECT id, trust_status, public_identity FROM devices
                    WHERE id != ?
                      AND connection_status = 'offline'
                      AND LOWER(device_name) = LOWER(?)
                      AND LOWER(operating_system) = LOWER(?)
                      AND network_address = ?
                    """,
                    (device.id, device.device_name, device.operating_system, device.network_address),
                ).fetchall()
                if any(r["trust_status"] == "blocked" for r in dupes):
                    trust = "blocked"

            self._conn.execute(
                """
                INSERT INTO devices (
                    id, device_name, device_type, operating_system, os_version,
                    network_address, port, quic_port, public_identity, last_seen,
                    connection_status, trust_status, storage_free_bytes, storage_total_bytes,
                    capabilities, active_transfer_status, discovery_source
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    device_name = excluded.device_name,
                    device_type = excluded.device_type,
                    operating_system = excluded.operating_system,
                    os_version = excluded.os_version,
                    network_address = excluded.network_address,
                    port = excluded.port,
                    quic_port = excluded.quic_port,
                    public_identity = excluded.public_identity,
                    last_seen = excluded.last_seen,
                    connection_status = excluded.connection_status,
                    trust_status = excluded.trust_status,
                    storage_free_bytes = excluded.storage_free_bytes,
                    storage_total_bytes = excluded.storage_total_bytes,
                    capabilities = excluded.capabilities,
                    active_transfer_status = excluded.active_transfer_status,
                    discovery_source = excluded.discovery_source
                """,
                (
                    device.id,
                    device.device_name,
                    device.device_type,
                    device.operating_system,
                    device.os_version,
                    device.network_address,
                    device.port,
                    device.quic_port,
                    pub_id,
                    device.last_seen,
                    device.connection_status,
                    trust,
                    device.storage_free_bytes,
                    device.storage_total_bytes,
                    device.capabilities,
                    device.active_transfer_status,
                    device.discovery_source,
                ),
            )
            new_conv_id = self._ensure_conversation_locked(device.id, device.last_seen)

            if dupes:
                old_ids = [r["id"] for r in dupes]
                old_set = set(old_ids)
                merged_unread = 0
                for old_id in old_ids:
                    row_u = self._conn.execute(
                        "SELECT unread_count FROM conversations WHERE device_id = ?", (old_id,)
                    ).fetchone()
                    if row_u:
                        merged_unread += int(row_u["unread_count"] or 0)
                    self._conn.execute(
                        "UPDATE messages SET device_id = ?, conversation_id = ? WHERE device_id = ?",
                        (device.id, new_conv_id, old_id),
                    )
                    self._conn.execute(
                        "UPDATE transfers SET source_device = ? WHERE source_device = ?",
                        (device.id, old_id),
                    )
                    self._conn.execute(
                        "UPDATE transfers SET destination_device = ? WHERE destination_device = ?",
                        (device.id, old_id),
                    )
                if merged_unread > 0:
                    self._conn.execute(
                        "UPDATE conversations SET unread_count = unread_count + ? WHERE device_id = ?",
                        (merged_unread, device.id),
                    )
                # Update saved group member lists
                groups = self._conn.execute("SELECT id, member_ids_json FROM device_groups").fetchall()
                for g in groups:
                    try:
                        mids = json.loads(g["member_ids_json"] or "[]")
                    except Exception:
                        mids = []
                    if any(mid in old_set for mid in mids):
                        new_mids = list(dict.fromkeys(device.id if mid in old_set else mid for mid in mids))
                        self._conn.execute(
                            "UPDATE device_groups SET member_ids_json = ? WHERE id = ?",
                            (json.dumps(new_mids), g["id"]),
                        )
                for old_id in old_ids:
                    self._conn.execute("DELETE FROM conversations WHERE device_id = ?", (old_id,))
                    self._conn.execute("DELETE FROM devices WHERE id = ?", (old_id,))

            self._conn.commit()
            device.trust_status = trust
            device.public_identity = pub_id
            return device

    def get_device(self, device_id: str) -> Device | None:
        with self._lock:
            row = self._conn.execute("SELECT * FROM devices WHERE id = ?", (device_id,)).fetchone()
            return self._row_to_device(row) if row else None

    def get_device_by_fingerprint(self, fingerprint: str) -> Device | None:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM devices WHERE public_identity = ?", (fingerprint,)
            ).fetchone()
            return self._row_to_device(row) if row else None

    def list_devices(self) -> list[Device]:
        """List devices ordered strictly by latest message/transfer timestamp,
        tie-broken deterministically by online status and name — never by discovery heartbeat.
        """
        with self._lock:
            rows = self._conn.execute(
                """
                SELECT d.* FROM devices d
                LEFT JOIN (
                    SELECT device_id, MAX(created_at) AS last_msg_at
                    FROM messages
                    GROUP BY device_id
                ) m ON d.id = m.device_id
                ORDER BY COALESCE(m.last_msg_at, 0) DESC,
                         (d.connection_status = 'online') DESC,
                         LOWER(d.device_name) ASC,
                         d.id ASC
                """
            ).fetchall()
            return [self._row_to_device(r) for r in rows]

    def get_device_chat_summaries(self) -> dict[str, tuple[str, int, int]]:
        """Return {device_id: (last_preview, last_msg_ts, unread_count)}."""
        with self._lock:
            rows = self._conn.execute(
                """
                SELECT c.device_id, c.unread_count, m.body, m.message_type, m.created_at
                FROM conversations c
                LEFT JOIN messages m ON m.id = (
                    SELECT id FROM messages m2
                    WHERE m2.device_id = c.device_id
                    ORDER BY m2.created_at DESC
                    LIMIT 1
                )
                """
            ).fetchall()
            out: dict[str, tuple[str, int, int]] = {}
            for r in rows:
                msg_type = r["message_type"] or ""
                body = (r["body"] or "").replace("\n", " ").strip()
                if msg_type == "transfer":
                    preview = f"📎 {body}" if body else "📎 File"
                elif msg_type == "call":
                    preview = f"📞 {body}" if body else "📞 Call"
                else:
                    preview = body
                out[r["device_id"]] = (preview, int(r["created_at"] or 0), int(r["unread_count"] or 0))
            return out

    def increment_unread(self, device_id: str) -> None:
        with self._lock:
            self._ensure_conversation_locked(device_id, now_ms())
            self._conn.execute(
                "UPDATE conversations SET unread_count = unread_count + 1 WHERE device_id = ?",
                (device_id,),
            )
            self._conn.commit()

    def clear_unread(self, device_id: str) -> None:
        with self._lock:
            self._conn.execute(
                "UPDATE conversations SET unread_count = 0 WHERE device_id = ?",
                (device_id,),
            )
            self._conn.commit()

    def set_device_trust(self, device_id: str, trust_status: str, full_fingerprint: str = "") -> None:
        with self._lock:
            if full_fingerprint:
                self._conn.execute(
                    "UPDATE devices SET trust_status = ?, public_identity = ? WHERE id = ?",
                    (trust_status, full_fingerprint, device_id),
                )
            else:
                self._conn.execute(
                    "UPDATE devices SET trust_status = ? WHERE id = ?",
                    (trust_status, device_id),
                )
            self._conn.commit()

    def set_device_status(self, device_id: str, status: str, active_transfer: str | None = None) -> None:
        with self._lock:
            if active_transfer is None:
                self._conn.execute(
                    "UPDATE devices SET connection_status = ? WHERE id = ?",
                    (status, device_id),
                )
            else:
                self._conn.execute(
                    "UPDATE devices SET connection_status = ?, active_transfer_status = ? WHERE id = ?",
                    (status, active_transfer, device_id),
                )
            self._conn.commit()

    def mark_all_devices_offline(self) -> None:
        with self._lock:
            self._conn.execute("UPDATE devices SET connection_status = 'offline'")
            self._conn.commit()

    def list_trusted_devices(self) -> list[Device]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM devices WHERE trust_status = 'trusted' ORDER BY device_name ASC"
            ).fetchall()
            return [self._row_to_device(r) for r in rows]

    # ── Conversations & Messages ───────────────────────────────────────────────

    def _ensure_conversation_locked(self, device_id: str, ts: int) -> str:
        conv_id = f"conv:{device_id}"
        self._conn.execute(
            """
            INSERT INTO conversations(id, device_id, last_activity, unread_count)
            VALUES (?, ?, ?, 0)
            ON CONFLICT(device_id) DO NOTHING
            """,
            (conv_id, device_id, ts),
        )
        return conv_id

    def get_or_create_conversation(self, device_id: str) -> Conversation:
        with self._lock:
            ts = now_ms()
            conv_id = self._ensure_conversation_locked(device_id, ts)
            self._conn.commit()
            row = self._conn.execute("SELECT * FROM conversations WHERE id = ?", (conv_id,)).fetchone()
            return Conversation(
                id=row["id"],
                device_id=row["device_id"],
                last_activity=row["last_activity"],
                unread_count=row["unread_count"],
            )

    def add_message(self, msg: Message) -> None:
        with self._lock:
            self._ensure_conversation_locked(msg.device_id, msg.created_at)
            self._conn.execute(
                """
                INSERT OR REPLACE INTO messages (
                    id, conversation_id, device_id, direction, message_type,
                    body, transfer_id, status, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    msg.id,
                    msg.conversation_id,
                    msg.device_id,
                    msg.direction,
                    msg.message_type,
                    msg.body,
                    msg.transfer_id,
                    msg.status or "delivered",
                    msg.created_at,
                ),
            )
            self._conn.execute(
                "UPDATE conversations SET last_activity = MAX(last_activity, ?) WHERE id = ?",
                (msg.created_at, msg.conversation_id),
            )
            self._conn.commit()

    def _row_to_message(self, r: sqlite3.Row) -> Message:
        keys = r.keys()
        return Message(
            id=r["id"],
            conversation_id=r["conversation_id"],
            device_id=r["device_id"],
            direction=r["direction"],
            message_type=r["message_type"],
            body=r["body"],
            transfer_id=r["transfer_id"],
            status=r["status"] if "status" in keys and r["status"] else "delivered",
            created_at=r["created_at"],
        )

    def get_message(self, message_id: str) -> Message | None:
        with self._lock:
            row = self._conn.execute("SELECT * FROM messages WHERE id = ?", (message_id,)).fetchone()
            return self._row_to_message(row) if row else None

    def list_messages(self, device_id: str, limit: int = 300) -> list[Message]:
        with self._lock:
            conv_id = f"conv:{device_id}"
            rows = self._conn.execute(
                """
                SELECT * FROM (
                    SELECT * FROM messages WHERE conversation_id = ?
                    ORDER BY created_at DESC LIMIT ?
                ) ORDER BY created_at ASC
                """,
                (conv_id, limit),
            ).fetchall()
            return [self._row_to_message(r) for r in rows]

    def list_pending_outgoing_messages(self, device_id: str) -> list[Message]:
        with self._lock:
            rows = self._conn.execute(
                """
                SELECT * FROM messages
                WHERE device_id = ? AND direction = 'outgoing' AND message_type = 'text' AND status = 'pending'
                ORDER BY created_at ASC
                """,
                (device_id,),
            ).fetchall()
            return [self._row_to_message(r) for r in rows]

    def list_unseen_incoming_message_ids(self, device_id: str) -> list[str]:
        with self._lock:
            rows = self._conn.execute(
                """
                SELECT id FROM messages
                WHERE device_id = ? AND direction = 'incoming' AND message_type = 'text'
                  AND status IN ('delivered', 'seen_pending')
                ORDER BY created_at ASC
                """,
                (device_id,),
            ).fetchall()
            return [str(r["id"]) for r in rows]

    def list_seen_pending_incoming_message_ids(self, device_id: str) -> list[str]:
        with self._lock:
            rows = self._conn.execute(
                """
                SELECT id FROM messages
                WHERE device_id = ? AND direction = 'incoming' AND message_type = 'text'
                  AND status = 'seen_pending'
                ORDER BY created_at ASC
                """,
                (device_id,),
            ).fetchall()
            return [str(r["id"]) for r in rows]

    def has_pending_sync_for_device(self, device_id: str) -> bool:
        with self._lock:
            row = self._conn.execute(
                """
                SELECT 1 FROM messages
                WHERE device_id = ? AND message_type = 'text'
                  AND ((direction = 'outgoing' AND status = 'pending')
                       OR (direction = 'incoming' AND status = 'seen_pending'))
                LIMIT 1
                """,
                (device_id,),
            ).fetchone()
            return row is not None

    def update_message_status(self, message_ids: list[str], status: str) -> list[Message]:
        clean_ids = [str(mid) for mid in dict.fromkeys(message_ids) if mid]
        if not clean_ids or status not in ("pending", "delivered", "seen_pending", "seen"):
            return []
        placeholders = ",".join("?" for _ in clean_ids)
        with self._lock:
            if status == "delivered":
                self._conn.execute(
                    f"UPDATE messages SET status = 'delivered' WHERE id IN ({placeholders}) AND status = 'pending'",
                    clean_ids,
                )
            elif status == "seen_pending":
                self._conn.execute(
                    f"UPDATE messages SET status = 'seen_pending' WHERE id IN ({placeholders}) AND status = 'delivered'",
                    clean_ids,
                )
            elif status == "seen":
                self._conn.execute(
                    f"UPDATE messages SET status = 'seen' WHERE id IN ({placeholders}) AND status != 'seen'",
                    clean_ids,
                )
            else:
                return []
            self._conn.commit()
            rows = self._conn.execute(
                f"SELECT * FROM messages WHERE id IN ({placeholders}) ORDER BY created_at ASC",
                clean_ids,
            ).fetchall()
            return [self._row_to_message(r) for r in rows]

    # ── Transfers & Items ──────────────────────────────────────────────────────

    def upsert_transfer(self, transfer: Transfer) -> None:
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO transfers (
                    transfer_id, file_name, file_size, transferred_bytes, progress,
                    speed, eta_seconds, direction, status, source_device,
                    destination_device, group_id, is_folder, item_count,
                    local_root_path, error_message, created_at, completed_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(transfer_id) DO UPDATE SET
                    file_name = excluded.file_name,
                    file_size = excluded.file_size,
                    transferred_bytes = excluded.transferred_bytes,
                    progress = excluded.progress,
                    speed = excluded.speed,
                    eta_seconds = excluded.eta_seconds,
                    status = excluded.status,
                    local_root_path = excluded.local_root_path,
                    error_message = excluded.error_message,
                    completed_at = excluded.completed_at
                """,
                (
                    transfer.transfer_id,
                    transfer.file_name,
                    transfer.file_size,
                    transfer.transferred_bytes,
                    transfer.progress,
                    transfer.speed,
                    transfer.eta_seconds,
                    transfer.direction,
                    transfer.status,
                    transfer.source_device,
                    transfer.destination_device,
                    transfer.group_id,
                    1 if transfer.is_folder else 0,
                    transfer.item_count,
                    transfer.local_root_path,
                    transfer.error_message,
                    transfer.created_at,
                    transfer.completed_at,
                ),
            )
            self._conn.commit()

    def get_transfer(self, transfer_id: str) -> Transfer | None:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM transfers WHERE transfer_id = ?", (transfer_id,)
            ).fetchone()
            return self._row_to_transfer(row) if row else None

    def list_transfers(self, device_id: str | None = None, limit: int = 500) -> list[Transfer]:
        with self._lock:
            if device_id:
                rows = self._conn.execute(
                    """
                    SELECT * FROM transfers
                    WHERE source_device = ? OR destination_device = ?
                    ORDER BY created_at DESC LIMIT ?
                    """,
                    (device_id, device_id, limit),
                ).fetchall()
            else:
                rows = self._conn.execute(
                    "SELECT * FROM transfers ORDER BY created_at DESC LIMIT ?",
                    (limit,),
                ).fetchall()
            return [self._row_to_transfer(r) for r in rows]

    def clear_transfer_history(self, keep_active: bool = True) -> None:
        with self._lock:
            if keep_active:
                self._conn.execute(
                    "DELETE FROM transfers WHERE status IN ('completed', 'failed', 'cancelled', 'rejected')"
                )
            else:
                self._conn.execute("DELETE FROM transfers")
            self._conn.commit()

    def get_transfer_stats(self) -> dict[str, int | float]:
        with self._lock:
            row = self._conn.execute(
                """
                SELECT
                    COUNT(*) AS completed_count,
                    COALESCE(SUM(CASE WHEN direction = 'outgoing' THEN file_size ELSE 0 END), 0) AS total_sent_bytes,
                    COALESCE(SUM(CASE WHEN direction = 'incoming' THEN file_size ELSE 0 END), 0) AS total_received_bytes,
                    COALESCE(AVG(CASE WHEN speed > 0 THEN speed END), 0.0) AS avg_speed_bps,
                    COALESCE(MAX(speed), 0.0) AS peak_speed_bps
                FROM transfers
                WHERE status = 'completed'
                """
            ).fetchone()
            if row is None:
                return {
                    "completed_count": 0,
                    "total_sent_bytes": 0,
                    "total_received_bytes": 0,
                    "avg_speed_bps": 0.0,
                    "peak_speed_bps": 0.0,
                }
            return {
                "completed_count": int(row["completed_count"] or 0),
                "total_sent_bytes": int(row["total_sent_bytes"] or 0),
                "total_received_bytes": int(row["total_received_bytes"] or 0),
                "avg_speed_bps": float(row["avg_speed_bps"] or 0.0),
                "peak_speed_bps": float(row["peak_speed_bps"] or 0.0),
            }

    def upsert_transfer_items(self, items: list[TransferItem]) -> None:
        with self._lock:
            self._conn.executemany(
                """
                INSERT INTO transfer_items (
                    transfer_id, item_index, relative_path, file_size,
                    transferred_bytes, checksum, status, local_path, mtime_ms, mime_type
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(transfer_id, item_index) DO UPDATE SET
                    transferred_bytes = excluded.transferred_bytes,
                    checksum = excluded.checksum,
                    status = excluded.status,
                    local_path = excluded.local_path
                """,
                [
                    (
                        it.transfer_id,
                        it.item_index,
                        it.relative_path,
                        it.file_size,
                        it.transferred_bytes,
                        it.checksum,
                        it.status,
                        it.local_path,
                        it.mtime_ms,
                        it.mime_type,
                    )
                    for it in items
                ],
            )
            self._conn.commit()

    def list_transfer_items(self, transfer_id: str) -> list[TransferItem]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM transfer_items WHERE transfer_id = ? ORDER BY item_index ASC",
                (transfer_id,),
            ).fetchall()
            return [
                TransferItem(
                    id=r["id"],
                    transfer_id=r["transfer_id"],
                    item_index=r["item_index"],
                    relative_path=r["relative_path"],
                    file_size=r["file_size"],
                    transferred_bytes=r["transferred_bytes"],
                    checksum=r["checksum"],
                    status=r["status"],
                    local_path=r["local_path"],
                    mtime_ms=r["mtime_ms"],
                    mime_type=r["mime_type"],
                )
                for r in rows
            ]

    def list_transfers_by_group(self, group_id: str, limit: int = 300) -> list[Transfer]:
        with self._lock:
            rows = self._conn.execute(
                """
                SELECT * FROM transfers
                WHERE group_id = ?
                ORDER BY created_at ASC LIMIT ?
                """,
                (group_id, limit),
            ).fetchall()
            return [self._row_to_transfer(r) for r in rows]

    # ── Custom Device Groups ───────────────────────────────────────────────────

    def create_or_update_group(self, group: DeviceGroup) -> DeviceGroup:
        with self._lock:
            members_json = json.dumps(list(dict.fromkeys(group.member_ids)))
            self._conn.execute(
                """
                INSERT INTO device_groups (id, name, member_ids_json, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    name = excluded.name,
                    member_ids_json = excluded.member_ids_json,
                    updated_at = excluded.updated_at
                """,
                (group.id, group.name, members_json, group.created_at, group.updated_at),
            )
            self._conn.commit()
            return group

    def get_group(self, group_id: str) -> DeviceGroup | None:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM device_groups WHERE id = ?", (group_id,)
            ).fetchone()
            return self._row_to_group(row) if row else None

    def list_groups(self) -> list[DeviceGroup]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM device_groups ORDER BY updated_at DESC, name ASC"
            ).fetchall()
            return [self._row_to_group(r) for r in rows]

    def delete_group(self, group_id: str) -> None:
        with self._lock:
            self._conn.execute("DELETE FROM device_groups WHERE id = ?", (group_id,))
            self._conn.commit()

    def rename_device(self, device_id: str, new_name: str) -> None:
        clean = new_name.strip()
        if not clean:
            return
        with self._lock:
            self._conn.execute("UPDATE devices SET device_name = ? WHERE id = ?", (clean, device_id))
            self._conn.commit()

    def delete_devices(self, device_ids: list[str]) -> None:
        ids = [str(d) for d in device_ids if d]
        if not ids:
            return
        with self._lock:
            id_set = set(ids)
            for did in ids:
                self._conn.execute("DELETE FROM messages WHERE device_id = ?", (did,))
                self._conn.execute("DELETE FROM conversations WHERE device_id = ?", (did,))
                self._conn.execute("DELETE FROM devices WHERE id = ?", (did,))
            # Clean deleted device IDs from saved groups
            rows = self._conn.execute("SELECT id, member_ids_json FROM device_groups").fetchall()
            for r in rows:
                try:
                    members = json.loads(r["member_ids_json"])
                except Exception:
                    members = []
                filtered = [m for m in members if m not in id_set]
                if len(filtered) != len(members):
                    self._conn.execute(
                        "UPDATE device_groups SET member_ids_json = ? WHERE id = ?",
                        (json.dumps(filtered), r["id"]),
                    )
            self._conn.commit()

    def clear_device_messages(self, device_id: str) -> None:
        with self._lock:
            self._conn.execute("DELETE FROM messages WHERE conversation_id = ?", (f"conv:{device_id}",))
            self._conn.commit()

    def update_message_body(self, message_id: str, new_body: str) -> None:
        clean = new_body.strip()
        if not clean:
            return
        with self._lock:
            self._conn.execute("UPDATE messages SET body = ? WHERE id = ?", (clean, message_id))
            self._conn.commit()

    def delete_message(self, message_id: str) -> None:
        with self._lock:
            self._conn.execute("DELETE FROM messages WHERE id = ?", (message_id,))
            self._conn.commit()

    def update_group_message_body(self, message_id: str, new_body: str) -> None:
        clean = new_body.strip()
        if not clean:
            return
        with self._lock:
            self._conn.execute("UPDATE group_messages SET body = ? WHERE id = ?", (clean, message_id))
            self._conn.commit()

    def delete_group_message(self, message_id: str) -> None:
        with self._lock:
            self._conn.execute("DELETE FROM group_messages WHERE id = ?", (message_id,))
            self._conn.commit()

    def delete_transfer(self, transfer_id: str) -> None:
        with self._lock:
            self._conn.execute("DELETE FROM transfer_items WHERE transfer_id = ?", (transfer_id,))
            self._conn.execute("DELETE FROM transfers WHERE transfer_id = ?", (transfer_id,))
            self._conn.execute(
                "DELETE FROM messages WHERE transfer_id = ? OR id = ?",
                (transfer_id, f"trmsg:{transfer_id}"),
            )
            self._conn.commit()

    def add_group_message(self, msg: GroupMessage) -> None:
        with self._lock:
            self._conn.execute(
                """
                INSERT OR REPLACE INTO group_messages (id, group_id, body, sent_count, created_at)
                VALUES (?, ?, ?, ?, ?)
                """,
                (msg.id, msg.group_id, msg.body, msg.sent_count, msg.created_at),
            )
            self._conn.execute(
                "UPDATE device_groups SET updated_at = MAX(updated_at, ?) WHERE id = ?",
                (msg.created_at, msg.group_id),
            )
            self._conn.commit()

    def list_group_messages(self, group_id: str, limit: int = 300) -> list[GroupMessage]:
        with self._lock:
            rows = self._conn.execute(
                """
                SELECT * FROM (
                    SELECT * FROM group_messages WHERE group_id = ?
                    ORDER BY created_at DESC LIMIT ?
                ) ORDER BY created_at ASC
                """,
                (group_id, limit),
            ).fetchall()
            return [
                GroupMessage(
                    id=r["id"],
                    group_id=r["group_id"],
                    body=r["body"],
                    sent_count=r["sent_count"],
                    created_at=r["created_at"],
                )
                for r in rows
            ]

    @staticmethod
    def _row_to_group(r: sqlite3.Row) -> DeviceGroup:
        try:
            members = json.loads(r["member_ids_json"])
            if not isinstance(members, list):
                members = []
        except Exception:
            members = []
        return DeviceGroup(
            id=r["id"],
            name=r["name"],
            member_ids=[str(m) for m in members],
            created_at=r["created_at"],
            updated_at=r["updated_at"],
        )

    @staticmethod
    def _row_to_device(r: sqlite3.Row) -> Device:
        return Device(
            id=r["id"],
            device_name=r["device_name"],
            device_type=r["device_type"],
            operating_system=r["operating_system"],
            os_version=r["os_version"],
            network_address=r["network_address"],
            port=r["port"],
            quic_port=r["quic_port"],
            public_identity=r["public_identity"],
            last_seen=r["last_seen"],
            connection_status=r["connection_status"],
            trust_status=r["trust_status"],
            storage_free_bytes=r["storage_free_bytes"],
            storage_total_bytes=r["storage_total_bytes"],
            capabilities=r["capabilities"],
            active_transfer_status=r["active_transfer_status"],
            discovery_source=r["discovery_source"],
        )

    @staticmethod
    def _row_to_transfer(r: sqlite3.Row) -> Transfer:
        return Transfer(
            id=r["id"],
            transfer_id=r["transfer_id"],
            file_name=r["file_name"],
            file_size=r["file_size"],
            transferred_bytes=r["transferred_bytes"],
            progress=r["progress"],
            speed=r["speed"],
            eta_seconds=r["eta_seconds"],
            direction=r["direction"],
            status=r["status"],
            source_device=r["source_device"],
            destination_device=r["destination_device"],
            group_id=r["group_id"],
            is_folder=bool(r["is_folder"]),
            item_count=r["item_count"],
            local_root_path=r["local_root_path"],
            error_message=r["error_message"],
            created_at=r["created_at"],
            completed_at=r["completed_at"],
        )
