"""End-to-end streaming benchmark measuring actual MB/s, bounded RAM delta, and CPU %."""

from __future__ import annotations

import os
import time
from pathlib import Path

import psutil
import pytest

from tests.transfer.test_single_and_multi_file import PeerFixture
from windows.transfer.scanner import compute_file_sha256


@pytest.mark.asyncio
async def test_large_file_streaming_benchmark_and_bounded_memory(tmp_path: Path) -> None:
    sender = PeerFixture(tmp_path / "sender", "bench-snd", "BenchSender")
    receiver = PeerFixture(tmp_path / "receiver", "bench-rcv", "BenchReceiver")
    sender.manager.chunk_size_bytes = 1024 * 1024  # 1 MiB chunks
    receiver.manager.chunk_size_bytes = 1024 * 1024
    await sender.start()
    await receiver.start()
    try:
        # 128 MiB streaming test file (deterministic repeated random 1 MiB block for fast generation)
        block = os.urandom(1024 * 1024)
        total_mb = 128
        src = tmp_path / "large_128mb.bin"
        with src.open("wb") as f:
            for _ in range(total_mb):
                f.write(block)
        expected_sha = compute_file_sha256(src)

        proc = psutil.Process(os.getpid())
        ram_before_mb = proc.memory_info().rss / (1024 * 1024)
        cpu_before = proc.cpu_percent(interval=None)
        t0 = time.perf_counter()

        result = await sender.manager.send_paths(receiver.as_device(), [src])

        elapsed = time.perf_counter() - t0
        cpu_after = proc.cpu_percent(interval=None)
        ram_after_mb = proc.memory_info().rss / (1024 * 1024)
        ram_delta_mb = ram_after_mb - ram_before_mb
        throughput_mbs = total_mb / elapsed if elapsed > 0 else 0.0

        print(
            f"\n[BENCHMARK] {total_mb} MiB TLS 1.3 transfer: {elapsed:.3f}s | "
            f"{throughput_mbs:.1f} MB/s | RAM delta: {ram_delta_mb:+.1f} MB "
            f"(before={ram_before_mb:.1f}, after={ram_after_mb:.1f}) | CPU: {cpu_after:.1f}%"
        )

        assert result.status == "completed"
        assert ram_delta_mb < 90.0, f"Memory grew too much ({ram_delta_mb:.1f} MB) for streaming 128 MiB file!"
        dst = receiver.dl_dir / "large_128mb.bin"
        assert dst.exists()
        assert compute_file_sha256(dst) == expected_sha
        _ = cpu_before
    finally:
        await sender.stop()
        await receiver.stop()
