"""Unified DiscoveryManager coordinating mDNS, UDP fallback, stale timeouts, and Wi-Fi recovery."""

from __future__ import annotations

import asyncio
import logging
import time
from typing import Callable

from windows.database.models import Device, now_ms
from windows.discovery.interfaces import get_interface_fingerprint, get_storage_stats
from windows.discovery.mdns import MdnsDiscovery
from windows.discovery.udp_fallback import UdpDiscoveryFallback

logger = logging.getLogger("koyshare.discovery.manager")

DeviceChangedCallback = Callable[[Device], None]
GossipPeerCallback = Callable[[dict, str, int], None]


class DiscoveryManager:
    """Combines mDNS/DNS-SD and UDP fallback with deduplication and interface recovery."""

    def __init__(
        self,
        local_device_id: str,
        device_name: str,
        device_type: str,
        os_name: str,
        os_version: str,
        tcp_port: int,
        quic_port: int,
        fingerprint: str,
        relay_port: int = 0,
        udp_port: int = 47891,
        announce_interval_s: float = 3.0,
        stale_timeout_s: float = 12.0,
        preferred_interface: str = "auto",
        download_dir: str = "",
        enable_mdns: bool = True,
        enable_udp_loopback: bool = False,
        on_device_updated: DeviceChangedCallback | None = None,
        on_gossip_peer: GossipPeerCallback | None = None,
    ) -> None:
        self.local_device_id = local_device_id
        self.device_name = device_name
        self.device_type = device_type
        self.os_name = os_name
        self.os_version = os_version
        self.tcp_port = tcp_port
        self.quic_port = quic_port
        self.fingerprint = fingerprint
        self.relay_port = relay_port
        self.udp_port = udp_port
        self.announce_interval_s = announce_interval_s
        self.stale_timeout_s = stale_timeout_s
        self.preferred_interface = preferred_interface
        self.download_dir = download_dir
        self.enable_mdns = enable_mdns
        self.enable_udp_loopback = enable_udp_loopback
        self.on_device_updated = on_device_updated
        self.on_gossip_peer = on_gossip_peer

        self._devices: dict[str, Device] = {}
        self._relay_routes: dict[str, tuple[str, int]] = {}
        self._last_iface_fp: tuple[str, ...] = ()
        self._mdns: MdnsDiscovery | None = None
        self._udp: UdpDiscoveryFallback | None = None
        self._monitor_task: asyncio.Task | None = None
        self._loop: asyncio.AbstractEventLoop | None = None
        self._running = False

    def build_metadata(self) -> dict:
        free_b, total_b = get_storage_stats(self.download_dir or None)
        # Only gossip directly reachable peers (never re-gossip relayed peers to prevent loops)
        online_peers = [
            d
            for d in self._devices.values()
            if d.connection_status == "online"
            and d.network_address
            and not d.network_address.startswith("127.")
            and ":" not in d.network_address
            and not str(d.discovery_source or "").startswith("relay:")
        ]
        online_peer_ips = list(dict.fromkeys(d.network_address for d in online_peers))[:16]
        seen_ep: set[str] = set()
        peer_endpoints: list[dict] = []
        for d in online_peers:
            if d.network_address in seen_ep:
                continue
            seen_ep.add(d.network_address)
            peer_endpoints.append(
                {
                    "id": d.id,
                    "name": d.device_name,
                    "type": d.device_type,
                    "os": d.operating_system,
                    "osv": d.os_version,
                    "host": d.network_address,
                    "port": int(d.port or 47890),
                    "fp": d.public_identity[:16],
                }
            )
            if len(peer_endpoints) >= 16:
                break
        return {
            "v": 1,
            "id": self.local_device_id,
            "name": self.device_name,
            "type": self.device_type,
            "os": self.os_name,
            "osv": self.os_version,
            "port": self.tcp_port,
            "qport": self.quic_port,
            "rport": self.relay_port,
            "fp": self.fingerprint[:16],
            "caps": ["tcp", "tls13", "resume", "folder", "multidevice", "relay"],
            "storage_free_bytes": free_b,
            "storage_total_bytes": total_b,
            "peers": online_peer_ips,
            "peer_endpoints": peer_endpoints,
            "ts": now_ms(),
        }

    async def start(self) -> None:
        if self._running:
            return
        self._running = True
        self._loop = asyncio.get_running_loop()
        self._last_iface_fp = get_interface_fingerprint(self.preferred_interface)

        meta = self.build_metadata()
        if self.enable_mdns:
            self._mdns = MdnsDiscovery(
                local_device_id=self.local_device_id,
                on_device_found=self._threadsafe_on_found,
                on_device_removed=self._threadsafe_on_removed,
                preferred_interface=self.preferred_interface,
            )
            await asyncio.to_thread(self._mdns.start, meta)

        self._udp = UdpDiscoveryFallback(
            local_device_id=self.local_device_id,
            udp_port=self.udp_port,
            metadata_provider=self.build_metadata,
            on_device_found=self._on_device_found,
            on_device_removed=self._on_device_removed,
            on_gossip_peer=self.on_gossip_peer,
            announce_interval_s=self.announce_interval_s,
            enable_loopback=self.enable_udp_loopback,
        )
        await self._udp.start()
        self._monitor_task = asyncio.create_task(self._monitor_loop(), name="koy-discovery-monitor")

    async def stop(self) -> None:
        if not self._running:
            return
        self._running = False
        if self._monitor_task is not None:
            self._monitor_task.cancel()
            try:
                await self._monitor_task
            except asyncio.CancelledError:
                pass
            self._monitor_task = None
        if self._udp is not None:
            await self._udp.stop()
            self._udp = None
        if self._mdns is not None:
            await asyncio.to_thread(self._mdns.stop)
            self._mdns = None

    async def refresh_now(self) -> None:
        """Force immediate re-announcement and probe (used after settings change or reconnect)."""
        meta = self.build_metadata()
        if self._mdns is not None:
            await asyncio.to_thread(self._mdns.refresh, meta)
        if self._udp is not None:
            await self._udp.send_probe()

    def update_profile(
        self,
        device_name: str | None = None,
        tcp_port: int | None = None,
        preferred_interface: str | None = None,
    ) -> None:
        if device_name is not None:
            self.device_name = device_name
        if tcp_port is not None:
            self.tcp_port = tcp_port
        if preferred_interface is not None:
            self.preferred_interface = preferred_interface

    def get_online_devices(self) -> list[Device]:
        return [d for d in self._devices.values() if d.connection_status == "online"]

    def get_device(self, device_id: str) -> Device | None:
        return self._devices.get(device_id)

    def register_known_peer(self, device: Device) -> None:
        """Feed a TCP/TLS-discovered peer into DiscoveryManager + UDP unicast/gossip tables."""
        if not device.id or device.id == self.local_device_id:
            return
        existing = self._devices.get(device.id)
        if existing is not None:
            device.trust_status = existing.trust_status
            if not device.storage_total_bytes and existing.storage_total_bytes:
                device.storage_total_bytes = existing.storage_total_bytes
                device.storage_free_bytes = existing.storage_free_bytes
        device.connection_status = "online"
        device.last_seen = now_ms()
        self._devices[device.id] = device
        if self._udp is not None and device.network_address:
            self._udp.register_known_peer(device.id, device.network_address)

    def has_online_host(self, host: str) -> bool:
        return any(d.connection_status == "online" and d.network_address == host for d in self._devices.values())

    def get_gossip_candidates(self) -> list[tuple[str, int]]:
        if self._udp is None:
            return []
        return self._udp.get_gossip_endpoints()

    def get_direct_target(self, device_id: str) -> tuple[str, int] | None:
        """Look up a directly reachable online peer (used by TcpBridgeRelayServer allowlist)."""
        dev = self._devices.get(device_id)
        if dev is None or dev.connection_status != "online" or not dev.network_address:
            return None
        if str(dev.discovery_source or "").startswith("relay:"):
            return None
        return (dev.network_address, int(dev.port or 47890))

    def get_relay_route(self, device_id: str) -> tuple[str, int] | None:
        return self._relay_routes.get(device_id)

    def is_online_direct(self, device_id: str) -> bool:
        dev = self._devices.get(device_id)
        return (
            dev is not None
            and dev.connection_status == "online"
            and not str(dev.discovery_source or "").startswith("relay:")
        )

    def register_relayed_peer(self, device: Device, bridge_host: str, bridge_rport: int) -> None:
        """Register or refresh a peer reachable through an online Bridge Relay device."""
        if not device.id or device.id == self.local_device_id:
            return
        existing = self._devices.get(device.id)
        if existing is not None and existing.connection_status == "online" and not str(existing.discovery_source or "").startswith("relay:"):
            return  # Direct LAN route takes priority
        if existing is not None:
            device.trust_status = existing.trust_status
            if len(existing.public_identity) == 64 and len(device.public_identity) < 64:
                device.public_identity = existing.public_identity
            if not device.storage_total_bytes and existing.storage_total_bytes:
                device.storage_total_bytes = existing.storage_total_bytes
                device.storage_free_bytes = existing.storage_free_bytes
            device.active_transfer_status = existing.active_transfer_status
        device.connection_status = "online"
        device.discovery_source = f"relay:{bridge_host}:{bridge_rport}"
        device.last_seen = now_ms()
        self._relay_routes[device.id] = (bridge_host, bridge_rport)
        self._devices[device.id] = device
        if self.on_device_updated is not None:
            self.on_device_updated(device)

    def _threadsafe_on_found(self, device: Device) -> None:
        if self._loop and self._running:
            self._loop.call_soon_threadsafe(self._on_device_found, device)

    def _threadsafe_on_removed(self, device_id: str) -> None:
        if self._loop and self._running:
            self._loop.call_soon_threadsafe(self._on_device_removed, device_id)

    def _on_device_found(self, incoming: Device) -> None:
        if incoming.id == self.local_device_id:
            return
        existing = self._devices.get(incoming.id)
        if existing is not None:
            incoming.trust_status = existing.trust_status
            if len(existing.public_identity) == 64 and len(incoming.public_identity) < 64:
                incoming.public_identity = existing.public_identity
            if not incoming.storage_total_bytes and existing.storage_total_bytes:
                incoming.storage_total_bytes = existing.storage_total_bytes
                incoming.storage_free_bytes = existing.storage_free_bytes
            incoming.active_transfer_status = existing.active_transfer_status
        incoming.connection_status = "online"
        incoming.last_seen = now_ms()
        self._relay_routes.pop(incoming.id, None)  # Direct discovery supersedes relay
        self._devices[incoming.id] = incoming
        if self.on_device_updated is not None:
            self.on_device_updated(incoming)

    def _on_device_removed(self, device_id: str) -> None:
        existing = self._devices.get(device_id)
        if existing is None or existing.connection_status == "offline":
            return
        existing.connection_status = "offline"
        if self.on_device_updated is not None:
            self.on_device_updated(existing)

    async def _monitor_loop(self) -> None:
        check_interval = min(2.0, max(0.25, self.stale_timeout_s / 4.0))
        while self._running:
            await asyncio.sleep(check_interval)
            now = now_ms()
            stale_ms = int(self.stale_timeout_s * 1000)

            for dev in list(self._devices.values()):
                if dev.connection_status == "online" and (now - dev.last_seen) > stale_ms:
                    dev.connection_status = "offline"
                    logger.debug("Device %s (%s) marked offline (stale).", dev.device_name, dev.id[:8])
                    if self.on_device_updated is not None:
                        self.on_device_updated(dev)

            # Detect Wi-Fi / LAN interface changes and auto-recover discovery
            cur_fp = get_interface_fingerprint(self.preferred_interface)
            if cur_fp != self._last_iface_fp:
                logger.info("Network interface change detected (%s -> %s); recovering discovery.", self._last_iface_fp, cur_fp)
                self._last_iface_fp = cur_fp
                await self.refresh_now()
