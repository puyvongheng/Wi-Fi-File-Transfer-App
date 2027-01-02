"""Automated tests for KSP/1.0 voice notes, voice/video calls, camera & screen streaming over TLS 1.3."""

from __future__ import annotations

import asyncio
from pathlib import Path

import pytest

from tests.transfer.test_single_and_multi_file import PeerFixture
from windows.call.media_io import get_wav_duration_seconds, write_wav_pcm16
from windows.call.session import CallManager
from windows.network.protocol import VIDEO_SOURCE_CAMERA, VIDEO_SOURCE_SCREEN
from windows.transfer.scanner import compute_file_sha256


@pytest.mark.asyncio
async def test_live_call_audio_camera_screen_and_hangup(tmp_path: Path) -> None:
    caller = PeerFixture(tmp_path / "caller", "call-a", "CallerPC")
    callee = PeerFixture(tmp_path / "callee", "call-b", "CalleePhone")

    caller_events: list[tuple[str, object]] = []
    callee_events: list[tuple[str, object]] = []
    callee_connected = asyncio.Event()
    caller_connected = asyncio.Event()

    def on_caller_ev(ev: str, payload: object) -> None:
        caller_events.append((ev, payload))
        if ev == "call_connected":
            caller_connected.set()

    def on_callee_ev(ev: str, payload: object) -> None:
        callee_events.append((ev, payload))
        if ev == "call_connected":
            callee_connected.set()

    async def auto_accept(call_id: str, sender, mode: str) -> bool:
        return True

    caller_mgr = CallManager(caller.manager._connect_and_hello, on_event=on_caller_ev)
    callee_mgr = CallManager(callee.manager._connect_and_hello, on_approval_needed=auto_accept, on_event=on_callee_ev)
    callee.manager.on_call_invite = callee_mgr.handle_incoming_call

    await caller.start()
    await callee.start()
    try:
        call_task = asyncio.create_task(caller_mgr.start_call(callee.as_device(), mode="video"))
        await asyncio.wait_for(asyncio.gather(caller_connected.wait(), callee_connected.wait()), timeout=5.0)

        assert caller_mgr.active_session is not None
        assert callee_mgr.active_session is not None

        # Stream PCM audio + camera JPEG + screen JPEG bidirectionally over TLS 1.3
        sample_pcm = b"\x01\x02" * 640
        sample_cam_jpeg = b"\xff\xd8\xff\xe0CAM\xff\xd9"
        sample_scr_jpeg = b"\xff\xd8\xff\xe0SCREEN\xff\xd9"

        caller_mgr.active_session.enqueue_audio(sample_pcm)
        caller_mgr.active_session.enqueue_video(VIDEO_SOURCE_CAMERA, 640, 480, sample_cam_jpeg)
        await caller_mgr.active_session.send_state(mic_muted=True, video_source="screen")
        await asyncio.sleep(0.15)
        caller_mgr.active_session.enqueue_video(VIDEO_SOURCE_SCREEN, 1280, 720, sample_scr_jpeg)
        callee_mgr.active_session.enqueue_audio(sample_pcm)
        await asyncio.sleep(0.2)

        await caller_mgr.active_session.end("Test complete")
        await asyncio.wait_for(call_task, timeout=5.0)

        assert any(ev == "call_audio" and p[1] == sample_pcm for ev, p in callee_events)
        assert any(ev == "call_video" and p[1] == VIDEO_SOURCE_CAMERA and p[4] == sample_cam_jpeg for ev, p in callee_events)
        assert any(ev == "call_video" and p[1] == VIDEO_SOURCE_SCREEN and p[4] == sample_scr_jpeg for ev, p in callee_events)
        assert any(ev == "call_state" and p[1] is True and p[2] == "screen" for ev, p in callee_events)
        assert any(ev == "call_audio" and p[1] == sample_pcm for ev, p in caller_events)
        assert any(ev == "call_ended" for ev, _ in callee_events)
    finally:
        if caller_mgr.active_session is not None:
            await caller_mgr.active_session.end("cleanup")
        if callee_mgr.active_session is not None:
            await callee_mgr.active_session.end("cleanup")
        await asyncio.sleep(0.08)
        await caller.stop()
        await callee.stop()


@pytest.mark.asyncio
async def test_call_rejected_cleanly(tmp_path: Path) -> None:
    caller = PeerFixture(tmp_path / "caller", "rej-a", "CallerRej")
    callee = PeerFixture(tmp_path / "callee", "rej-b", "CalleeRej")
    ended_reasons: list[str] = []

    async def decline(call_id: str, sender, mode: str) -> bool:
        return False

    caller_mgr = CallManager(
        caller.manager._connect_and_hello,
        on_event=lambda ev, p: ended_reasons.append(p[1]) if ev == "call_ended" else None,
    )
    callee_mgr = CallManager(callee.manager._connect_and_hello, on_approval_needed=decline)
    callee.manager.on_call_invite = callee_mgr.handle_incoming_call

    await caller.start()
    await callee.start()
    try:
        res = await caller_mgr.start_call(callee.as_device(), mode="audio")
        assert res is None
        assert any("Declined" in r for r in ended_reasons)
    finally:
        if caller_mgr.active_session is not None:
            await caller_mgr.active_session.end("cleanup")
        if callee_mgr.active_session is not None:
            await callee_mgr.active_session.end("cleanup")
        await asyncio.sleep(0.08)
        await caller.stop()
        await callee.stop()


@pytest.mark.asyncio
async def test_wav_voice_note_creation_and_transfer(tmp_path: Path) -> None:
    sender = PeerFixture(tmp_path / "sender", "vn-a", "PhoneMic")
    receiver = PeerFixture(tmp_path / "receiver", "vn-b", "DesktopSpeaker")
    await sender.start()
    await receiver.start()
    try:
        # 1 second of 16 kHz 16-bit mono PCM
        wav_file = write_wav_pcm16(tmp_path / "voice_test.wav", b"\x00\x00" * 16000)
        assert 0.99 <= get_wav_duration_seconds(wav_file) <= 1.01
        expected_sha = compute_file_sha256(wav_file)

        res = await sender.manager.send_paths(receiver.as_device(), [wav_file])
        assert res.status == "completed"
        dst = receiver.dl_dir / "voice_test.wav"
        assert dst.exists()
        assert compute_file_sha256(dst) == expected_sha
        assert 0.99 <= get_wav_duration_seconds(dst) <= 1.01
    finally:
        await sender.stop()
        await receiver.stop()
