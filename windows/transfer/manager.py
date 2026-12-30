"""TransferManager orchestrating queues, concurrency, multi-device fan-out, and incoming sessions."""

from __future__ import annotations

import asyncio
import logging
import uuid
from pathlib import Path
from typing import Awaitable, Callable

from windows.database.models import Device, DeviceGroup, GroupMessage, Message, Transfer, TransferItem, now_ms
from windows.database.repository import DatabaseRepository
from windows.network.protocol import FrameType, ProtocolError
from windows.network.security import (
    DeviceIdentity,
    SecurityError,
    compute_fingerprint,
    generate_nonce,
    verify_client_auth,
)
from windows.network.transport import TcpTlsConnection, open_tcp_tls_connection
from windows.transfer.chunk_store import SharedChunkReader
from windows.transfer.scanner import ScanResult, scan_paths
from windows.transfer.session import ApprovalCallback, ReceiveSession, SendSession, SessionControl

logger = logging.getLogger("koyshare.transfer.manager")

EventCallback = Callable[[str, object], None]


class TransferManager:
    """High-level coordinator for outgoing/incoming file transfers, text messages, and multi-device sends."""

    def __init__(
        self,
        local_device_id: str,
        device_name: str,
        device_type: str,
        os_name: str,
        os_version: str,
        identity: DeviceIdentity,
        repo: DatabaseRepository,
        download_dir_provider: Callable[[], Path],
        tcp_port_provider: Callable[[], int],
        max_simultaneous: int = 4,
        chunk_size_bytes: int = 512 * 1024,
        auto_accept_trusted: bool = True,
        ask_before_receiving: bool = True,
        verify_sha256: bool = True,
        on_approval_needed: ApprovalCallback | None = None,
        on_event: EventCallback | None = None,
        avatar_store=None,
        relay_route_provider: Callable[[str], tuple[str, int] | None] | None = None,
    ) -> None:
        self.local_device_id = local_device_id
        self.device_name = device_name
        self.device_type = device_type
        self.os_name = os_name
        self.os_version = os_version
        self.identity = identity
        self.repo = repo
        self.download_dir_provider = download_dir_provider
        self.tcp_port_provider = tcp_port_provider
        self.chunk_size_bytes = chunk_size_bytes
        self.auto_accept_trusted = auto_accept_trusted
        self.ask_before_receiving = ask_before_receiving
        self.verify_sha256 = verify_sha256
        self.user_bio: str = ""
        self.on_approval_needed = on_approval_needed
        self.on_event = on_event
        self.avatar_store = avatar_store
        self.relay_route_provider = relay_route_provider

        self._semaphore = asyncio.Semaphore(max(1, max_simultaneous))
        self._controls: dict[str, SessionControl] = {}
        self._retry_specs: dict[str, tuple[Device, list[str]]] = {}
        self._flushing_peers: set[str] = set()
        self._synced_group_sig: dict[str, str] = {}
        self._deleted_groups: dict[str, int] = {}
        self._chunk_reader = SharedChunkReader(max_cached_chunks=24)
        self.on_call_invite: Callable[[TcpTlsConnection, Device, dict], Awaitable[None]] | None = None

    def _emit(self, event_type: str, payload: object) -> None:
        if self.on_event is not None:
            self.on_event(event_type, payload)

    def _build_hello(self, server_cert_der: bytes | None = None) -> dict:
        payload: dict = {
            "protocol": "KSP/1.0",
            "device_id": self.local_device_id,
            "device_name": self.device_name,
            "device_type": self.device_type,
            "os": self.os_name,
            "os_version": self.os_version,
            "fingerprint": self.identity.fingerprint,
            "capabilities": ["tcp", "tls13", "resume", "folder", "multidevice"],
            "preferred_chunk_size": self.chunk_size_bytes,
            "port": self.tcp_port_provider(),
        }
        if self.avatar_store is not None:
            b64 = self.avatar_store.get_self_avatar_b64()
            if b64:
                payload["avatar_b64"] = b64
            cb64 = self.avatar_store.get_self_cover_b64()
            if cb64:
                payload["cover_b64"] = cb64
        if self.user_bio:
            payload["bio"] = self.user_bio
        if server_cert_der is not None:
            nonce = generate_nonce(32)
            payload["cert_der_b64"] = self.identity.cert_der_b64
            payload["client_nonce"] = nonce.hex()
            payload["auth_signature_b64"] = self.identity.sign_client_auth(server_cert_der, nonce)
        return payload

    def _resolve_relay_route(self, peer: Device) -> tuple[str, int] | None:
        if self.relay_route_provider is not None:
            route = self.relay_route_provider(peer.id)
            if route is not None:
                return route
        src = str(peer.discovery_source or "")
        if src.startswith("relay:"):
            parts = src.split(":")
            if len(parts) == 3 and parts[1] and parts[2].isdigit():
                return (parts[1], int(parts[2]))
        return None

    async def _connect_and_hello(self, peer: Device) -> TcpTlsConnection:
        relay = self._resolve_relay_route(peer)
        if relay is not None:
            conn = await open_tcp_tls_connection(
                host=peer.network_address,
                port=peer.port,
                ssl_context=self.identity.build_client_ssl_context(),
                timeout=10.0,
                relay_host=relay[0],
                relay_port=relay[1],
                relay_target_id=peer.id,
            )
        else:
            conn = await open_tcp_tls_connection(
                host=peer.network_address,
                port=peer.port,
                ssl_context=self.identity.build_client_ssl_context(),
                timeout=10.0,
            )
        server_fp = compute_fingerprint(conn.peer_cert_der)

        # Check pinned trust store before sending anything sensitive
        stored = self.repo.get_device(peer.id)
        if stored is not None:
            if stored.trust_status == "blocked":
                await conn.close()
                raise SecurityError(f"Device {peer.device_name} is blocked.")
            if (
                stored.trust_status == "trusted"
                and len(stored.public_identity) == 64
                and stored.public_identity != server_fp
            ):
                await conn.close()
                raise SecurityError(
                    f"Certificate fingerprint changed for trusted device {peer.device_name} "
                    "(app reinstalled?). Untrust and re-trust this device to reconnect."
                )

        await conn.send_json(FrameType.HELLO, self._build_hello(conn.peer_cert_der))
        ack = await conn.recv_frame()
        if ack.frame_type == FrameType.ERROR:
            msg = ack.json().get("message", "Peer rejected connection")
            await conn.close()
            raise SecurityError(msg)
        if ack.frame_type != FrameType.HELLO_ACK:
            await conn.close()
            raise ProtocolError(f"Expected HELLO_ACK, got {ack.frame_type.name}")

        ack_obj = ack.json()
        if ack_obj.get("fingerprint", "").lower() != server_fp:
            await conn.close()
            raise SecurityError("Peer HELLO_ACK fingerprint does not match TLS certificate")

        # Update full fingerprint for unknown device after handshake
        peer.public_identity = server_fp
        self.repo.upsert_device(peer, preserve_trust=True)
        if self.avatar_store is not None:
            changed = False
            if ack_obj.get("avatar_b64"):
                changed |= self.avatar_store.save_peer_avatar_b64(peer.id, str(ack_obj.get("avatar_b64", "")))
            if ack_obj.get("cover_b64"):
                changed |= self.avatar_store.save_peer_cover_b64(peer.id, str(ack_obj.get("cover_b64", "")))
            if "bio" in ack_obj:
                changed |= self.avatar_store.save_peer_bio(peer.id, str(ack_obj.get("bio", "")))
            if changed:
                self._emit("device_updated", peer)
        return conn

    # ── Outgoing Operations ────────────────────────────────────────────────────

    async def connect_remote_peer(
        self,
        host: str,
        port: int = 47890,
        timeout: float = 10.0,
    ) -> tuple[Device, float]:
        """Connect directly to a remote or Overlay VPN peer over TLS 1.3, measure RTT, and persist it."""
        import time

        clean_host = host.strip()
        if not clean_host:
            raise ValueError("Host or IP address cannot be empty")
        clean_port = int(port)
        conn = await open_tcp_tls_connection(
            host=clean_host,
            port=clean_port,
            ssl_context=self.identity.build_client_ssl_context(),
            timeout=timeout,
        )
        try:
            server_fp = compute_fingerprint(conn.peer_cert_der)
            await conn.send_json(FrameType.HELLO, self._build_hello(conn.peer_cert_der))
            ack = await asyncio.wait_for(conn.recv_frame(), timeout=10.0)
            if ack.frame_type == FrameType.ERROR:
                raise SecurityError(ack.json().get("message", "Peer rejected connection"))
            if ack.frame_type != FrameType.HELLO_ACK:
                raise ProtocolError(f"Expected HELLO_ACK, got {ack.frame_type.name}")
            ack_obj = ack.json()
            if str(ack_obj.get("fingerprint", "")).lower() != server_fp:
                raise SecurityError("Peer HELLO_ACK fingerprint does not match TLS certificate")

            # Real PING/PONG RTT probe
            t0 = time.monotonic()
            await conn.send_json(FrameType.PING, {"ts_ms": now_ms()})
            rtt_ms = 0.0
            try:
                pong = await asyncio.wait_for(conn.recv_frame(), timeout=5.0)
                if pong.frame_type == FrameType.PONG:
                    rtt_ms = (time.monotonic() - t0) * 1000.0
            except Exception:
                rtt_ms = (time.monotonic() - t0) * 1000.0

            peer_id = str(ack_obj.get("device_id") or "")
            if not peer_id:
                raise ProtocolError("Peer HELLO_ACK missing device_id")
            stored = self.repo.get_device(peer_id)
            if stored is not None and stored.trust_status == "blocked":
                raise SecurityError(f"Device {stored.device_name} is blocked.")
            if (
                stored is not None
                and stored.trust_status == "trusted"
                and len(stored.public_identity) == 64
                and stored.public_identity != server_fp
            ):
                raise SecurityError(
                    f"Certificate fingerprint changed for trusted device {stored.device_name} "
                    "(app reinstalled?). Untrust and re-trust this device to reconnect."
                )

            dev = Device(
                id=peer_id,
                device_name=str(ack_obj.get("device_name") or clean_host),
                device_type=str(ack_obj.get("device_type") or "unknown"),
                operating_system=str(ack_obj.get("os") or "unknown"),
                os_version=str(ack_obj.get("os_version") or ""),
                network_address=clean_host,
                port=clean_port,
                public_identity=server_fp,
                last_seen=now_ms(),
                connection_status="online",
                trust_status=stored.trust_status if stored is not None else "unknown",
            )
            saved = self.repo.upsert_device(dev, preserve_trust=True)
            if self.avatar_store is not None:
                if ack_obj.get("avatar_b64"):
                    self.avatar_store.save_peer_avatar_b64(saved.id, str(ack_obj.get("avatar_b64", "")))
                if ack_obj.get("cover_b64"):
                    self.avatar_store.save_peer_cover_b64(saved.id, str(ack_obj.get("cover_b64", "")))
                if "bio" in ack_obj:
                    self.avatar_store.save_peer_bio(saved.id, str(ack_obj.get("bio", "")))
            self._emit("device_updated", saved)
            if self.needs_peer_sync(saved.id):
                asyncio.create_task(self.flush_pending_messages(saved))
            return saved, rtt_ms
        finally:
            await conn.close()

    async def ping_peer(self, peer: Device) -> tuple[float, bool]:
        """Measure real end-to-end TLS 1.3 PING/PONG RTT (ms) to a peer (direct or via Bridge Relay)."""
        import time

        via_relay = self._resolve_relay_route(peer) is not None
        conn = await self._connect_and_hello(peer)
        try:
            t0 = time.monotonic()
            await conn.send_json(FrameType.PING, {"ts_ms": now_ms()})
            pong = await asyncio.wait_for(conn.recv_frame(), timeout=5.0)
            rtt_ms = max(0.5, (time.monotonic() - t0) * 1000.0)
            if pong.frame_type != FrameType.PONG:
                raise ProtocolError(f"Expected PONG, got {pong.frame_type.name}")
            return rtt_ms, via_relay
        finally:
            await conn.close()

    async def sync_profile_to_peers(self, peers: list[Device]) -> int:
        """Broadcast updated device_name and avatar_b64 concurrently to online peers."""
        if not peers:
            return 0
        avatar_b64 = self.avatar_store.get_self_avatar_b64() if self.avatar_store is not None else ""
        cover_b64 = self.avatar_store.get_self_cover_b64() if self.avatar_store is not None else ""
        payload = {
            "device_name": self.device_name,
            "bio": self.user_bio,
            "avatar_b64": avatar_b64,
            "cover_b64": cover_b64,
            "updated_at_ms": now_ms(),
        }

        async def _send_one(peer: Device) -> bool:
            conn: TcpTlsConnection | None = None
            try:
                conn = await self._connect_and_hello(peer)
                await conn.send_json(FrameType.PROFILE_SYNC, payload)
                return True
            except Exception as exc:
                logger.warning("PROFILE_SYNC failed for %s: %s", peer.device_name, exc)
                return False
            finally:
                if conn is not None:
                    await conn.close()

        results = await asyncio.gather(*(_send_one(p) for p in peers), return_exceptions=False)
        return sum(1 for r in results if r)

    async def sync_group_to_peers(
        self,
        peers: list[Device],
        group: DeviceGroup,
        action: str = "upsert",
    ) -> int:
        """Send GROUP_SYNC (upsert or delete) concurrently to all online group members."""
        if not peers or not group.id:
            return 0
        all_members = list(dict.fromkeys([self.local_device_id, *group.member_ids]))
        payload = {
            "action": action,
            "group_id": group.id,
            "name": group.name,
            "member_ids": all_members,
            "updated_at_ms": group.updated_at or now_ms(),
        }

        async def _send_one(peer: Device) -> bool:
            conn: TcpTlsConnection | None = None
            try:
                conn = await self._connect_and_hello(peer)
                await conn.send_json(FrameType.GROUP_SYNC, payload)
                await conn.send_json(FrameType.PING, {"ts": now_ms()})
                await asyncio.wait_for(conn.recv_frame(), timeout=5.0)
                return True
            except Exception as exc:
                logger.warning("GROUP_SYNC (%s) failed for %s: %s", action, peer.device_name, exc)
                return False
            finally:
                if conn is not None:
                    await conn.close()

        results = await asyncio.gather(*(_send_one(p) for p in peers), return_exceptions=False)
        return sum(1 for r in results if r)

    def _upsert_synced_group(
        self,
        group_id: str,
        name: str,
        raw_member_ids: list[str],
        sender_id: str,
        updated_at_ms: int,
    ) -> None:
        clean_id = (group_id or "").strip()
        clean_name = (name or "").strip()
        if not clean_id:
            return
        deleted_at = self._deleted_groups.get(clean_id)
        if deleted_at is not None and updated_at_ms <= deleted_at:
            return
        if not clean_id or not clean_name:
            return
        peer_members = [
            m for m in dict.fromkeys([sender_id, *(str(x) for x in raw_member_ids if x)])
            if m and m != self.local_device_id
        ]
        existing = self.repo.get_group(clean_id)
        ts = now_ms()
        group = DeviceGroup(
            id=clean_id,
            name=clean_name,
            member_ids=peer_members,
            created_at=existing.created_at if existing else ts,
            updated_at=int(updated_at_ms) if updated_at_ms else ts,
        )
        self.repo.create_or_update_group(group)
        self._emit("groups_changed", clean_id)

    async def send_text_message(
        self,
        peer: Device,
        body: str,
        group_id: str = "",
        group_name: str = "",
        group_member_ids: list[str] | None = None,
    ) -> Message:
        body = body.strip()
        if not body:
            raise ValueError("Message cannot be empty")
        msg_id = str(uuid.uuid4())
        ts = now_ms()
        self.repo.upsert_device(peer, preserve_trust=True)
        conv = self.repo.get_or_create_conversation(peer.id)
        msg = Message(
            id=msg_id,
            conversation_id=conv.id,
            device_id=peer.id,
            direction="outgoing",
            message_type="text",
            body=body,
            status="pending",
            created_at=ts,
        )
        frame_payload: dict = {"message_id": msg_id, "body": body, "sent_at_ms": ts}
        if group_id:
            frame_payload["group_id"] = group_id
            if group_name:
                frame_payload["group_name"] = group_name
                frame_payload["group_member_ids"] = list(
                    dict.fromkeys([self.local_device_id, *(group_member_ids or [])])
                )
            conn = await self._connect_and_hello(peer)
            try:
                await conn.send_json(FrameType.TEXT_MESSAGE, frame_payload)
                return msg
            finally:
                await conn.close()

        # Persist immediately as pending so offline messages appear in chat right away
        self.repo.add_message(msg)
        self._emit("message", msg)
        if not peer.network_address:
            return msg

        conn: TcpTlsConnection | None = None
        try:
            conn = await self._connect_and_hello(peer)
            await conn.send_json(FrameType.TEXT_MESSAGE, frame_payload)
            updated = self.repo.update_message_status([msg_id], "delivered")
            msg.status = "delivered"
            self._emit("message_updated", updated[0] if updated else msg)
            return msg
        except Exception as exc:
            logger.info("Queued text %s for %s (offline/unreachable): %s", msg_id, peer.device_name, exc)
            return msg
        finally:
            if conn is not None:
                await conn.close()

    def _groups_sync_signature(self, peer_id: str) -> tuple[list[DeviceGroup], str]:
        groups = [g for g in self.repo.list_groups() if peer_id in g.member_ids]
        if not groups:
            return [], ""
        parts: list[str] = []
        for g in groups:
            gmsgs = self.repo.list_group_messages(g.id, limit=50)
            last_id = gmsgs[-1].id if gmsgs else ""
            parts.append(f"{g.id}:{g.updated_at}:{len(gmsgs)}:{last_id}")
        return groups, "|".join(parts)

    def needs_peer_sync(self, peer_id: str) -> bool:
        if self.repo.has_pending_sync_for_device(peer_id):
            return True
        groups, sig = self._groups_sync_signature(peer_id)
        return bool(groups) and self._synced_group_sig.get(peer_id) != sig

    async def flush_pending_messages(self, peer: Device) -> int:
        """Deliver queued outgoing texts, pending seen receipts, and offline group + history sync."""
        if not peer.network_address or peer.id in self._flushing_peers:
            return 0
        pending_msgs = self.repo.list_pending_outgoing_messages(peer.id)
        pending_receipts = self.repo.list_seen_pending_incoming_message_ids(peer.id)
        groups_for_peer, grp_sig = self._groups_sync_signature(peer.id)
        need_group_sync = bool(groups_for_peer) and self._synced_group_sig.get(peer.id) != grp_sig
        if not pending_msgs and not pending_receipts and not need_group_sync:
            return 0

        self._flushing_peers.add(peer.id)
        delivered = 0
        conn: TcpTlsConnection | None = None
        try:
            conn = await self._connect_and_hello(peer)
            for m in pending_msgs:
                await conn.send_json(
                    FrameType.TEXT_MESSAGE,
                    {"message_id": m.id, "body": m.body, "sent_at_ms": m.created_at},
                )
                updated = self.repo.update_message_status([m.id], "delivered")
                m.status = "delivered"
                self._emit("message_updated", updated[0] if updated else m)
                delivered += 1
            if pending_receipts:
                await conn.send_json(
                    FrameType.MESSAGE_RECEIPT,
                    {"status": "seen", "message_ids": pending_receipts, "ts_ms": now_ms()},
                )
                self.repo.update_message_status(pending_receipts, "seen")
            if need_group_sync:
                for grp in groups_for_peer:
                    all_members = list(dict.fromkeys([self.local_device_id, *grp.member_ids]))
                    await conn.send_json(
                        FrameType.GROUP_SYNC,
                        {
                            "action": "upsert",
                            "group_id": grp.id,
                            "name": grp.name,
                            "member_ids": all_members,
                            "updated_at_ms": grp.updated_at or now_ms(),
                        },
                    )
                    # Replay recent group messages (deduplicated by message_id on receiver)
                    for gm in self.repo.list_group_messages(grp.id, limit=50):
                        if gm.sent_count >= 0 and gm.body.strip():
                            await conn.send_json(
                                FrameType.TEXT_MESSAGE,
                                {
                                    "message_id": gm.id,
                                    "body": gm.body,
                                    "sent_at_ms": gm.created_at,
                                    "group_id": grp.id,
                                    "group_name": grp.name,
                                    "group_member_ids": all_members,
                                },
                            )
                self._synced_group_sig[peer.id] = grp_sig
            # Barrier PING/PONG so receiver processes all queued frames before TLS close
            await conn.send_json(FrameType.PING, {"ts_ms": now_ms()})
            try:
                await asyncio.wait_for(conn.recv_frame(), timeout=2.0)
            except Exception:
                pass
            return delivered
        except Exception as exc:
            logger.debug("flush_pending_messages deferred for %s: %s", peer.device_name, exc)
            return delivered
        finally:
            self._flushing_peers.discard(peer.id)
            if conn is not None:
                await conn.close()

    async def send_typing_indicator(self, peer: Device, is_typing: bool) -> None:
        if not peer.network_address:
            return
        conn: TcpTlsConnection | None = None
        try:
            conn = await self._connect_and_hello(peer)
            await conn.send_json(
                FrameType.TYPING_INDICATOR,
                {"typing": bool(is_typing), "ts_ms": now_ms()},
            )
        except Exception:
            pass
        finally:
            if conn is not None:
                await conn.close()

    async def send_message_delete(self, peer: Device, message_ids: list[str]) -> bool:
        clean = [str(m) for m in message_ids if m]
        if not clean or not peer.network_address:
            return False
        conn: TcpTlsConnection | None = None
        try:
            conn = await self._connect_and_hello(peer)
            await conn.send_json(
                FrameType.MESSAGE_DELETE,
                {"message_ids": clean, "scope": "everyone", "ts_ms": now_ms()},
            )
            return True
        except Exception as exc:
            logger.debug("send_message_delete failed for %s: %s", peer.device_name, exc)
            return False
        finally:
            if conn is not None:
                await conn.close()

    async def mark_chat_seen(self, peer: Device) -> int:
        """Mark incoming text messages seen locally and transmit MESSAGE_RECEIPT to sender."""
        ids = self.repo.list_unseen_incoming_message_ids(peer.id)
        if not ids:
            return 0
        self.repo.update_message_status(ids, "seen_pending")
        if not peer.network_address:
            return 0
        conn: TcpTlsConnection | None = None
        try:
            conn = await self._connect_and_hello(peer)
            await conn.send_json(
                FrameType.MESSAGE_RECEIPT,
                {"status": "seen", "message_ids": ids, "ts_ms": now_ms()},
            )
            self.repo.update_message_status(ids, "seen")
            return len(ids)
        except Exception as exc:
            logger.debug("Deferred seen receipt for %s: %s", peer.device_name, exc)
            return 0
        finally:
            if conn is not None:
                await conn.close()

    async def send_text_to_multiple(
        self,
        peers: list[Device],
        body: str,
        group_id: str,
    ) -> GroupMessage:
        """Broadcast a text message concurrently to all online members in a saved group."""
        body = body.strip()
        if not body:
            raise ValueError("Message cannot be empty")
        ts = now_ms()
        group = self.repo.get_group(group_id)
        gname = group.name if group else ""
        all_members = list(dict.fromkeys([self.local_device_id, *(group.member_ids if group else [])]))
        results = await asyncio.gather(
            *(
                self.send_text_message(
                    peer,
                    body,
                    group_id=group_id,
                    group_name=gname,
                    group_member_ids=all_members,
                )
                for peer in peers
            ),
            return_exceptions=True,
        )
        sent_ok = sum(1 for r in results if not isinstance(r, BaseException))
        gmsg = GroupMessage(
            id=str(uuid.uuid4()),
            group_id=group_id,
            body=body,
            sent_count=sent_ok,
            created_at=ts,
        )
        self.repo.add_group_message(gmsg)
        self._emit("group_message", gmsg)
        return gmsg

    async def send_paths(
        self,
        peer: Device,
        paths: list[str | Path],
        group_id: str = "",
        resume: bool = False,
        transfer_id: str | None = None,
        skip_duplicates: bool = False,
    ) -> Transfer:
        """Send files or folders to one recipient peer."""
        scan = await asyncio.to_thread(scan_paths, paths)
        tid = transfer_id or str(uuid.uuid4())
        return await self._send_scan(peer, scan, [str(p) for p in paths], tid, group_id, resume, skip_duplicates=skip_duplicates)

    async def send_to_multiple(
        self,
        peers: list[Device],
        paths: list[str | Path],
        group_id: str = "",
        skip_duplicates: bool = False,
    ) -> list[Transfer]:
        """Fan out the same files/folders to multiple peers simultaneously with independent tracking."""
        if not peers:
            return []
        scan = await asyncio.to_thread(scan_paths, paths)
        gid = group_id or str(uuid.uuid4())
        raw_paths = [str(p) for p in paths]
        shared_reader = SharedChunkReader(max_cached_chunks=max(16, len(peers) * 4))

        tasks = [
            asyncio.create_task(
                self._send_scan(peer, scan, raw_paths, str(uuid.uuid4()), gid, False, shared_reader, skip_duplicates=skip_duplicates)
            )
            for peer in peers
        ]
        results = await asyncio.gather(*tasks, return_exceptions=False)
        shared_reader.clear()
        return results

    async def _send_scan(
        self,
        peer: Device,
        scan: ScanResult,
        raw_paths: list[str],
        transfer_id: str,
        group_id: str,
        resume: bool,
        chunk_reader: SharedChunkReader | None = None,
        skip_duplicates: bool = False,
    ) -> Transfer:
        transfer = Transfer(
            transfer_id=transfer_id,
            file_name=scan.display_name,
            file_size=scan.total_size,
            direction="outgoing",
            status="queued",
            source_device=self.local_device_id,
            destination_device=peer.id,
            group_id=group_id,
            is_folder=scan.is_folder,
            item_count=len(scan.items),
            local_root_path=raw_paths[0] if raw_paths else "",
        )
        control = SessionControl()
        self._controls[transfer_id] = control
        self._retry_specs[transfer_id] = (peer, raw_paths)

        self.repo.upsert_device(peer, preserve_trust=True)
        self.repo.upsert_transfer(transfer)
        self.repo.upsert_transfer_items(
            [
                TransferItem(
                    transfer_id=transfer_id,
                    item_index=it.index,
                    relative_path=it.relative_path,
                    file_size=it.size,
                    local_path=str(it.absolute_path),
                    mtime_ms=it.mtime_ms,
                    mime_type=it.mime_type,
                )
                for it in scan.items
            ]
        )
        conv = self.repo.get_or_create_conversation(peer.id)
        self.repo.add_message(
            Message(
                id=f"trmsg:{transfer_id}",
                conversation_id=conv.id,
                device_id=peer.id,
                direction="outgoing",
                message_type="transfer",
                body=scan.display_name,
                transfer_id=transfer_id,
            )
        )
        self._emit("transfer_updated", transfer)
        self._emit("transfer_started", transfer)

        async with self._semaphore:
            conn: TcpTlsConnection | None = None
            try:
                if control.cancelled:
                    transfer.status = "cancelled"
                    transfer.error_message = "Cancelled"
                    self.repo.upsert_transfer(transfer)
                    self._emit("transfer_updated", transfer)
                    return transfer

                transfer.status = "connecting"
                self.repo.upsert_transfer(transfer)
                self._emit("transfer_updated", transfer)

                conn = await self._connect_and_hello(peer)
                saved_group = self.repo.get_group(group_id) if group_id else None
                grp_name = saved_group.name if saved_group else ""
                grp_members = (
                    list(dict.fromkeys([self.local_device_id, *saved_group.member_ids]))
                    if saved_group
                    else []
                )
                session = SendSession(
                    transfer=transfer,
                    scan=scan,
                    conn=conn,
                    control=control,
                    chunk_reader=chunk_reader or self._chunk_reader,
                    chunk_size=self.chunk_size_bytes,
                    resume=resume,
                    skip_duplicates=skip_duplicates,
                    verify_sha256=self.verify_sha256,
                    group_name=grp_name,
                    group_member_ids=grp_members,
                    on_progress=self._on_transfer_progress,
                    on_item_update=self._on_item_update,
                )
                result = await session.run()
                self._emit("transfer_finished", result)
                return result
            except Exception as exc:
                logger.warning("Outgoing transfer %s to %s failed: %s", transfer_id, peer.device_name, exc)
                transfer.status = "failed"
                transfer.error_message = str(exc)
                self.repo.upsert_transfer(transfer)
                self._emit("transfer_updated", transfer)
                self._emit("transfer_finished", transfer)
                return transfer
            finally:
                self._controls.pop(transfer_id, None)
                if conn is not None:
                    await conn.close()

    # ── Control Actions ────────────────────────────────────────────────────────

    def pause_transfer(self, transfer_id: str) -> None:
        ctrl = self._controls.get(transfer_id)
        if ctrl:
            ctrl.pause()

    def resume_transfer(self, transfer_id: str) -> None:
        ctrl = self._controls.get(transfer_id)
        if ctrl:
            ctrl.resume()

    def cancel_transfer(self, transfer_id: str) -> None:
        ctrl = self._controls.get(transfer_id)
        if ctrl:
            ctrl.cancel()

    async def retry_transfer(self, transfer_id: str, resume: bool = True) -> Transfer | None:
        spec = self._retry_specs.get(transfer_id)
        if spec is None:
            return None
        peer, paths = spec
        return await self.send_paths(peer, paths, resume=resume, transfer_id=transfer_id)

    # ── Incoming Connection Handler ────────────────────────────────────────────

    async def handle_incoming_connection(self, conn: TcpTlsConnection) -> None:
        hello_frame = await conn.recv_frame()
        if hello_frame.frame_type != FrameType.HELLO:
            await conn.send_json(FrameType.ERROR, {"code": "bad_hello", "message": "Expected HELLO"})
            return

        hello = hello_frame.json()
        try:
            verified_fp = verify_client_auth(
                server_cert_der=self.identity.cert_der,
                client_cert_der_b64=str(hello.get("cert_der_b64", "")),
                client_nonce_hex=str(hello.get("client_nonce", "")),
                auth_signature_b64=str(hello.get("auth_signature_b64", "")),
                claimed_fingerprint=str(hello.get("fingerprint", "")),
            )
        except SecurityError as exc:
            await conn.send_json(FrameType.ERROR, {"code": "auth_failed", "message": str(exc)})
            return

        dev_id = str(hello.get("device_id", ""))
        if not dev_id:
            await conn.send_json(FrameType.ERROR, {"code": "bad_device_id", "message": "Missing device_id"})
            return

        existing = self.repo.get_device(dev_id)
        if existing is not None:
            if existing.trust_status == "blocked":
                await conn.send_json(FrameType.ERROR, {"code": "blocked", "message": "Device is blocked"})
                return
            if (
                existing.trust_status == "trusted"
                and len(existing.public_identity) == 64
                and existing.public_identity != verified_fp
            ):
                await conn.send_json(
                    FrameType.ERROR,
                    {"code": "fp_mismatch", "message": "Trusted device certificate mismatch (app reinstalled?). Untrust and re-trust this device."},
                )
                return

        existing_is_relay = existing is not None and str(existing.discovery_source or "").startswith("relay:")
        incoming_addr = existing.network_address if (existing_is_relay and existing.network_address) else conn.peer_host
        incoming_src = existing.discovery_source if existing_is_relay else (
            existing.discovery_source if existing and existing.discovery_source else "direct"
        )
        sender = Device(
            id=dev_id,
            device_name=str(hello.get("device_name") or f"Device-{dev_id[:6]}"),
            device_type=str(hello.get("device_type", "unknown")),
            operating_system=str(hello.get("os", "unknown")),
            os_version=str(hello.get("os_version", "")),
            network_address=incoming_addr,
            port=int(hello.get("port", 47890) or 47890),
            public_identity=verified_fp,
            last_seen=now_ms(),
            connection_status="online",
            trust_status=existing.trust_status if existing else "unknown",
            storage_free_bytes=int(hello.get("storage_free_bytes", 0) or 0),
            storage_total_bytes=int(hello.get("storage_total_bytes", 0) or 0),
            capabilities=",".join(hello.get("capabilities", [])),
            discovery_source=incoming_src,
        )
        sender = self.repo.upsert_device(sender, preserve_trust=True)
        if self.avatar_store is not None:
            if hello.get("avatar_b64"):
                self.avatar_store.save_peer_avatar_b64(sender.id, str(hello.get("avatar_b64", "")))
            if hello.get("cover_b64"):
                self.avatar_store.save_peer_cover_b64(sender.id, str(hello.get("cover_b64", "")))
            if "bio" in hello:
                self.avatar_store.save_peer_bio(sender.id, str(hello.get("bio", "")))
        self._emit("device_updated", sender)

        await conn.send_json(FrameType.HELLO_ACK, self._build_hello())
        if self.needs_peer_sync(sender.id):
            asyncio.create_task(self.flush_pending_messages(sender))

        while not conn.is_closed:
            try:
                frame = await conn.recv_frame()
            except asyncio.IncompleteReadError:
                break

            if frame.frame_type == FrameType.PING:
                await conn.send_json(FrameType.PONG, frame.json())
                continue

            if frame.frame_type == FrameType.PROFILE_SYNC:
                obj = frame.json()
                new_name = str(obj.get("device_name", "")).strip()
                if new_name:
                    self.repo.rename_device(sender.id, new_name[:48])
                if self.avatar_store is not None:
                    if "avatar_b64" in obj:
                        self.avatar_store.save_peer_avatar_b64(sender.id, str(obj.get("avatar_b64", "")))
                    if "cover_b64" in obj:
                        self.avatar_store.save_peer_cover_b64(sender.id, str(obj.get("cover_b64", "")))
                    if "bio" in obj:
                        self.avatar_store.save_peer_bio(sender.id, str(obj.get("bio", "")))
                fresh = self.repo.get_device(sender.id)
                if fresh is not None:
                    sender = fresh
                    self._emit("device_updated", fresh)
                continue

            if frame.frame_type == FrameType.GROUP_SYNC:
                obj = frame.json()
                gid = str(obj.get("group_id", "")).strip()
                action = str(obj.get("action", "upsert"))
                if gid:
                    if action == "delete":
                        self._deleted_groups[gid] = max(
                            int(obj.get("updated_at_ms") or now_ms()),
                            now_ms(),
                        )
                        self.repo.delete_group(gid)
                        self._emit("groups_changed", gid)
                    else:
                        self._upsert_synced_group(
                            group_id=gid,
                            name=str(obj.get("name", "")),
                            raw_member_ids=list(obj.get("member_ids") or []),
                            sender_id=sender.id,
                            updated_at_ms=int(obj.get("updated_at_ms") or now_ms()),
                        )
                continue

            if frame.frame_type == FrameType.TEXT_MESSAGE:
                obj = frame.json()
                msg_id = str(obj.get("message_id") or uuid.uuid4())
                body = str(obj.get("body", ""))
                ts = int(obj.get("sent_at_ms") or now_ms())
                gid = str(obj.get("group_id", "")).strip()
                if gid:
                    gname = str(obj.get("group_name", "")).strip()
                    if gname:
                        self._upsert_synced_group(
                            group_id=gid,
                            name=gname,
                            raw_member_ids=list(obj.get("group_member_ids") or []),
                            sender_id=sender.id,
                            updated_at_ms=ts,
                        )
                    gmsg = GroupMessage(
                        id=msg_id,
                        group_id=gid,
                        body=f"{sender.device_name}\n{body}",
                        sent_count=-1,
                        created_at=ts,
                    )
                    self.repo.add_group_message(gmsg)
                    self._emit("group_message", gmsg)
                else:
                    conv = self.repo.get_or_create_conversation(sender.id)
                    msg = Message(
                        id=msg_id,
                        conversation_id=conv.id,
                        device_id=sender.id,
                        direction="incoming",
                        message_type="text",
                        body=body,
                        status="delivered",
                        created_at=ts,
                    )
                    self.repo.add_message(msg)
                    self._emit("message", msg)
                continue

            if frame.frame_type == FrameType.MESSAGE_RECEIPT:
                obj = frame.json()
                status = str(obj.get("status", "")).strip().lower()
                ids = [str(x) for x in (obj.get("message_ids") or []) if x]
                if status in ("delivered", "seen") and ids:
                    updated = self.repo.update_message_status(ids, status)
                    for u in updated:
                        self._emit("message_updated", u)
                continue

            if frame.frame_type == FrameType.TYPING_INDICATOR:
                obj = frame.json()
                self._emit("peer_typing", (sender.id, bool(obj.get("typing", False))))
                continue

            if frame.frame_type == FrameType.MESSAGE_DELETE:
                obj = frame.json()
                ids = [str(x) for x in (obj.get("message_ids") or []) if x]
                for mid in ids:
                    self.repo.delete_message(mid)
                    self._emit("message_deleted", (sender.id, mid))
                continue

            if frame.frame_type == FrameType.TRANSFER_OFFER:
                await self._handle_incoming_offer(conn, sender, frame.json())
                continue

            if frame.frame_type == FrameType.CALL_INVITE:
                if self.on_call_invite is not None:
                    await self.on_call_invite(conn, sender, frame.json())
                else:
                    await conn.send_json(
                        FrameType.CALL_REJECT,
                        {"call_id": frame.json().get("call_id", ""), "reason": "Calls unavailable"},
                    )
                break

    async def _handle_incoming_offer(
        self, conn: TcpTlsConnection, sender: Device, offer: dict
    ) -> None:
        tid = str(offer.get("transfer_id") or uuid.uuid4())
        inc_gid = str(offer.get("group_id", "")).strip()
        inc_gname = str(offer.get("group_name", "")).strip()
        if inc_gid and inc_gname:
            self._upsert_synced_group(
                group_id=inc_gid,
                name=inc_gname,
                raw_member_ids=list(offer.get("group_member_ids") or []),
                sender_id=sender.id,
                updated_at_ms=now_ms(),
            )
        # Enforce trust policy
        accepted = True
        if sender.trust_status == "blocked":
            await conn.send_json(FrameType.TRANSFER_REJECT, {"transfer_id": tid, "reason": "Blocked"})
            return

        need_prompt = False
        if sender.trust_status == "trusted" and self.auto_accept_trusted:
            need_prompt = False
        elif self.ask_before_receiving and self.on_approval_needed is not None:
            need_prompt = True

        if need_prompt and self.on_approval_needed is not None:
            accepted, trust_flag, block_flag = await self.on_approval_needed(offer, sender)
            if block_flag:
                self.repo.set_device_trust(sender.id, "blocked", sender.public_identity)
                sender.trust_status = "blocked"
                self._emit("device_updated", sender)
                await conn.send_json(FrameType.TRANSFER_REJECT, {"transfer_id": tid, "reason": "Blocked by user"})
                return
            if trust_flag and accepted:
                self.repo.set_device_trust(sender.id, "trusted", sender.public_identity)
                sender.trust_status = "trusted"
                self._emit("device_updated", sender)
            if not accepted:
                await conn.send_json(FrameType.TRANSFER_REJECT, {"transfer_id": tid, "reason": "Declined by user"})
                return

        control = SessionControl()
        self._controls[tid] = control
        session = ReceiveSession(
            transfer_id=tid,
            offer=offer,
            sender=sender,
            local_device_id=self.local_device_id,
            download_dir=self.download_dir_provider(),
            conn=conn,
            control=control,
            chunk_size=self.chunk_size_bytes,
            verify_sha256=self.verify_sha256,
            on_progress=self._on_transfer_progress,
            on_item_update=self._on_item_update,
        )

        self.repo.upsert_transfer(session.transfer)
        conv = self.repo.get_or_create_conversation(sender.id)
        self.repo.add_message(
            Message(
                id=f"trmsg:{tid}",
                conversation_id=conv.id,
                device_id=sender.id,
                direction="incoming",
                message_type="transfer",
                body=session.transfer.file_name,
                transfer_id=tid,
            )
        )
        self._emit("transfer_started", session.transfer)
        try:
            result = await session.run()
            self._emit("transfer_finished", result)
        except Exception as exc:
            logger.warning("Incoming transfer %s from %s failed: %s", tid, sender.device_name, exc)
            session.transfer.status = "failed"
            session.transfer.error_message = str(exc)
            self.repo.upsert_transfer(session.transfer)
            self._emit("transfer_updated", session.transfer)
            self._emit("transfer_finished", session.transfer)
        finally:
            self._controls.pop(tid, None)

    def _on_transfer_progress(self, transfer: Transfer) -> None:
        self.repo.upsert_transfer(transfer)
        self._emit("transfer_updated", transfer)

    def _on_item_update(self, item: TransferItem) -> None:
        self.repo.upsert_transfer_items([item])
