"""Streaming KSP/1.0 send and receive sessions with SHA-256 verification and verified resume."""

from __future__ import annotations

import asyncio
import hashlib
import logging
import os
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Awaitable, Callable

from windows.database.models import Device, Transfer, TransferItem, now_ms
from windows.network.protocol import (
    DEFAULT_CHUNK_SIZE_BYTES,
    MIN_CHUNK_SIZE_BYTES,
    MAX_CHUNK_SIZE_BYTES,
    PART_FILE_SUFFIX,
    Frame,
    FrameType,
    ProtocolError,
    decode_chunk_payload,
    encode_chunk_payload,
)
from windows.network.security import (
    SecurityError,
    compute_fingerprint,
    generate_nonce,
    resolve_safe_destination,
    verify_client_auth,
)
from windows.network.transport import TcpTlsConnection
from windows.transfer.chunk_store import SharedChunkReader, unique_destination_path
from windows.transfer.scanner import LocalTransferSource, ScanResult, compute_file_sha256

logger = logging.getLogger("koyshare.transfer.session")

ProgressCallback = Callable[[Transfer], None]
ApprovalCallback = Callable[[dict, Device], Awaitable[tuple[bool, bool, bool]]]
# Returns (accepted, trust_sender, block_sender)


def format_eta(remaining_bytes: int, speed_bps: float) -> float:
    if speed_bps <= 1.0 or remaining_bytes <= 0:
        return 0.0
    return remaining_bytes / speed_bps


class _TransferCancelled(Exception):
    pass


class _TransferPaused(Exception):
    pass


@dataclass
class SessionControl:
    """Thread-safe/task-safe pause & cancel flags for an active transfer."""

    cancelled: bool = False
    paused: bool = False
    resume_event: asyncio.Event = None  # type: ignore[assignment]

    def __post_init__(self) -> None:
        if self.resume_event is None:
            self.resume_event = asyncio.Event()
            self.resume_event.set()

    def pause(self) -> None:
        self.paused = True
        self.resume_event.clear()

    def resume(self) -> None:
        self.paused = False
        self.resume_event.set()

    def cancel(self) -> None:
        self.cancelled = True
        self.resume_event.set()


class SendSession:
    """Streams a ScanResult to a single peer over an authenticated TLS 1.3 connection."""

    def __init__(
        self,
        transfer: Transfer,
        scan: ScanResult,
        conn: TcpTlsConnection,
        control: SessionControl,
        chunk_reader: SharedChunkReader,
        chunk_size: int = DEFAULT_CHUNK_SIZE_BYTES,
        resume: bool = False,
        skip_duplicates: bool = False,
        verify_sha256: bool = True,
        group_name: str = "",
        group_member_ids: list[str] | None = None,
        on_progress: ProgressCallback | None = None,
        on_item_update: Callable[[TransferItem], None] | None = None,
    ) -> None:
        self.transfer = transfer
        self.scan = scan
        self.conn = conn
        self.control = control
        self.chunk_reader = chunk_reader
        self.chunk_size = max(MIN_CHUNK_SIZE_BYTES, min(MAX_CHUNK_SIZE_BYTES, chunk_size))
        self.resume = resume
        self.skip_duplicates = skip_duplicates
        self.verify_sha256 = verify_sha256
        self.group_name = group_name
        self.group_member_ids = list(group_member_ids) if group_member_ids else []
        self.on_progress = on_progress
        self.on_item_update = on_item_update
        self._last_emit = 0.0
        self._ema_speed = 0.0

    def _emit_progress(self, force: bool = False, status: str | None = None) -> None:
        if status is not None:
            self.transfer.status = status
        now = time.monotonic()
        if not force and (now - self._last_emit) < 0.075:  # <= ~13 Hz
            return
        self._last_emit = now
        total = self.transfer.file_size
        done = min(self.transfer.transferred_bytes, total) if total > 0 else 0
        self.transfer.progress = (done / total * 100.0) if total > 0 else (100.0 if self.transfer.status == "completed" else 0.0)
        self.transfer.speed = self._ema_speed
        if self.transfer.status != "completed":
            self.transfer.eta_seconds = format_eta(max(0, total - done), self._ema_speed)
        if self.on_progress is not None:
            self.on_progress(self.transfer)

    async def run(self) -> Transfer:
        # Use 4 MiB chunks for >= 8 MiB files (2 MiB for >= 2 MiB) to saturate Wi-Fi 6 / gigabit links
        if self.scan.total_size >= 8 * 1024 * 1024:
            preferred_chunk = 4 * 1024 * 1024
        elif self.scan.total_size >= 2 * 1024 * 1024:
            preferred_chunk = 2 * 1024 * 1024
        else:
            preferred_chunk = self.chunk_size
        self.chunk_size = max(MIN_CHUNK_SIZE_BYTES, min(MAX_CHUNK_SIZE_BYTES, max(self.chunk_size, preferred_chunk)))
        offer = {
            "transfer_id": self.transfer.transfer_id,
            "group_id": self.transfer.group_id,
            "display_name": self.scan.display_name,
            "is_folder": self.scan.is_folder,
            "folder_name": self.scan.folder_name,
            "resume": self.resume,
            "skip_duplicates": self.skip_duplicates,
            "skip_checksum": not self.verify_sha256,
            "total_size": self.scan.total_size,
            "item_count": len(self.scan.items),
            "chunk_size": self.chunk_size,
            "items": [it.to_offer_item() for it in self.scan.items],
        }
        if self.group_name:
            offer["group_name"] = self.group_name
            offer["group_member_ids"] = self.group_member_ids
        self._emit_progress(force=True, status="awaiting_approval")
        await self.conn.send_json(FrameType.TRANSFER_OFFER, offer)

        resp = await self.conn.recv_frame()
        if resp.frame_type == FrameType.TRANSFER_REJECT:
            reason = resp.json().get("reason", "Rejected by recipient")
            self.transfer.error_message = reason
            self._emit_progress(force=True, status="rejected")
            return self.transfer
        if resp.frame_type != FrameType.TRANSFER_ACCEPT:
            raise ProtocolError(f"Expected TRANSFER_ACCEPT/REJECT, got {resp.frame_type.name}")

        accept_data = resp.json()
        neg_chunk = int(accept_data.get("chunk_size", self.chunk_size) or self.chunk_size)
        self.chunk_size = max(MIN_CHUNK_SIZE_BYTES, min(MAX_CHUNK_SIZE_BYTES, min(self.chunk_size, neg_chunk)))
        skip_checksum = (not self.verify_sha256) or bool(accept_data.get("skip_checksum", False))

        # Verified resume negotiation
        resume_offsets: dict[int, int] = {}
        completed_indices: set[int] = set()
        if self.resume:
            await self.conn.send_json(FrameType.RESUME_QUERY, {"transfer_id": self.transfer.transfer_id})
            rs_frame = await self.conn.recv_frame()
            if rs_frame.frame_type == FrameType.RESUME_STATE:
                items_map = {it.index: it for it in self.scan.items}
                for entry in rs_frame.json().get("resume_items", []):
                    idx = int(entry["index"])
                    src = items_map.get(idx)
                    if src is None:
                        continue
                    if entry.get("completed"):
                        completed_indices.add(idx)
                        resume_offsets[idx] = src.size
                        continue
                    recv_bytes = int(entry.get("received_bytes", 0))
                    peer_prefix = str(entry.get("prefix_sha256", "")).lower()
                    if 0 < recv_bytes <= src.size and peer_prefix:
                        local_prefix = await asyncio.to_thread(compute_file_sha256, src.absolute_path, recv_bytes)
                        if local_prefix == peer_prefix:
                            resume_offsets[idx] = recv_bytes
                            logger.info(
                                "Verified resume for %s item %d at offset %d",
                                self.transfer.transfer_id,
                                idx,
                                recv_bytes,
                            )

        self.transfer.transferred_bytes = sum(resume_offsets.get(it.index, 0) for it in self.scan.items)
        self._emit_progress(force=True, status="transferring")

        t_transfer_start = time.monotonic()
        t_window = t_transfer_start
        bytes_window = 0

        try:
            for src in self.scan.items:
                if src.index in completed_indices:
                    continue
                if self.control.cancelled:
                    await self.conn.send_json(
                        FrameType.TRANSFER_CANCEL,
                        {"transfer_id": self.transfer.transfer_id, "reason": "Cancelled by sender"},
                    )
                    raise _TransferCancelled()

                start_offset = resume_offsets.get(src.index, 0)
                await self.conn.send_json(
                    FrameType.FILE_START,
                    {
                        "transfer_id": self.transfer.transfer_id,
                        "item_index": src.index,
                        "offset": start_offset,
                        "size": src.size,
                    },
                )

                hasher = None if skip_checksum else hashlib.sha256()
                if hasher is not None and start_offset > 0:
                    # Seed incremental hash with verified prefix so final SHA-256 covers the whole file
                    await asyncio.to_thread(_hash_file_prefix_into, src.absolute_path, start_offset, hasher)

                offset = start_offset
                # Fast sequential reader with 1-chunk lookahead prefetch + parallel SHA-256 hashing
                use_shared_cache = self.chunk_reader is not None and self.transfer.group_id != ""
                seq_file = None if use_shared_cache else src.absolute_path.open("rb", buffering=4 * 1024 * 1024)
                try:
                    if seq_file is not None and start_offset > 0:
                        seq_file.seek(start_offset)

                    def _read_and_hash(off: int, length: int) -> bytes:
                        data = (
                            seq_file.read(length)
                            if seq_file is not None
                            else self.chunk_reader.read_chunk(src.absolute_path, off, length)
                        )
                        if data and hasher is not None:
                            hasher.update(data)
                        return data

                    next_task: asyncio.Task[bytes] | None = None
                    if offset < src.size:
                        first_len = min(self.chunk_size, src.size - offset)
                        next_task = asyncio.create_task(asyncio.to_thread(_read_and_hash, offset, first_len))

                    while offset < src.size:
                        if self.control.cancelled:
                            if next_task is not None and not next_task.done():
                                next_task.cancel()
                            await self.conn.send_json(
                                FrameType.TRANSFER_CANCEL,
                                {"transfer_id": self.transfer.transfer_id, "reason": "Cancelled by sender"},
                            )
                            raise _TransferCancelled()
                        if self.control.paused:
                            await self.conn.send_json(
                                FrameType.TRANSFER_PAUSE,
                                {"transfer_id": self.transfer.transfer_id, "item_index": src.index, "offset": offset},
                            )
                            self._emit_progress(force=True, status="paused")
                            await self.control.resume_event.wait()
                            if self.control.cancelled:
                                if next_task is not None and not next_task.done():
                                    next_task.cancel()
                                await self.conn.send_json(
                                    FrameType.TRANSFER_CANCEL,
                                    {"transfer_id": self.transfer.transfer_id, "reason": "Cancelled while paused"},
                                )
                                raise _TransferCancelled()
                            await self.conn.send_json(
                                FrameType.TRANSFER_RESUME,
                                {"transfer_id": self.transfer.transfer_id, "item_index": src.index, "offset": offset},
                            )
                            t_window = time.monotonic()
                            bytes_window = 0
                            self._emit_progress(force=True, status="transferring")

                        chunk = await next_task if next_task is not None else b""
                        if not chunk:
                            break
                        n = len(chunk)
                        cur_offset = offset
                        offset += n

                        # Kick off next disk read + SHA-256 in parallel while sending current chunk
                        if offset < src.size:
                            next_len = min(self.chunk_size, src.size - offset)
                            next_task = asyncio.create_task(asyncio.to_thread(_read_and_hash, offset, next_len))
                        else:
                            next_task = None

                        if hasattr(self.conn, "send_file_chunk"):
                            await self.conn.send_file_chunk(src.index, cur_offset, chunk)
                        else:
                            await self.conn.send_raw(
                                FrameType.FILE_CHUNK,
                                encode_chunk_payload(src.index, cur_offset, chunk),
                            )
                        self.transfer.transferred_bytes += n
                        bytes_window += n

                        now = time.monotonic()
                        dt = now - t_window
                        if dt >= 0.15:
                            inst = bytes_window / dt
                            self._ema_speed = inst if self._ema_speed <= 0 else (0.35 * inst + 0.65 * self._ema_speed)
                            t_window = now
                            bytes_window = 0
                        self._emit_progress()
                finally:
                    if seq_file is not None:
                        seq_file.close()

                if hasattr(self.conn, "flush"):
                    await self.conn.flush()

                digest = hasher.hexdigest().lower() if hasher is not None else ""
                file_end_payload: dict = {
                    "transfer_id": self.transfer.transfer_id,
                    "item_index": src.index,
                    "size": src.size,
                    "sha256": digest,
                }
                if skip_checksum:
                    file_end_payload["checksum_skipped"] = True
                await self.conn.send_json(FrameType.FILE_END, file_end_payload)
                ack = await self.conn.recv_frame()
                if ack.frame_type == FrameType.TRANSFER_CANCEL:
                    raise _TransferCancelled()
                if ack.frame_type != FrameType.FILE_ACK or ack.json().get("status") != "ok":
                    msg = ack.json().get("reason", f"Unexpected ACK: {ack.frame_type.name}")
                    raise ProtocolError(msg)

                if self.on_item_update is not None:
                    self.on_item_update(
                        TransferItem(
                            transfer_id=self.transfer.transfer_id,
                            item_index=src.index,
                            relative_path=src.relative_path,
                            file_size=src.size,
                            transferred_bytes=src.size,
                            checksum=digest,
                            status="completed",
                            local_path=str(src.absolute_path),
                            mtime_ms=src.mtime_ms,
                            mime_type=src.mime_type,
                        )
                    )

            await self.conn.send_json(
                FrameType.TRANSFER_COMPLETE,
                {
                    "transfer_id": self.transfer.transfer_id,
                    "items_completed": len(self.scan.items),
                    "bytes_transferred": self.transfer.transferred_bytes,
                },
            )
            elapsed_sec = max(0.05, time.monotonic() - t_transfer_start)
            avg_speed = self.transfer.transferred_bytes / elapsed_sec if self.transfer.transferred_bytes > 0 else 0.0
            self._ema_speed = avg_speed
            self.transfer.speed = avg_speed
            self.transfer.eta_seconds = elapsed_sec
            self.transfer.completed_at = now_ms()
            self.transfer.progress = 100.0
            self._emit_progress(force=True, status="completed")
            return self.transfer

        except _TransferCancelled:
            self.transfer.error_message = "Cancelled"
            self._emit_progress(force=True, status="cancelled")
            return self.transfer


def _hash_file_prefix_into(path: Path, byte_count: int, hasher: "hashlib._Hash") -> None:
    remaining = byte_count
    with path.open("rb") as f:
        while remaining > 0:
            data = f.read(min(1024 * 1024, remaining))
            if not data:
                break
            hasher.update(data)
            remaining -= len(data)


class ReceiveSession:
    """Receives a KSP/1.0 transfer, writing safely to .koypart, verifying SHA-256, and renaming atomically."""

    def __init__(
        self,
        transfer_id: str,
        offer: dict,
        sender: Device,
        local_device_id: str,
        download_dir: Path,
        conn: TcpTlsConnection,
        control: SessionControl,
        chunk_size: int = DEFAULT_CHUNK_SIZE_BYTES,
        verify_sha256: bool = True,
        on_progress: ProgressCallback | None = None,
        on_item_update: Callable[[TransferItem], None] | None = None,
    ) -> None:
        self.transfer_id = transfer_id
        self.offer = offer
        self.sender = sender
        self.download_dir = Path(download_dir)
        self.conn = conn
        self.control = control
        self.chunk_size = chunk_size
        self.verify_sha256 = verify_sha256
        self.on_progress = on_progress
        self.on_item_update = on_item_update
        self._last_emit = 0.0
        self._ema_speed = 0.0

        self.items_meta: list[dict] = list(offer.get("items", []))
        self.transfer = Transfer(
            transfer_id=transfer_id,
            file_name=str(offer.get("display_name") or self.items_meta[0]["relative_path"]),
            file_size=int(offer.get("total_size", 0)),
            direction="incoming",
            status="transferring",
            source_device=sender.id,
            destination_device=local_device_id,
            group_id=str(offer.get("group_id", "")),
            is_folder=bool(offer.get("is_folder", False)),
            item_count=len(self.items_meta),
            local_root_path=str(self.download_dir),
        )

    def _part_path_for(self, relative_path: str) -> tuple[Path, Path]:
        final_candidate = resolve_safe_destination(self.download_dir, relative_path)
        part_path = final_candidate.parent / f".{self.transfer_id[:12]}_{final_candidate.name}{PART_FILE_SUFFIX}"
        return final_candidate, part_path

    def _emit_progress(self, force: bool = False, status: str | None = None) -> None:
        if status is not None:
            self.transfer.status = status
        now = time.monotonic()
        if not force and (now - self._last_emit) < 0.075:
            return
        self._last_emit = now
        total = self.transfer.file_size
        done = min(self.transfer.transferred_bytes, total) if total > 0 else 0
        self.transfer.progress = (done / total * 100.0) if total > 0 else (100.0 if self.transfer.status == "completed" else 0.0)
        self.transfer.speed = self._ema_speed
        if self.transfer.status != "completed":
            self.transfer.eta_seconds = format_eta(max(0, total - done), self._ema_speed)
        if self.on_progress is not None:
            self.on_progress(self.transfer)

    async def build_resume_state(self) -> list[dict]:
        """Inspect existing .koypart files and return verified prefix hashes for safe resume."""
        results: list[dict] = []
        for meta in self.items_meta:
            idx = int(meta["index"])
            rel = str(meta["relative_path"])
            size = int(meta["size"])
            _, part_path = self._part_path_for(rel)
            if part_path.exists():
                existing = min(part_path.stat().st_size, size)
                if existing > 0:
                    prefix_sha = await asyncio.to_thread(compute_file_sha256, part_path, existing)
                    results.append(
                        {
                            "index": idx,
                            "received_bytes": existing,
                            "prefix_sha256": prefix_sha,
                            "completed": False,
                        }
                    )
        return results

    async def run(self, initial_frame: Frame | None = None) -> Transfer:
        self.download_dir.mkdir(parents=True, exist_ok=True)
        neg_chunk = max(
            MIN_CHUNK_SIZE_BYTES,
            min(
                MAX_CHUNK_SIZE_BYTES,
                int(self.offer.get("chunk_size", 4 * 1024 * 1024) or 4 * 1024 * 1024),
            ),
        )
        skip_checksum = (not self.verify_sha256) or bool(self.offer.get("skip_checksum", False))
        await self.conn.send_json(
            FrameType.TRANSFER_ACCEPT,
            {
                "transfer_id": self.transfer_id,
                "chunk_size": neg_chunk,
                "skip_checksum": skip_checksum,
            },
        )
        self._emit_progress(force=True, status="transferring")

        items_by_index = {int(m["index"]): m for m in self.items_meta}
        open_file = None
        open_part_path: Path | None = None
        open_final_candidate: Path | None = None
        open_meta: dict | None = None
        open_hasher = None
        item_bytes_written = 0
        item_completed_bytes: dict[int, int] = {}

        # 4-slot reusable buffer pool + async disk/hash writer so socket reads never block on I/O
        slot_size = max(neg_chunk, 4 * 1024 * 1024)
        free_bufs: asyncio.Queue[bytearray] = asyncio.Queue(maxsize=4)
        for _ in range(4):
            free_bufs.put_nowait(bytearray(slot_size))
        write_q: asyncio.Queue = asyncio.Queue(maxsize=4)
        writer_error: BaseException | None = None
        writer_written_pos = 0

        def _write_and_hash_sync(f, hasher, expected_pos: int, offset: int, buf: bytearray, data_len: int) -> int:
            if offset != expected_pos:
                f.seek(offset)
            mv = memoryview(buf)[:data_len]
            f.write(mv)
            if hasher is not None:
                hasher.update(mv)
            return offset + data_len

        async def _writer_loop() -> None:
            nonlocal writer_error, writer_written_pos
            try:
                while True:
                    op = await write_q.get()
                    if op is None:
                        return
                    kind = op[0]
                    if kind == "flush":
                        op[1].set()
                    elif kind == "chunk":
                        _, idx, offset, data_len, buf = op
                        try:
                            if open_file is None or open_meta is None:
                                raise ProtocolError("Received FILE_CHUNK without active FILE_START")
                            if idx != int(open_meta["index"]):
                                raise ProtocolError("FILE_CHUNK item_index mismatch")
                            writer_written_pos = await asyncio.to_thread(
                                _write_and_hash_sync,
                                open_file,
                                open_hasher,
                                writer_written_pos,
                                offset,
                                buf,
                                data_len,
                            )
                        finally:
                            free_bufs.put_nowait(buf)
            except BaseException as exc:
                writer_error = exc
                # Drain any waiting flush events so caller unblocks and observes writer_error
                while not write_q.empty():
                    try:
                        rem = write_q.get_nowait()
                        if rem is not None and rem[0] == "flush":
                            rem[1].set()
                        elif rem is not None and rem[0] == "chunk":
                            free_bufs.put_nowait(rem[4])
                    except Exception:
                        break

        writer_task = asyncio.create_task(_writer_loop())

        async def _flush_writer() -> None:
            if writer_error is not None:
                raise writer_error
            ev = asyncio.Event()
            await write_q.put(("flush", ev))
            await ev.wait()
            if writer_error is not None:
                raise writer_error

        t_transfer_start = time.monotonic()
        t_window = t_transfer_start
        bytes_window = 0
        has_fast_recv = hasattr(self.conn, "recv_frame_or_chunk")

        try:
            frame = initial_frame
            while True:
                if writer_error is not None:
                    raise writer_error
                if self.control.cancelled:
                    await _flush_writer()
                    await self.conn.send_json(
                        FrameType.TRANSFER_CANCEL,
                        {"transfer_id": self.transfer_id, "reason": "Cancelled by receiver"},
                    )
                    raise _TransferCancelled()

                if frame is None and has_fast_recv:
                    buf = await free_bufs.get()
                    try:
                        recv_kind, recv_val = await self.conn.recv_frame_or_chunk(buf)
                    except BaseException:
                        free_bufs.put_nowait(buf)
                        raise
                    if recv_kind == "chunk":
                        idx, offset, data_len = recv_val  # type: ignore[misc]
                        await write_q.put(("chunk", idx, offset, data_len, buf))
                        item_bytes_written = offset + data_len
                        item_completed_bytes[idx] = item_bytes_written
                        self.transfer.transferred_bytes = sum(item_completed_bytes.values())
                        bytes_window += data_len

                        now = time.monotonic()
                        dt = now - t_window
                        if dt >= 0.15:
                            inst = bytes_window / dt
                            self._ema_speed = inst if self._ema_speed <= 0 else (0.35 * inst + 0.65 * self._ema_speed)
                            t_window = now
                            bytes_window = 0
                        self._emit_progress()
                        continue
                    free_bufs.put_nowait(buf)
                    cur_frame = recv_val  # type: ignore[assignment]
                else:
                    if frame is None:
                        frame = await self.conn.recv_frame()
                    cur_frame = frame
                    frame = None

                ft = cur_frame.frame_type
                if ft == FrameType.RESUME_QUERY:
                    rs_items = await self.build_resume_state()
                    await self.conn.send_json(
                        FrameType.RESUME_STATE,
                        {"transfer_id": self.transfer_id, "resume_items": rs_items},
                    )
                    continue

                if ft == FrameType.TRANSFER_PAUSE:
                    await _flush_writer()
                    self._emit_progress(force=True, status="paused")
                    continue

                if ft == FrameType.TRANSFER_RESUME:
                    t_window = time.monotonic()
                    bytes_window = 0
                    self._emit_progress(force=True, status="transferring")
                    continue

                if ft == FrameType.TRANSFER_CANCEL:
                    await _flush_writer()
                    raise _TransferCancelled()

                if ft == FrameType.FILE_START:
                    await _flush_writer()
                    data = cur_frame.json()
                    idx = int(data["item_index"])
                    start_offset = int(data.get("offset", 0))
                    meta = items_by_index.get(idx)
                    if meta is None:
                        raise ProtocolError(f"Unknown item_index {idx}")
                    final_cand, part_path = self._part_path_for(str(meta["relative_path"]))
                    final_cand.parent.mkdir(parents=True, exist_ok=True)

                    open_hasher = None if skip_checksum else hashlib.sha256()
                    if start_offset > 0 and part_path.exists() and part_path.stat().st_size >= start_offset:
                        open_file = part_path.open("r+b")
                        open_file.truncate(start_offset)
                        if open_hasher is not None:
                            open_file.seek(0)
                            remaining = start_offset
                            while remaining > 0:
                                buf = open_file.read(min(1024 * 1024, remaining))
                                if not buf:
                                    break
                                open_hasher.update(buf)
                                remaining -= len(buf)
                        open_file.seek(start_offset)
                        item_bytes_written = start_offset
                    else:
                        open_file = part_path.open("wb", buffering=4 * 1024 * 1024)
                        item_bytes_written = 0

                    writer_written_pos = item_bytes_written
                    item_completed_bytes[idx] = item_bytes_written
                    self.transfer.transferred_bytes = sum(item_completed_bytes.values())
                    open_part_path = part_path
                    open_final_candidate = final_cand
                    open_meta = meta
                    self._emit_progress(force=True, status="transferring")
                    continue

                if ft == FrameType.FILE_CHUNK:
                    await _flush_writer()
                    if open_file is None or open_meta is None:
                        raise ProtocolError("Received FILE_CHUNK without active FILE_START")
                    idx, offset, data_view = decode_chunk_payload(cur_frame.payload)
                    if idx != int(open_meta["index"]):
                        raise ProtocolError("FILE_CHUNK item_index mismatch")
                    if offset != writer_written_pos:
                        open_file.seek(offset)
                    open_file.write(data_view)
                    if open_hasher is not None:
                        open_hasher.update(data_view)
                    n = len(data_view)
                    writer_written_pos = offset + n
                    item_bytes_written = writer_written_pos
                    item_completed_bytes[idx] = item_bytes_written
                    self.transfer.transferred_bytes = sum(item_completed_bytes.values())
                    bytes_window += n

                    now = time.monotonic()
                    dt = now - t_window
                    if dt >= 0.15:
                        inst = bytes_window / dt
                        self._ema_speed = inst if self._ema_speed <= 0 else (0.35 * inst + 0.65 * self._ema_speed)
                        t_window = now
                        bytes_window = 0
                    self._emit_progress()
                    continue

                if ft == FrameType.FILE_END:
                    await _flush_writer()
                    if open_file is None or open_meta is None or open_part_path is None or open_final_candidate is None:
                        raise ProtocolError("Received FILE_END without active FILE_START")
                    end_data = cur_frame.json()
                    expected_sha = str(end_data.get("sha256", "")).lower()
                    actual_sha = open_hasher.hexdigest().lower() if open_hasher is not None else ""

                    open_file.flush()
                    open_file.close()
                    open_file = None

                    if expected_sha and actual_sha and actual_sha != expected_sha:
                        open_part_path.unlink(missing_ok=True)
                        await self.conn.send_json(
                            FrameType.FILE_ACK,
                            {
                                "transfer_id": self.transfer_id,
                                "item_index": int(open_meta["index"]),
                                "status": "error",
                                "reason": "SHA-256 checksum mismatch",
                            },
                        )
                        raise SecurityError(f"SHA-256 mismatch on {open_meta['relative_path']}")

                    # Smart deduplication when sync/skip_duplicates is requested:
                    # if destination already has exact same size, reuse it without creating ' (1)' duplicate
                    skip_dups = bool(self.offer.get("skip_duplicates", False))
                    expected_size = int(open_meta.get("size", -1))
                    if (
                        skip_dups
                        and open_final_candidate.is_file()
                        and expected_size >= 0
                        and open_final_candidate.stat().st_size == expected_size
                    ):
                        open_part_path.unlink(missing_ok=True)
                        target_path = open_final_candidate
                    else:
                        # Safe non-overwriting atomic rename
                        target_path = unique_destination_path(open_final_candidate)
                        open_part_path.replace(target_path)

                    mtime_ms = int(open_meta.get("mtime_ms", 0) or 0)
                    if mtime_ms > 0:
                        try:
                            mt = mtime_ms / 1000.0
                            os.utime(target_path, (mt, mt))
                        except OSError:
                            pass

                    if self.transfer.item_count == 1:
                        self.transfer.local_root_path = str(target_path)
                        self.transfer.file_name = target_path.name

                    idx = int(open_meta["index"])
                    await self.conn.send_json(
                        FrameType.FILE_ACK,
                        {
                            "transfer_id": self.transfer_id,
                            "item_index": idx,
                            "status": "ok",
                            "sha256": actual_sha,
                        },
                    )
                    if self.on_item_update is not None:
                        self.on_item_update(
                            TransferItem(
                                transfer_id=self.transfer_id,
                                item_index=idx,
                                relative_path=str(open_meta["relative_path"]),
                                file_size=int(open_meta["size"]),
                                transferred_bytes=int(open_meta["size"]),
                                checksum=actual_sha,
                                status="completed",
                                local_path=str(target_path),
                                mtime_ms=mtime_ms,
                                mime_type=str(open_meta.get("mime_type", "application/octet-stream")),
                            )
                        )
                    open_part_path = None
                    open_final_candidate = None
                    open_meta = None
                    open_hasher = None
                    continue

                if ft == FrameType.TRANSFER_COMPLETE:
                    self.transfer.completed_at = now_ms()
                    self.transfer.progress = 100.0
                    self.transfer.eta_seconds = 0.0
                    self._emit_progress(force=True, status="completed")
                    return self.transfer

                if ft == FrameType.PING:
                    await self.conn.send_json(FrameType.PONG, cur_frame.json())
                    continue

                if ft == FrameType.ERROR:
                    raise ProtocolError(cur_frame.json().get("message", "Remote error"))

        except _TransferCancelled:
            self.transfer.error_message = "Cancelled"
            self._emit_progress(force=True, status="cancelled")
            return self.transfer
        finally:
            writer_task.cancel()
            try:
                await writer_task
            except BaseException:
                pass
            if open_file is not None:
                try:
                    open_file.flush()
                    open_file.close()
                except Exception:
                    pass
