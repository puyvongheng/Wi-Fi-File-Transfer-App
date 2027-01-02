"""UDP multicast (239.255.77.88) and broadcast fallback discovery for KOY SHARE."""

from __future__ import annotations

import asyncio
import logging
import socket
import struct
from typing import Callable

from windows.database.models import Device, now_ms
from windows.discovery.interfaces import get_all_broadcast_targets, list_active_interfaces
from windows.network.protocol import (
    DISCOVERY_MULTICAST_IPV4,
    BeaconType,
    ProtocolError,
    decode_udp_beacon,
    encode_udp_beacon,
)

logger = logging.getLogger("koyshare.discovery.udp")

PeerCallback = Callable[[Device], None]
PeerRemovedCallback = Callable[[str], None]
GossipPeerCallback = Callable[[dict, str, int], None]
MetadataProvider = Callable[[], dict]


class _UdpDiscoveryProtocol(asyncio.DatagramProtocol):
    def __init__(self, owner: "UdpDiscoveryFallback") -> None:
        self.owner = owner

    def datagram_received(self, data: bytes, addr: tuple[str, int]) -> None:
        self.owner._on_datagram(data, addr)

    def error_received(self, exc: Exception) -> None:
        logger.debug("UDP discovery socket error: %s", exc)


class UdpDiscoveryFallback:
    """Sends periodic ANNOUNCE beacons and responds to PROBE packets over UDP."""

    def __init__(
        self,
        local_device_id: str,
        udp_port: int,
        metadata_provider: MetadataProvider,
        on_device_found: PeerCallback,
        on_device_removed: PeerRemovedCallback,
        on_gossip_peer: GossipPeerCallback | None = None,
        announce_interval_s: float = 3.0,
        enable_loopback: bool = False,
    ) -> None:
        self.local_device_id = local_device_id
        self.udp_port = udp_port
        self.metadata_provider = metadata_provider
        self.on_device_found = on_device_found
        self.on_device_removed = on_device_removed
        self.on_gossip_peer = on_gossip_peer
        self.announce_interval_s = announce_interval_s
        self.enable_loopback = enable_loopback

        self._transport: asyncio.DatagramTransport | None = None
        self._announce_task: asyncio.Task | None = None
        self._running = False
        self._multicast_joined = False
        self._known_peer_addrs: dict[str, tuple[str, int]] = {}
        self._gossip_probed_hosts: dict[str, float] = {}
        self._gossip_endpoints: dict[str, int] = {}

    async def start(self) -> None:
        if self._running:
            return
        self._running = True
        loop = asyncio.get_running_loop()

        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        except OSError:
            pass
        try:
            sock.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_TTL, 2)
            sock.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_LOOP, 1 if self.enable_loopback else 0)
        except OSError:
            pass

        sock.bind(("0.0.0.0", self.udp_port))
        # Join multicast on EVERY active non-loopback IPv4 interface (fixes multi-NIC Windows PCs)
        joined_any = False
        if not self.enable_loopback:
            for iface in list_active_interfaces(include_loopback=False):
                for ip in iface.ipv4_addresses:
                    try:
                        mreq = struct.pack("4s4s", socket.inet_aton(DISCOVERY_MULTICAST_IPV4), socket.inet_aton(ip))
                        sock.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, mreq)
                        joined_any = True
                    except OSError:
                        continue
        if not joined_any or self.enable_loopback:
            try:
                mreq = struct.pack("4sL", socket.inet_aton(DISCOVERY_MULTICAST_IPV4), socket.INADDR_ANY)
                sock.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, mreq)
                joined_any = True
            except OSError as exc:
                logger.debug("Could not join multicast group %s: %s (broadcast still active)", DISCOVERY_MULTICAST_IPV4, exc)
        self._multicast_joined = joined_any

        sock.setblocking(False)
        self._transport, _ = await loop.create_datagram_endpoint(
            lambda: _UdpDiscoveryProtocol(self), sock=sock
        )
        self._announce_task = asyncio.create_task(self._announce_loop(), name="koy-udp-announce")
        await self.send_probe()
        logger.info("UDP fallback discovery listening on port %d (mcast=%s)", self.udp_port, self._multicast_joined)

    async def stop(self) -> None:
        if not self._running:
            return
        self._running = False
        try:
            self._broadcast_packet(BeaconType.BYE)
            # Yield briefly so the OS flushes the BYE datagram before socket close.
            await asyncio.sleep(0.05)
        except Exception:
            pass
        if self._announce_task is not None:
            self._announce_task.cancel()
            try:
                await self._announce_task
            except asyncio.CancelledError:
                pass
            self._announce_task = None
        if self._transport is not None:
            self._transport.close()
            self._transport = None
            await asyncio.sleep(0.05)
        self._known_peer_addrs.clear()

    async def send_probe(self) -> None:
        self._broadcast_packet(BeaconType.PROBE)
        self._broadcast_packet(BeaconType.ANNOUNCE)

    def register_known_peer(self, device_id: str, host: str) -> None:
        """Remember a peer discovered via mDNS or TCP/TLS so unicast UDP beacons reach it."""
        if not device_id or device_id == self.local_device_id or not host or host.startswith("127.") or ":" in host:
            return
        self._known_peer_addrs.setdefault(device_id, (host, self.udp_port))

    def get_gossip_endpoints(self) -> list[tuple[str, int]]:
        """Return recently gossiped (host, tcp_port) pairs learned from LAN peers."""
        return list(self._gossip_endpoints.items())

    def send_unicast_probes(self, hosts: list[str]) -> None:
        """Send direct unicast UDP PROBE packets to a list of LAN IPv4 addresses."""
        if self._transport is None or not hosts:
            return
        packet = encode_udp_beacon(BeaconType.PROBE, self.metadata_provider())
        for host in hosts:
            try:
                self._transport.sendto(packet, (host, self.udp_port))
            except OSError:
                continue

    async def _announce_loop(self) -> None:
        while self._running:
            try:
                self._broadcast_packet(BeaconType.ANNOUNCE)
            except Exception as exc:
                logger.debug("UDP announce error: %s", exc)
            await asyncio.sleep(self.announce_interval_s)

    def _broadcast_packet(self, btype: BeaconType) -> None:
        if self._transport is None:
            return
        meta = self.metadata_provider()
        packet = encode_udp_beacon(btype, meta)
        raw_sock = self._transport.get_extra_info("socket")
        # Send multicast out EVERY active IPv4 interface on multi-NIC Windows PCs
        mcast_sent = False
        if not self.enable_loopback and raw_sock is not None:
            for iface in list_active_interfaces(include_loopback=False):
                for ip in iface.ipv4_addresses:
                    try:
                        raw_sock.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_IF, socket.inet_aton(ip))
                        self._transport.sendto(packet, (DISCOVERY_MULTICAST_IPV4, self.udp_port))
                        mcast_sent = True
                    except OSError:
                        continue
        if not mcast_sent:
            try:
                self._transport.sendto(packet, (DISCOVERY_MULTICAST_IPV4, self.udp_port))
            except OSError:
                pass

        targets = get_all_broadcast_targets(include_loopback=self.enable_loopback)
        seen: set[tuple[str, int]] = {(DISCOVERY_MULTICAST_IPV4, self.udp_port)}
        for target in targets:
            dest = (target, self.udp_port)
            if dest in seen:
                continue
            seen.add(dest)
            try:
                self._transport.sendto(packet, dest)
            except OSError:
                continue
        # Also send direct unicast to every known LAN peer (bypasses router 2.4GHz/5GHz multicast drops)
        if btype == BeaconType.BYE or not self.enable_loopback:
            for dest in list(self._known_peer_addrs.values()):
                if dest not in seen:
                    seen.add(dest)
                    try:
                        self._transport.sendto(packet, dest)
                    except OSError:
                        continue

    def _on_datagram(self, data: bytes, addr: tuple[str, int]) -> None:
        try:
            btype, payload = decode_udp_beacon(data)
        except ProtocolError:
            return

        dev_id = str(payload.get("id", ""))
        if not dev_id or dev_id == self.local_device_id:
            return

        if btype == BeaconType.BYE:
            self._known_peer_addrs.pop(dev_id, None)
            self.on_device_removed(dev_id)
            return

        is_new_peer = dev_id not in self._known_peer_addrs
        self._known_peer_addrs[dev_id] = addr

        caps = payload.get("caps", [])
        device = Device(
            id=dev_id,
            device_name=str(payload.get("name") or f"Device-{dev_id[:6]}"),
            device_type=str(payload.get("type", "unknown")),
            operating_system=str(payload.get("os", "unknown")),
            os_version=str(payload.get("osv", "")),
            network_address=str(addr[0]),
            port=int(payload.get("port", 47890)),
            quic_port=int(payload.get("qport", 0) or 0),
            public_identity=str(payload.get("fp", "")),
            last_seen=now_ms(),
            connection_status="online",
            storage_free_bytes=int(payload.get("storage_free_bytes", 0) or 0),
            storage_total_bytes=int(payload.get("storage_total_bytes", 0) or 0),
            capabilities=",".join(caps) if isinstance(caps, list) else str(caps),
            discovery_source="udp",
        )
        self.on_device_found(device)

        # Reply via direct unicast on PROBE *or* first sight of a new LAN peer's ANNOUNCE
        if (btype == BeaconType.PROBE or (is_new_peer and not self.enable_loopback)) and self._transport is not None:
            try:
                reply = encode_udp_beacon(BeaconType.ANNOUNCE, self.metadata_provider())
                self._transport.sendto(reply, addr)
            except OSError:
                pass

        # Peer-gossip: if sender knows other LAN peers we haven't heard from, unicast PROBE them directly
        # and notify the runtime so it can attempt TCP/TLS fallback or activate Bridge Relay if isolated.
        if not self.enable_loopback and self._transport is not None:
            bridge_host = str(addr[0])
            bridge_rport = int(payload.get("rport", 0) or 0)
            gossip_candidates: list[dict] = []
            raw_endpoints = payload.get("peer_endpoints")
            if isinstance(raw_endpoints, list):
                for entry in raw_endpoints[:16]:
                    if isinstance(entry, dict):
                        eid = str(entry.get("id") or "")
                        if eid and eid == self.local_device_id:
                            continue
                        h = str(entry.get("host") or "").strip()
                        p = int(entry.get("port") or 47890)
                        if h:
                            gossip_candidates.append(
                                {
                                    "id": eid,
                                    "name": str(entry.get("name") or ""),
                                    "type": str(entry.get("type") or "unknown"),
                                    "os": str(entry.get("os") or "unknown"),
                                    "osv": str(entry.get("osv") or ""),
                                    "host": h,
                                    "port": p,
                                    "fp": str(entry.get("fp") or ""),
                                }
                            )
            gossip_peers = payload.get("peers")
            if isinstance(gossip_peers, list):
                existing_h = {c["host"] for c in gossip_candidates}
                for host in gossip_peers[:16]:
                    h = str(host or "").strip()
                    if h and h not in existing_h:
                        gossip_candidates.append({"id": "", "host": h, "port": 47890})
                        existing_h.add(h)

            if gossip_candidates:
                known_hosts = {a[0] for a in self._known_peer_addrs.values()}
                local_ips = {ip for iface in list_active_interfaces(include_loopback=True) for ip in iface.ipv4_addresses}
                now_t = asyncio.get_running_loop().time()
                probe_pkt: bytes | None = None
                for cand in gossip_candidates:
                    h = str(cand.get("host") or "")
                    tcp_port = int(cand.get("port") or 47890)
                    if not h or h in local_ips or h.startswith("127.") or ":" in h:
                        continue
                    self._gossip_endpoints[h] = tcp_port
                    if h in known_hosts:
                        continue
                    if now_t - self._gossip_probed_hosts.get(h, 0.0) >= 10.0:
                        self._gossip_probed_hosts[h] = now_t
                        if probe_pkt is None:
                            probe_pkt = encode_udp_beacon(BeaconType.PROBE, self.metadata_provider())
                        try:
                            self._transport.sendto(probe_pkt, (h, self.udp_port))
                        except OSError:
                            pass
                    if self.on_gossip_peer is not None:
                        try:
                            self.on_gossip_peer(cand, bridge_host, bridge_rport)
                        except Exception:
                            pass
