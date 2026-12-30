"""Automated tests for DiscoveryManager (UDP fallback, stale timeout, offline, recovery)."""

from __future__ import annotations

import asyncio
import socket
import time

import pytest

from windows.database.models import Device
from windows.discovery.manager import DiscoveryManager


def _pick_free_udp_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        s.bind(("0.0.0.0", 0))
        return int(s.getsockname()[1])


@pytest.mark.asyncio
async def test_two_peers_discover_each_other_and_go_offline_on_stop() -> None:
    port = _pick_free_udp_port()
    events_a: list[Device] = []
    events_b: list[Device] = []

    peer_a = DiscoveryManager(
        local_device_id="peer-a-0001",
        device_name="Alpha-PC",
        device_type="desktop",
        os_name="windows",
        os_version="11",
        tcp_port=47890,
        quic_port=0,
        fingerprint="a" * 64,
        udp_port=port,
        announce_interval_s=0.4,
        stale_timeout_s=1.2,
        enable_mdns=False,
        enable_udp_loopback=True,
        on_device_updated=events_a.append,
    )
    peer_b = DiscoveryManager(
        local_device_id="peer-b-0002",
        device_name="Beta-Phone",
        device_type="phone",
        os_name="android",
        os_version="14",
        tcp_port=47895,
        quic_port=0,
        fingerprint="b" * 64,
        udp_port=port,
        announce_interval_s=0.4,
        stale_timeout_s=1.2,
        enable_mdns=False,
        enable_udp_loopback=True,
        on_device_updated=events_b.append,
    )

    t0 = time.perf_counter()
    await peer_a.start()
    await peer_b.start()
    try:
        deadline = time.perf_counter() + 4.0
        while time.perf_counter() < deadline:
            if peer_a.get_device("peer-b-0002") and peer_b.get_device("peer-a-0001"):
                break
            await asyncio.sleep(0.05)
        latency_ms = (time.perf_counter() - t0) * 1000.0
        assert latency_ms < 4000.0

        dev_b = peer_a.get_device("peer-b-0002")
        dev_a = peer_b.get_device("peer-a-0001")
        assert dev_b is not None and dev_b.device_name == "Beta-Phone" and dev_b.connection_status == "online"
        assert dev_a is not None and dev_a.device_name == "Alpha-PC" and dev_a.connection_status == "online"
        assert peer_a.get_device("peer-a-0001") is None  # self-filtered

        # Stopping peer_b sends BYE packet -> peer_a marks offline
        await peer_b.stop()
        await asyncio.sleep(0.3)
        dev_b_after = peer_a.get_device("peer-b-0002")
        assert dev_b_after is not None and dev_b_after.connection_status == "offline"
    finally:
        await peer_b.stop()
        await peer_a.stop()


@pytest.mark.asyncio
async def test_stale_device_timeout_and_reconnect_recovery() -> None:
    port = _pick_free_udp_port()
    peer_a = DiscoveryManager(
        local_device_id="stale-a-0001",
        device_name="Watcher",
        device_type="desktop",
        os_name="windows",
        os_version="11",
        tcp_port=47890,
        quic_port=0,
        fingerprint="c" * 64,
        udp_port=port,
        announce_interval_s=0.3,
        stale_timeout_s=0.9,
        enable_mdns=False,
        enable_udp_loopback=True,
    )
    peer_b = DiscoveryManager(
        local_device_id="stale-b-0002",
        device_name="Roaming-Phone",
        device_type="phone",
        os_name="android",
        os_version="14",
        tcp_port=47896,
        quic_port=0,
        fingerprint="d" * 64,
        udp_port=port,
        announce_interval_s=0.3,
        stale_timeout_s=0.9,
        enable_mdns=False,
        enable_udp_loopback=True,
    )
    await peer_a.start()
    await peer_b.start()
    try:
        await asyncio.sleep(0.4)
        assert peer_a.get_device("stale-b-0002") is not None
        assert peer_a.get_device("stale-b-0002").connection_status == "online"

        # Simulate silent Wi-Fi drop (cancel announce task without sending BYE)
        if peer_b._udp and peer_b._udp._announce_task:
            peer_b._udp._announce_task.cancel()
        await asyncio.sleep(1.5)
        assert peer_a.get_device("stale-b-0002").connection_status == "offline"

        # Simulate reconnect recovery via refresh_now
        await peer_b.refresh_now()
        await asyncio.sleep(0.3)
        assert peer_a.get_device("stale-b-0002").connection_status == "online"
    finally:
        await peer_b.stop()
        await peer_a.stop()


@pytest.mark.asyncio
async def test_peer_gossip_endpoints_and_register_known_peer() -> None:
    from windows.network.protocol import BeaconType, encode_udp_beacon

    gossip_hints: list[tuple[dict, str, int]] = []
    mgr = DiscoveryManager(
        local_device_id="pc-local-0001",
        device_name="Desktop-PC",
        device_type="desktop",
        os_name="windows",
        os_version="11",
        tcp_port=47890,
        quic_port=0,
        fingerprint="e" * 64,
        relay_port=47893,
        udp_port=_pick_free_udp_port(),
        announce_interval_s=3.0,
        stale_timeout_s=12.0,
        enable_mdns=False,
        enable_udp_loopback=False,
        on_gossip_peer=lambda meta, bh, brp: gossip_hints.append((meta, bh, brp)),
    )
    await mgr.start()
    try:
        # 1. Register a TCP-discovered peer -> included in metadata peer_endpoints & peers
        honor = Device(
            id="honor-0003",
            device_name="HONOR LSA-AN00",
            device_type="phone",
            operating_system="android",
            os_version="14",
            network_address="192.168.50.88",
            port=47899,
            connection_status="online",
        )
        mgr.register_known_peer(honor)
        assert mgr.has_online_host("192.168.50.88")
        meta = mgr.build_metadata()
        assert meta["rport"] == 47893
        assert "192.168.50.88" in meta["peers"]
        assert any(ep["id"] == "honor-0003" and ep["host"] == "192.168.50.88" and ep["port"] == 47899 for ep in meta["peer_endpoints"])

        # 2. Simulate receiving a bridge peer's UDP ANNOUNCE advertising a cross-subnet peer_endpoint + rport
        bridge_pkt = encode_udp_beacon(
            BeaconType.ANNOUNCE,
            {
                "v": 1,
                "id": "vivo-bridge-0002",
                "name": "Vivo V2243A",
                "type": "phone",
                "os": "android",
                "osv": "16",
                "port": 47890,
                "rport": 47893,
                "fp": "f" * 16,
                "peers": ["10.158.171.248"],
                "peer_endpoints": [
                    {
                        "id": "honor-remote-0004",
                        "name": "HONOR 60",
                        "type": "phone",
                        "os": "android",
                        "osv": "14",
                        "host": "10.158.171.248",
                        "port": 47895,
                        "fp": "1" * 16,
                    },
                    {"id": "pc-local-0001", "host": "10.125.244.187", "port": 47890},
                ],
            },
        )
        assert mgr._udp is not None
        mgr._udp._on_datagram(bridge_pkt, ("10.125.244.197", 47891))
        assert any(m["host"] == "10.158.171.248" and m["port"] == 47895 and bh == "10.125.244.197" and brp == 47893 for m, bh, brp in gossip_hints)
        assert ("10.158.171.248", 47895) in mgr.get_gossip_candidates()
    finally:
        await mgr.stop()


@pytest.mark.asyncio
async def test_bridge_relay_end_to_end_tls_text_and_file(tmp_path) -> None:
    """Verify Computer -> Bridge Relay (Vivo) -> HONOR end-to-end TLS 1.3 messaging & file transfer."""
    import os
    from pathlib import Path
    from tests.transfer.test_single_and_multi_file import PeerFixture
    from windows.network.relay import TcpBridgeRelayServer

    pc = PeerFixture(tmp_path / "pc", "pc-bridge-a", "Computer")
    honor = PeerFixture(tmp_path / "honor", "honor-bridge-b", "HONOR-60")
    await pc.start()
    await honor.start()

    # Bridge relay knows HONOR's real listening address (127.0.0.1:honor.port)
    relay = TcpBridgeRelayServer(
        target_lookup=lambda did: ("127.0.0.1", honor.port) if did == "honor-bridge-b" else None,
        host="127.0.0.1",
        port=0,
    )
    relay_port = await relay.start()
    try:
        # PC thinks HONOR's direct IP is an unreachable RFC5737 test IP, routed via Bridge Relay!
        honor_via_relay = Device(
            id="honor-bridge-b",
            device_name="HONOR-60",
            device_type="phone",
            operating_system="android",
            os_version="14",
            network_address="198.51.100.248",
            port=47890,
            connection_status="online",
            discovery_source=f"relay:127.0.0.1:{relay_port}",
        )
        pc.manager.relay_route_provider = lambda did: ("127.0.0.1", relay_port) if did == "honor-bridge-b" else None

        # 1. Text message over Bridge Relay (end-to-end TLS 1.3)
        await pc.manager.send_text_message(honor_via_relay, "Hello HONOR via Vivo Bridge Relay!")
        await asyncio.sleep(0.15)
        msgs = honor.repo.list_messages("pc-bridge-a")
        assert len(msgs) == 1 and msgs[0].body == "Hello HONOR via Vivo Bridge Relay!"

        # 2. 2 MiB file transfer over Bridge Relay (end-to-end TLS 1.3 + SHA-256)
        payload = os.urandom(2 * 1024 * 1024 + 55)
        src = Path(tmp_path) / "relayed_video.bin"
        src.write_bytes(payload)
        tr = await pc.manager.send_paths(honor_via_relay, [src])
        assert tr.status == "completed"
        out = honor.dl_dir / "relayed_video.bin"
        assert out.exists() and out.read_bytes() == payload
    finally:
        await relay.stop()
        await pc.stop()
        await honor.stop()
