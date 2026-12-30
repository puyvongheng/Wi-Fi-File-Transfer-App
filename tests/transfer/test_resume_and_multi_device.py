"""Tests for verified chunk-offset resume after simulated disconnect and multi-device fan-out."""

from __future__ import annotations

import asyncio
import os
from pathlib import Path

import pytest

from tests.transfer.test_single_and_multi_file import PeerFixture
from windows.transfer.scanner import compute_file_sha256


@pytest.mark.asyncio
async def test_verified_resume_from_partial_koypart_file(tmp_path: Path) -> None:
    sender = PeerFixture(tmp_path / "sender", "snd-res", "SenderRes")
    receiver = PeerFixture(tmp_path / "receiver", "rcv-res", "ReceiverRes")
    await sender.start()
    await receiver.start()
    try:
        src = tmp_path / "big_resume.bin"
        payload = os.urandom(6 * 1024 * 1024)  # 6 MiB
        src.write_bytes(payload)
        expected_sha = compute_file_sha256(src)

        # Simulate interrupted previous transfer leaving first 2.5 MiB in .koypart
        tid = "resume-test-0001-abcd"
        partial_size = int(2.5 * 1024 * 1024)
        part_file = receiver.dl_dir / f".{tid[:12]}_big_resume.bin.koypart"
        part_file.write_bytes(payload[:partial_size])

        # Resume with exact same transfer_id -> verifies SHA-256 prefix and streams remainder
        result = await sender.manager.send_paths(
            receiver.as_device(), [src], resume=True, transfer_id=tid
        )
        assert result.status == "completed"
        dst = receiver.dl_dir / "big_resume.bin"
        assert dst.exists()
        assert compute_file_sha256(dst) == expected_sha
        assert not part_file.exists()
    finally:
        await sender.stop()
        await receiver.stop()


@pytest.mark.asyncio
async def test_multi_device_fanout_independent_tracking(tmp_path: Path) -> None:
    sender = PeerFixture(tmp_path / "sender", "snd-fan", "HubPC")
    r1 = PeerFixture(tmp_path / "r1", "rcv-1", "Phone-1")
    r2 = PeerFixture(tmp_path / "r2", "rcv-2", "Tablet-2")
    r3 = PeerFixture(tmp_path / "r3", "rcv-3", "Laptop-3")
    await asyncio.gather(sender.start(), r1.start(), r2.start(), r3.start())
    try:
        src = tmp_path / "broadcast_pack.bin"
        src.write_bytes(os.urandom(4 * 1024 * 1024))
        expected_sha = compute_file_sha256(src)

        # Block r2 to prove failure on one recipient does NOT affect r1 or r3
        r2.repo.upsert_device(sender.as_device(), preserve_trust=False)
        r2.repo.set_device_trust(sender.device_id, "blocked", sender.identity.fingerprint)

        results = await sender.manager.send_to_multiple(
            [r1.as_device(), r2.as_device(), r3.as_device()],
            [src],
        )
        by_dest = {t.destination_device: t for t in results}
        assert len({t.group_id for t in results}) == 1
        assert by_dest["rcv-1"].status == "completed"
        assert by_dest["rcv-2"].status == "failed"
        assert by_dest["rcv-3"].status == "completed"

        assert compute_file_sha256(r1.dl_dir / "broadcast_pack.bin") == expected_sha
        assert not (r2.dl_dir / "broadcast_pack.bin").exists()
        assert compute_file_sha256(r3.dl_dir / "broadcast_pack.bin") == expected_sha
    finally:
        await asyncio.gather(sender.stop(), r1.stop(), r2.stop(), r3.stop())


@pytest.mark.asyncio
async def test_live_pause_resume_and_cancel(tmp_path: Path) -> None:
    sender = PeerFixture(tmp_path / "sender", "snd-pr", "SenderPR")
    receiver = PeerFixture(tmp_path / "receiver", "rcv-pr", "ReceiverPR")
    # Small chunks so pause/cancel reliably fire mid-transfer
    sender.manager.chunk_size_bytes = 64 * 1024
    receiver.manager.chunk_size_bytes = 64 * 1024
    await sender.start()
    await receiver.start()
    try:
        src = tmp_path / "stream_ctrl.bin"
        block = os.urandom(1024 * 1024)
        with src.open("wb") as f:
            for _ in range(32):  # 32 MiB
                f.write(block)
        expected_sha = compute_file_sha256(src)

        paused_seen = asyncio.Event()
        tid_holder: list[str] = []

        def on_event(ev: str, payload: object) -> None:
            if ev == "transfer_updated":
                st = getattr(payload, "status", "")
                if st == "paused":
                    paused_seen.set()

        sender.manager.on_event = on_event
        tid_pause = "live-pause-resume-0001"
        tid_holder.append(tid_pause)

        task = asyncio.create_task(
            sender.manager.send_paths(receiver.as_device(), [src], transfer_id=tid_pause)
        )
        # Wait until transfer is active, then pause
        for _ in range(200):
            if tid_pause in sender.manager._controls:
                sender.manager.pause_transfer(tid_pause)
                break
            await asyncio.sleep(0.01)

        await asyncio.wait_for(paused_seen.wait(), timeout=5.0)
        assert not task.done()
        sender.manager.resume_transfer(tid_pause)
        result = await asyncio.wait_for(task, timeout=20.0)
        assert result.status == "completed"
        assert compute_file_sha256(receiver.dl_dir / "stream_ctrl.bin") == expected_sha

        # Now test live cancel
        tid_cancel = "live-cancel-0002"
        cancel_task = asyncio.create_task(
            sender.manager.send_paths(receiver.as_device(), [src], transfer_id=tid_cancel)
        )
        for _ in range(200):
            if tid_cancel in sender.manager._controls:
                sender.manager.cancel_transfer(tid_cancel)
                break
            await asyncio.sleep(0.005)

        cancel_res = await asyncio.wait_for(cancel_task, timeout=10.0)
        assert cancel_res.status == "cancelled"
    finally:
        await sender.stop()
        await receiver.stop()
