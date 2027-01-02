"""Dedicated asyncio event loop thread bridging network/discovery/transfer to Qt via signals."""

from __future__ import annotations

import asyncio
import logging
import threading
from concurrent.futures import Future
from pathlib import Path
from typing import Any, Callable, Coroutine

from PySide6.QtCore import QObject, Signal

from windows.app.config import AppConfig
from windows.call.session import CallManager
from windows.database.models import Device, DeviceGroup, GroupMessage, Message, Transfer
from windows.database.repository import DatabaseRepository
from windows.discovery.manager import DiscoveryManager
from windows.network.security import DeviceIdentity
from windows.network.relay import DEFAULT_RELAY_PORT, TcpBridgeRelayServer
from windows.network.server import KoyShareServer
from windows.transfer.manager import TransferManager

logger = logging.getLogger("koyshare.runtime")


class RuntimeBridge(QObject):
    """Thread-safe Qt signal emitter fed by the background asyncio thread."""

    device_updated = Signal(object)  # Device
    message_received = Signal(object)  # Message
    message_updated = Signal(object)  # Message
    peer_typing = Signal(str, bool)  # device_id, is_typing
    message_deleted = Signal(str, str)  # device_id, message_id
    group_message_received = Signal(object)  # GroupMessage
    groups_changed = Signal()
    transfer_updated = Signal(object)  # Transfer
    transfer_started = Signal(object)  # Transfer
    transfer_finished = Signal(object)  # Transfer
    approval_requested = Signal(str, object, object)  # req_id, offer_dict, Device
    incoming_call = Signal(str, object, str)  # call_id, Device, mode
    call_connected = Signal(str, object, str)  # call_id, Device, mode
    call_audio_received = Signal(str, bytes)  # call_id, pcm_bytes
    call_video_received = Signal(str, int, int, int, bytes)  # call_id, src, w, h, jpeg
    call_state_changed = Signal(str, bool, str)  # call_id, muted, video_source
    call_telemetry = Signal(str, object, object)  # call_id, CallTelemetry, VideoProfile
    call_ended = Signal(str, str)  # call_id, reason
    remote_peer_connected = Signal(object, float)  # Device, rtt_ms
    remote_peer_failed = Signal(str, str)  # endpoint, error
    scan_status_changed = Signal(bool, str)  # is_scanning, status_text
    ping_result = Signal(str, bool, str)  # device_id, ok, message
    runtime_ready = Signal(int)  # bound TCP port
    runtime_error = Signal(str)


class AsyncNetworkRuntime:
    """Runs KOY SHARE server, DiscoveryManager, and TransferManager on a background asyncio thread."""

    def __init__(
        self,
        config: AppConfig,
        identity: DeviceIdentity,
        repo: DatabaseRepository,
        bridge: RuntimeBridge,
        avatar_store=None,
    ) -> None:
        self.config = config
        self.identity = identity
        self.repo = repo
        self.bridge = bridge
        self.avatar_store = avatar_store

        self._thread: threading.Thread | None = None
        self._loop: asyncio.AbstractEventLoop | None = None
        self._started = threading.Event()
        self._pending_approvals: dict[str, asyncio.Future[tuple[bool, bool, bool]]] = {}
        self._pending_call_approvals: dict[str, asyncio.Future[bool]] = {}

        self.server: KoyShareServer | None = None
        self.relay_server: TcpBridgeRelayServer | None = None
        self.discovery: DiscoveryManager | None = None
        self.transfers: TransferManager | None = None
        self.calls: CallManager | None = None
        self.bound_port: int = config.tcp_port
        self.bound_relay_port: int = DEFAULT_RELAY_PORT
        self._gossip_inflight: set[str] = set()

    def start(self) -> None:
        if self._thread is not None and self._thread.is_alive():
            return
        self._started.clear()
        self._thread = threading.Thread(target=self._run_loop, name="koy-asyncio", daemon=True)
        self._thread.start()
        self._started.wait(timeout=5.0)

    def _run_loop(self) -> None:
        loop = asyncio.new_event_loop()
        asyncio.set_event_loop(loop)
        self._loop = loop
        try:
            loop.run_until_complete(self._async_start())
            self._started.set()
            loop.run_forever()
        except Exception as exc:
            logger.exception("AsyncNetworkRuntime crashed: %s", exc)
            self.bridge.runtime_error.emit(str(exc))
            self._started.set()
        finally:
            try:
                loop.run_until_complete(self._async_stop())
            except Exception:
                pass
            loop.close()
            self._loop = None

    async def _async_start(self) -> None:
        self.transfers = TransferManager(
            local_device_id=self.config.device_id,
            device_name=self.config.device_name,
            device_type=self.config.device_type,
            os_name=self.config.os_name,
            os_version=self.config.os_version,
            identity=self.identity,
            repo=self.repo,
            download_dir_provider=lambda: self.config.download_path,
            tcp_port_provider=lambda: self.bound_port,
            max_simultaneous=self.config.max_simultaneous_transfers,
            chunk_size_bytes=self.config.chunk_size_bytes,
            auto_accept_trusted=self.config.auto_accept_trusted,
            ask_before_receiving=self.config.ask_before_receiving,
            verify_sha256=self.config.verify_sha256,
            on_approval_needed=self._request_approval_from_ui,
            on_event=self._handle_transfer_event,
            avatar_store=self.avatar_store,
            relay_route_provider=lambda did: self.discovery.get_relay_route(did) if self.discovery is not None else None,
        )
        self.transfers.user_bio = self.config.user_bio

        self.calls = CallManager(
            connect_and_hello=self.transfers._connect_and_hello,
            on_approval_needed=self._request_call_approval_from_ui,
            on_event=self._handle_call_event,
            network_mode_provider=lambda: self.config.network_mode,
            quality_mode_provider=lambda: self.config.call_quality_mode,
            prefer_udp_provider=lambda: self.config.prefer_udp_media,
            udp_port_provider=lambda: self.config.udp_media_port,
        )
        self.transfers.on_call_invite = self.calls.handle_incoming_call
        self._remote_probe_task: asyncio.Task | None = None

        self.server = KoyShareServer(
            identity=self.identity,
            on_connection=self.transfers.handle_incoming_connection,
            host="0.0.0.0",
            port=self.config.tcp_port,
        )
        self.bound_port = await self.server.start()

        self.relay_server = TcpBridgeRelayServer(
            target_lookup=lambda did: self.discovery.get_direct_target(did) if self.discovery is not None else None,
            host="0.0.0.0",
            port=DEFAULT_RELAY_PORT,
        )
        self.bound_relay_port = await self.relay_server.start()

        self.discovery = DiscoveryManager(
            local_device_id=self.config.device_id,
            device_name=self.config.device_name,
            device_type=self.config.device_type,
            os_name=self.config.os_name,
            os_version=self.config.os_version,
            tcp_port=self.bound_port,
            quic_port=self.config.quic_port,
            fingerprint=self.identity.fingerprint,
            relay_port=self.bound_relay_port,
            udp_port=self.config.discovery_udp_port,
            announce_interval_s=self.config.discovery_announce_interval_s,
            stale_timeout_s=self.config.discovery_stale_timeout_s,
            preferred_interface=self.config.preferred_interface,
            download_dir=self.config.download_dir,
            enable_mdns=True,
            enable_udp_loopback=False,
            on_device_updated=self._on_device_discovered,
            on_gossip_peer=self._on_gossip_peer_hint,
        )
        if self.config.auto_discovery:
            await self.discovery.start()

        self._remote_probe_task = asyncio.create_task(self._remote_keepalive_loop(), name="koy-remote-keepalive")
        self.bridge.runtime_ready.emit(self.bound_port)

    async def _remote_keepalive_loop(self) -> None:
        while True:
            await asyncio.sleep(15.0)
            peers = list(self.config.remote_peers or [])
            if not peers or self.transfers is None:
                continue
            for entry in peers:
                host = str(entry.get("host") or "").strip()
                port = int(entry.get("port") or 47890)
                if not host:
                    continue
                try:
                    await self.transfers.connect_remote_peer(host, port)
                except Exception:
                    pass

    async def _async_stop(self) -> None:
        if getattr(self, "_remote_probe_task", None) is not None:
            self._remote_probe_task.cancel()
            self._remote_probe_task = None
        if self.discovery is not None:
            await self.discovery.stop()
        if self.relay_server is not None:
            await self.relay_server.stop()
        if self.server is not None:
            await self.server.stop()

    def stop(self) -> None:
        loop = self._loop
        if loop is not None and loop.is_running():
            loop.call_soon_threadsafe(loop.stop)
        if self._thread is not None:
            self._thread.join(timeout=4.0)
            self._thread = None

    def submit(self, coro: Coroutine[Any, Any, Any]) -> Future | None:
        loop = self._loop
        if loop is None or not loop.is_running():
            return None
        return asyncio.run_coroutine_threadsafe(coro, loop)

    def _on_device_discovered(self, device: Device) -> None:
        stored = self.repo.upsert_device(device, preserve_trust=True)
        self.bridge.device_updated.emit(stored)
        if (
            stored.connection_status == "online"
            and self.transfers is not None
            and self.transfers.needs_peer_sync(stored.id)
        ):
            self.submit(self.transfers.flush_pending_messages(stored))

    def _on_gossip_peer_hint(self, peer_meta: dict, bridge_host: str, bridge_rport: int) -> None:
        """Try direct TCP/TLS to a gossiped peer; if isolated (e.g. USB + Hotspot), activate Bridge Relay."""
        if self._loop is None or not self._loop.is_running() or self.transfers is None:
            return
        host = str(peer_meta.get("host") or "").strip()
        port = int(peer_meta.get("port") or 47890)
        dev_id = str(peer_meta.get("id") or "").strip()
        if not host:
            return
        if dev_id and self.discovery is not None and self.discovery.is_online_direct(dev_id):
            return

        # If already known via this Bridge Relay, just refresh its online heartbeat immediately
        if dev_id and bridge_rport > 0 and self.discovery is not None and self.discovery.get_relay_route(dev_id) is not None:
            dev = Device(
                id=dev_id,
                device_name=str(peer_meta.get("name") or f"Device-{dev_id[:6]}"),
                device_type=str(peer_meta.get("type") or "unknown"),
                operating_system=str(peer_meta.get("os") or "unknown"),
                os_version=str(peer_meta.get("osv") or ""),
                network_address=host,
                port=port,
                public_identity=str(peer_meta.get("fp") or ""),
                connection_status="online",
                discovery_source=f"relay:{bridge_host}:{bridge_rport}",
            )
            self.discovery.register_relayed_peer(dev, bridge_host, bridge_rport)
            return

        key = dev_id or host
        if key in self._gossip_inflight:
            return
        self._gossip_inflight.add(key)

        async def _probe_or_relay() -> None:
            try:
                await asyncio.sleep(0.6)
                if self.discovery is not None and (
                    (dev_id and self.discovery.is_online_direct(dev_id))
                    or self.discovery.has_online_host(host)
                ):
                    return
                # 1. Try direct TCP/TLS first
                try:
                    if self.transfers is not None:
                        dev, _ = await self.transfers.connect_remote_peer(host, port, timeout=1.5)
                        if self.discovery is not None:
                            self.discovery.register_known_peer(dev)
                        return
                except Exception:
                    pass

                # 2. Direct failed (e.g. Android USB Tethering <-> Hotspot isolation): activate Bridge Relay!
                if dev_id and bridge_host and bridge_rport > 0 and self.discovery is not None:
                    relayed = Device(
                        id=dev_id,
                        device_name=str(peer_meta.get("name") or f"Device-{dev_id[:6]}"),
                        device_type=str(peer_meta.get("type") or "unknown"),
                        operating_system=str(peer_meta.get("os") or "unknown"),
                        os_version=str(peer_meta.get("osv") or ""),
                        network_address=host,
                        port=port,
                        public_identity=str(peer_meta.get("fp") or ""),
                        connection_status="online",
                        discovery_source=f"relay:{bridge_host}:{bridge_rport}",
                    )
                    self.discovery.register_relayed_peer(relayed, bridge_host, bridge_rport)
            finally:
                self._gossip_inflight.discard(key)

        self._loop.create_task(_probe_or_relay())

    def _handle_transfer_event(self, event_type: str, payload: object) -> None:
        if event_type == "device_updated" and isinstance(payload, Device):
            if (
                self.discovery is not None
                and payload.connection_status == "online"
                and not str(payload.discovery_source or "").startswith("relay:")
            ):
                self.discovery.register_known_peer(payload)
            self.bridge.device_updated.emit(payload)
        elif event_type == "message" and isinstance(payload, Message):
            self.bridge.message_received.emit(payload)
        elif event_type == "message_updated" and isinstance(payload, Message):
            self.bridge.message_updated.emit(payload)
        elif event_type == "peer_typing" and isinstance(payload, tuple):
            did, typing = payload
            self.bridge.peer_typing.emit(str(did), bool(typing))
        elif event_type == "message_deleted" and isinstance(payload, tuple):
            did, mid = payload
            self.bridge.message_deleted.emit(str(did), str(mid))
        elif event_type == "group_message" and isinstance(payload, GroupMessage):
            self.bridge.group_message_received.emit(payload)
        elif event_type == "groups_changed":
            self.bridge.groups_changed.emit()
        elif event_type == "transfer_updated" and isinstance(payload, Transfer):
            self.bridge.transfer_updated.emit(payload)
        elif event_type == "transfer_started" and isinstance(payload, Transfer):
            self.bridge.transfer_started.emit(payload)
        elif event_type == "transfer_finished" and isinstance(payload, Transfer):
            self.bridge.transfer_finished.emit(payload)

    async def _request_approval_from_ui(self, offer: dict, sender: Device) -> tuple[bool, bool, bool]:
        loop = asyncio.get_running_loop()
        req_id = str(offer.get("transfer_id", ""))
        fut: asyncio.Future[tuple[bool, bool, bool]] = loop.create_future()
        self._pending_approvals[req_id] = fut
        self.bridge.approval_requested.emit(req_id, offer, sender)
        try:
            return await asyncio.wait_for(fut, timeout=120.0)
        except asyncio.TimeoutError:
            return False, False, False
        finally:
            self._pending_approvals.pop(req_id, None)

    def resolve_approval(self, req_id: str, accepted: bool, trust: bool, block: bool) -> None:
        loop = self._loop
        fut = self._pending_approvals.get(req_id)
        if loop is not None and fut is not None and not fut.done():
            loop.call_soon_threadsafe(fut.set_result, (accepted, trust, block))

    async def _request_call_approval_from_ui(self, call_id: str, sender: Device, mode: str) -> bool:
        loop = asyncio.get_running_loop()
        fut: asyncio.Future[bool] = loop.create_future()
        self._pending_call_approvals[call_id] = fut
        self.bridge.incoming_call.emit(call_id, sender, mode)
        try:
            return await asyncio.wait_for(fut, timeout=45.0)
        except asyncio.TimeoutError:
            return False
        finally:
            self._pending_call_approvals.pop(call_id, None)

    def resolve_call_approval(self, call_id: str, accepted: bool) -> None:
        loop = self._loop
        fut = self._pending_call_approvals.get(call_id)
        if loop is not None and fut is not None and not fut.done():
            loop.call_soon_threadsafe(fut.set_result, accepted)

    def _handle_call_event(self, event_type: str, payload: object) -> None:
        if event_type == "call_connected" and isinstance(payload, tuple):
            cid, peer, mode = payload
            self.bridge.call_connected.emit(cid, peer, mode)
        elif event_type == "call_audio" and isinstance(payload, tuple):
            cid, pcm = payload
            self.bridge.call_audio_received.emit(cid, pcm)
        elif event_type == "call_video" and isinstance(payload, tuple):
            cid, src, w, h, jpeg = payload
            self.bridge.call_video_received.emit(cid, src, w, h, jpeg)
        elif event_type == "call_state" and isinstance(payload, tuple):
            cid, muted, vsrc = payload
            self.bridge.call_state_changed.emit(cid, muted, vsrc)
        elif event_type == "call_telemetry" and isinstance(payload, tuple):
            cid, tel, prof = payload
            self.bridge.call_telemetry.emit(cid, tel, prof)
        elif event_type == "call_ended" and isinstance(payload, tuple):
            cid, reason = payload
            self.bridge.call_ended.emit(cid, reason)

    def start_call(self, peer: Device, mode: str = "audio") -> None:
        if self.calls is not None:
            self.submit(self.calls.start_call(peer, mode))

    def set_call_quality(self, mode: str) -> None:
        if self.calls is not None and self.calls.active_session is not None and self._loop is not None:
            self._loop.call_soon_threadsafe(self.calls.active_session.set_quality_mode, mode)

    def connect_remote_peer(self, host: str, port: int = 47890) -> None:
        if self.transfers is None:
            return

        async def _do() -> None:
            try:
                dev, rtt_ms = await self.transfers.connect_remote_peer(host, port)
                self.bridge.remote_peer_connected.emit(dev, rtt_ms)
            except Exception as exc:
                self.bridge.remote_peer_failed.emit(f"{host}:{port}", str(exc))

        self.submit(_do())

    def send_call_audio(self, pcm: bytes) -> None:
        if self.calls is not None and self.calls.active_session is not None:
            self.calls.active_session.enqueue_audio(pcm)

    def send_call_video(self, source: int, width: int, height: int, jpeg: bytes) -> None:
        if self.calls is not None and self.calls.active_session is not None:
            self.calls.active_session.enqueue_video(source, width, height, jpeg)

    def update_call_state(self, mic_muted: bool, video_source: str) -> None:
        if self.calls is not None and self.calls.active_session is not None:
            self.submit(self.calls.active_session.send_state(mic_muted, video_source))

    def end_call(self, reason: str = "Ended by user") -> None:
        if self.calls is not None and self.calls.active_session is not None:
            self.submit(self.calls.active_session.end(reason))

    # ── High-level commands called by Controller ───────────────────────────────

    def send_paths(self, peer: Device, paths: list[str], resume: bool = False) -> None:
        if self.transfers is not None:
            self.submit(self.transfers.send_paths(peer, paths, resume=resume))

    def send_to_multiple(self, peers: list[Device], paths: list[str], group_id: str = "") -> None:
        if self.transfers is not None:
            self.submit(self.transfers.send_to_multiple(peers, paths, group_id=group_id))

    def send_text(self, peer: Device, body: str) -> None:
        if self.transfers is None:
            return

        async def _do() -> None:
            try:
                await self.transfers.send_text_message(peer, body)
            except Exception as exc:
                self.bridge.runtime_error.emit(
                    f"Could not send message to {peer.device_name}: {exc}"
                )

        self.submit(_do())

    def mark_chat_seen(self, peer: Device) -> None:
        if self.transfers is not None:
            self.submit(self.transfers.mark_chat_seen(peer))

    def flush_pending_messages(self, peer: Device) -> None:
        if self.transfers is not None:
            self.submit(self.transfers.flush_pending_messages(peer))

    def send_typing(self, peer: Device, is_typing: bool) -> None:
        if self.transfers is not None:
            self.submit(self.transfers.send_typing_indicator(peer, is_typing))

    def send_message_delete(self, peer: Device, message_ids: list[str]) -> None:
        if self.transfers is not None:
            self.submit(self.transfers.send_message_delete(peer, message_ids))

    def send_text_to_group(self, peers: list[Device], body: str, group_id: str) -> None:
        if self.transfers is not None:
            self.submit(self.transfers.send_text_to_multiple(peers, body, group_id))

    def sync_group(self, peers: list[Device], group: DeviceGroup, action: str = "upsert") -> None:
        if self.transfers is not None and peers:
            self.submit(self.transfers.sync_group_to_peers(peers, group, action=action))

    def sync_profile(self, peers: list[Device]) -> None:
        if self.transfers is not None and peers:
            self.submit(self.transfers.sync_profile_to_peers(peers))

    def pause_transfer(self, transfer_id: str) -> None:
        if self.transfers is not None and self._loop is not None:
            self._loop.call_soon_threadsafe(self.transfers.pause_transfer, transfer_id)

    def resume_transfer(self, transfer_id: str) -> None:
        if self.transfers is not None and self._loop is not None:
            self._loop.call_soon_threadsafe(self.transfers.resume_transfer, transfer_id)

    def cancel_transfer(self, transfer_id: str) -> None:
        if self.transfers is not None and self._loop is not None:
            self._loop.call_soon_threadsafe(self.transfers.cancel_transfer, transfer_id)

    def retry_transfer(self, transfer_id: str) -> None:
        if self.transfers is not None:
            self.submit(self.transfers.retry_transfer(transfer_id, resume=True))

    def refresh_discovery(self) -> None:
        if self.discovery is not None:
            self.submit(self.discovery.refresh_now())

    def ping_peer(self, device: Device) -> None:
        if self.transfers is None:
            self.bridge.ping_result.emit(device.id, False, "Network runtime not started")
            return

        async def _do_ping() -> None:
            try:
                assert self.transfers is not None
                rtt_ms, via_relay = await self.transfers.ping_peer(device)
                route = "via relay" if via_relay else "direct"
                self.bridge.ping_result.emit(device.id, True, f"Pong • {rtt_ms:.1f} ms ({route})")
            except Exception as exc:
                self.bridge.ping_result.emit(device.id, False, f"Ping failed: {exc}")

        self.submit(_do_ping())

    def scan_missing_devices(self) -> None:
        """Actively scan local Wi-Fi/LAN /24 subnets + saved IPs via unicast UDP & TCP TLS probe."""
        if self.discovery is None or self.transfers is None:
            return
        if getattr(self, "_scan_running", False):
            return

        async def _do_scan() -> None:
            import ipaddress
            import socket
            from windows.discovery.interfaces import list_active_interfaces

            self._scan_running = True
            self.bridge.scan_status_changed.emit(True, "Scanning Wi-Fi / LAN...")
            try:
                if self.discovery is not None:
                    await self.discovery.refresh_now()

                local_ips: set[str] = set()
                candidate_hosts: list[str] = []
                seen_hosts: set[str] = set()

                def _add_host(ip_str: str) -> None:
                    if not ip_str or ip_str in seen_hosts or ip_str in local_ips or ip_str.startswith("127.") or ":" in ip_str:
                        return
                    seen_hosts.add(ip_str)
                    candidate_hosts.append(ip_str)

                ifaces = list_active_interfaces(include_loopback=False)
                for iface in ifaces:
                    for ip in iface.ipv4_addresses:
                        local_ips.add(ip)

                # 1. Previously known device IPs from DB + cross-subnet gossiped peers (highest priority)
                saved_ports: dict[str, int] = {}
                if self.discovery is not None:
                    for g_host, g_port in self.discovery.get_gossip_candidates():
                        _add_host(g_host)
                        if g_port > 0:
                            saved_ports[g_host] = g_port
                for dev in self.repo.list_devices():
                    if dev.network_address:
                        _add_host(dev.network_address)
                        if dev.port and dev.port > 0:
                            saved_ports[dev.network_address] = dev.port

                # 2. All .1..254 hosts in active private /24 LAN subnets
                scanned_prefixes: set[str] = set()
                for iface in ifaces:
                    for ip in iface.ipv4_addresses:
                        try:
                            ip_obj = ipaddress.IPv4Address(ip)
                        except ValueError:
                            continue
                        if not ip_obj.is_private:
                            continue
                        prefix = ".".join(ip.split(".")[:3])
                        if prefix in scanned_prefixes:
                            continue
                        scanned_prefixes.add(prefix)
                        for last in range(1, 255):
                            _add_host(f"{prefix}.{last}")

                # 3. Blast direct unicast UDP PROBE to all candidates
                if self.discovery is not None and self.discovery._udp is not None and candidate_hosts:
                    self.discovery._udp.send_unicast_probes(candidate_hosts)

                # 4. Bounded parallel TCP port probe + TLS HELLO for routers that block ALL UDP
                sem = asyncio.Semaphore(48)
                tcp_port_default = self.config.tcp_port or 47890
                found_tcp: list[tuple[str, int]] = []

                async def _probe_tcp(host: str) -> None:
                    port = saved_ports.get(host, tcp_port_default)
                    async with sem:
                        try:
                            _, writer = await asyncio.wait_for(
                                asyncio.open_connection(host, port),
                                timeout=0.35,
                            )
                            writer.close()
                            try:
                                await asyncio.wait_for(writer.wait_closed(), timeout=0.2)
                            except Exception:
                                pass
                            found_tcp.append((host, port))
                        except Exception:
                            pass

                if candidate_hosts:
                    await asyncio.gather(*(_probe_tcp(h) for h in candidate_hosts), return_exceptions=True)

                for host, port in found_tcp:
                    try:
                        if self.transfers is not None:
                            await self.transfers.connect_remote_peer(host, port)
                    except Exception:
                        pass

                online_now = sum(1 for d in self.repo.list_devices() if d.connection_status == "online")
                self.bridge.scan_status_changed.emit(False, f"Scan done • {online_now} online")
            except Exception as exc:
                logger.warning("LAN scan failed: %s", exc)
                self.bridge.scan_status_changed.emit(False, "Scan failed")
            finally:
                self._scan_running = False

        self.submit(_do_scan())

    def apply_settings(self, config: AppConfig) -> None:
        self.config = config
        if self.transfers is not None:
            self.transfers.device_name = config.device_name
            self.transfers.user_bio = config.user_bio
            self.transfers.auto_accept_trusted = config.auto_accept_trusted
            self.transfers.ask_before_receiving = config.ask_before_receiving
            self.transfers.verify_sha256 = config.verify_sha256
            self.transfers.chunk_size_bytes = config.chunk_size_bytes
        if self.discovery is not None:
            self.discovery.update_profile(
                device_name=config.device_name,
                preferred_interface=config.preferred_interface,
            )
            if config.auto_discovery:
                self.submit(self.discovery.start())
                self.submit(self.discovery.refresh_now())
            else:
                self.submit(self.discovery.stop())
