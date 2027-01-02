"""Tests for Online/WAN mode: adaptive video quality, encrypted UDP media, remote peer connect, and UDP calls."""

from __future__ import annotations

import asyncio
import os
from pathlib import Path

import pytest
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from windows.call.adaptive import (
    AdaptiveMediaController,
    PROFILE_240P6,
    PROFILE_360P12,
    PROFILE_480P20,
    PROFILE_720P30,
    PROFILE_AUDIO_ONLY,
)
from windows.call.session import CallManager
from windows.call.udp_media import (
    KIND_AUDIO,
    UdpMediaChannel,
    decrypt_udp_packet,
    encrypt_udp_packet,
)
from windows.database.models import Device
from windows.database.repository import DatabaseRepository
from windows.network.security import load_or_create_identity
from windows.network.server import KoyShareServer
from windows.transfer.manager import TransferManager


def test_adaptive_controller_downgrade_hysteresis_and_manual_lock() -> None:
    ctrl_wan = AdaptiveMediaController(network_mode="online", quality_mode="auto")
    assert ctrl_wan.current_profile == PROFILE_480P20

    # Fast downgrade on high RTT / loss
    assert ctrl_wan.update_metrics(rtt_ms=180.0, loss_pct=1.0) == PROFILE_360P12
    assert ctrl_wan.update_metrics(rtt_ms=400.0, loss_pct=2.0) == PROFILE_240P6

    # Upgrade requires 3 consecutive healthy windows
    assert ctrl_wan.update_metrics(rtt_ms=25.0, loss_pct=0.0) == PROFILE_240P6
    assert ctrl_wan.update_metrics(rtt_ms=25.0, loss_pct=0.0) == PROFILE_240P6
    assert ctrl_wan.update_metrics(rtt_ms=25.0, loss_pct=0.0) == PROFILE_360P12

    # Manual lock overrides adaptation
    ctrl_wan.set_quality_mode("720p30")
    assert ctrl_wan.current_profile == PROFILE_720P30
    assert ctrl_wan.update_metrics(rtt_ms=500.0, loss_pct=25.0) == PROFILE_720P30

    ctrl_wan.set_quality_mode("audio_only")
    assert ctrl_wan.current_profile == PROFILE_AUDIO_ONLY
    assert ctrl_wan.current_profile.video_enabled is False


def test_udp_packet_encryption_and_tamper_rejection() -> None:
    key = os.urandom(32)
    aes = AESGCM(key)
    salt = os.urandom(4)
    raw = encrypt_udp_packet(aes, salt, KIND_AUDIO, seq=7, payload=b"hello-pcm")
    decoded = decrypt_udp_packet(aes, raw)
    assert decoded is not None
    assert decoded.kind == KIND_AUDIO
    assert decoded.seq == 7
    assert decoded.payload == b"hello-pcm"

    # Flip one bit in header (AAD) -> must fail authentication
    tampered = bytearray(raw)
    tampered[2] ^= 0x01
    assert decrypt_udp_packet(aes, bytes(tampered)) is None

    # Wrong key -> must fail authentication
    assert decrypt_udp_packet(AESGCM(os.urandom(32)), raw) is None


async def test_udp_media_channel_audio_fragmented_video_and_probe() -> None:
    key = os.urandom(32)
    rx_audio: list[bytes] = []
    rx_video: list[tuple[int, int, int, bytes]] = []

    ch_a = UdpMediaChannel(key=key, local_port=0)
    ch_b = UdpMediaChannel(
        key=key,
        local_port=0,
        on_audio=rx_audio.append,
        on_video=lambda s, w, h, j: rx_video.append((s, w, h, j)),
    )
    try:
        pa = await ch_a.start()
        pb = await ch_b.start()
        ch_a.set_peer("127.0.0.1", pb)
        ch_b.set_peer("127.0.0.1", pa)

        ch_a.send_probe()
        ch_a.send_audio(b"\x01\x02" * 64)
        fake_jpeg = b"\xff\xd8\xff" + (os.urandom(25_000)) + b"\xff\xd9"
        assert ch_a.send_video(source=1, width=1280, height=720, jpeg_bytes=fake_jpeg)

        await asyncio.sleep(0.25)
        assert rx_audio == [b"\x01\x02" * 64]
        assert len(rx_video) == 1
        assert rx_video[0][0] == 1
        assert rx_video[0][1] == 1280
        assert rx_video[0][2] == 720
        assert rx_video[0][3] == fake_jpeg

        active_a, rtt_a, loss_a = ch_a.get_stats()
        assert active_a is True
        assert rtt_a >= 0.0
        assert loss_a == 0.0
    finally:
        ch_a.close()
        ch_b.close()
        await asyncio.sleep(0.05)


async def test_connect_remote_peer_and_online_udp_call(tmp_path: Path) -> None:
    def _make_peer(name: str, dev_id: str):
        base = tmp_path / name
        repo = DatabaseRepository(base / "db.sqlite")
        ident = load_or_create_identity(base / "id", dev_id, name)
        tm = TransferManager(
            local_device_id=dev_id,
            device_name=name,
            device_type="laptop",
            os_name="windows",
            os_version="11",
            identity=ident,
            repo=repo,
            download_dir_provider=lambda: base / "dl",
            tcp_port_provider=lambda: 0,
            max_simultaneous=2,
            chunk_size_bytes=128 * 1024,
            auto_accept_trusted=True,
            ask_before_receiving=False,
        )
        return repo, ident, tm

    repo_a, ident_a, tm_a = _make_peer("PC-Alpha", "wan-alpha-01")
    repo_b, ident_b, tm_b = _make_peer("PC-Beta", "wan-beta-02")

    events_a: list[tuple[str, object]] = []
    events_b: list[tuple[str, object]] = []
    cm_a = CallManager(
        tm_a._connect_and_hello,
        on_event=lambda t, p: events_a.append((t, p)),
        network_mode_provider=lambda: "online",
        quality_mode_provider=lambda: "auto",
        prefer_udp_provider=lambda: True,
        udp_port_provider=lambda: 0,
    )
    cm_b = CallManager(
        tm_b._connect_and_hello,
        on_event=lambda t, p: events_b.append((t, p)),
        network_mode_provider=lambda: "online",
        quality_mode_provider=lambda: "auto",
        prefer_udp_provider=lambda: True,
        udp_port_provider=lambda: 0,
    )
    tm_b.on_call_invite = cm_b.handle_incoming_call

    srv_b = KoyShareServer(ident_b, tm_b.handle_incoming_connection, host="127.0.0.1", port=0)
    port_b = await srv_b.start()
    try:
        # 1. Connect by explicit IP:Port (Virtual IP / WAN simulation)
        discovered, rtt_ms = await tm_a.connect_remote_peer("127.0.0.1", port_b)
        assert discovered.id == "wan-beta-02"
        assert discovered.device_name == "PC-Beta"
        assert discovered.connection_status == "online"
        assert discovered.public_identity == ident_b.fingerprint
        assert rtt_ms >= 0.0

        # 2. Place online video call with UDP media negotiation
        call_task = asyncio.create_task(cm_a.start_call(discovered, mode="video"))
        await asyncio.sleep(0.35)
        assert cm_a.active_session is not None
        assert cm_b.active_session is not None
        assert cm_a.active_session.network_mode == "online"

        sample_pcm = b"\x11\x22" * 80
        sample_jpeg = b"\xff\xd8\xff\xe0" + b"X" * 3000 + b"\xff\xd9"
        cm_a.active_session.enqueue_audio(sample_pcm)
        cm_a.active_session.enqueue_video(1, 854, 480, sample_jpeg)
        await asyncio.sleep(0.3)

        assert any(t == "call_audio" and p[1] == sample_pcm for t, p in events_b)
        assert any(t == "call_video" and p[4] == sample_jpeg for t, p in events_b)

        await cm_a.active_session.end("test done")
        await asyncio.wait_for(call_task, timeout=5.0)
    finally:
        if cm_b.active_session is not None:
            await cm_b.active_session.end("cleanup")
        await asyncio.sleep(0.08)
        await srv_b.stop()
        repo_a.close()
        repo_b.close()
