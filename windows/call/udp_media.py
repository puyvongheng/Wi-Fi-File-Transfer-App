"""AES-256-GCM encrypted low-latency UDP media channel (KSP-UDP-MEDIA v1).

Wire format (identical between Windows Python and Android Kotlin):
  header (14 bytes, big-endian '!2sBIHBBBH'):
    magic    : 2B  b"KM"
    kind     : 1B  1=AUDIO, 2=VIDEO, 3=PROBE_PING, 4=PROBE_PONG
    seq      : 4B  uint32 monotonic packet sequence
    frame_id : 2B  uint16 video frame id (0 for non-video)
    frag_idx : 1B  uint8 fragment index (0-based)
    frag_cnt : 1B  uint8 total fragments (1..250)
    source   : 1B  VIDEO_SOURCE_CAMERA (1) | VIDEO_SOURCE_SCREEN (2)
    flags    : 2B  uint16 reserved (0)
  nonce  (12 bytes, '!4sIHBB'):
    salt     : 4B  random per-sender session salt (guarantees unique nonces in full-duplex)
    seq      : 4B  uint32
    frame_id : 2B  uint16
    frag_idx : 1B  uint8
    kind     : 1B  uint8
  body:
    AES-256-GCM(key=32B, nonce=12B, plaintext, aad=header) -> ciphertext + 16B tag
"""

from __future__ import annotations

import asyncio
import logging
import os
import struct
import time
from collections import deque
from dataclasses import dataclass
from typing import Callable

from cryptography.hazmat.primitives.ciphers.aead import AESGCM

logger = logging.getLogger("koyshare.call.udp")

UDP_MEDIA_MAGIC = b"KM"
UDP_HEADER_STRUCT = struct.Struct("!2sBIHBBBH")  # 14 bytes
UDP_NONCE_STRUCT = struct.Struct("!4sIHBB")  # 12 bytes
UDP_HEADER_SIZE = UDP_HEADER_STRUCT.size
UDP_NONCE_SIZE = UDP_NONCE_STRUCT.size
UDP_VIDEO_META_STRUCT = struct.Struct("!HH")  # width, height
UDP_MAX_FRAG_BYTES = 1100
UDP_MAX_FRAGS = 250
FRAME_REASSEMBLY_TTL_S = 0.50
MAX_PENDING_FRAMES = 8
UDP_ACTIVE_TIMEOUT_S = 5.0

KIND_AUDIO = 1
KIND_VIDEO = 2
KIND_PROBE_PING = 3
KIND_PROBE_PONG = 4


def encrypt_udp_packet(
    aesgcm: AESGCM,
    sender_salt: bytes,
    kind: int,
    seq: int,
    payload: bytes,
    frame_id: int = 0,
    frag_idx: int = 0,
    frag_cnt: int = 1,
    source: int = 0,
    flags: int = 0,
) -> bytes:
    seq_u32 = seq & 0xFFFFFFFF
    fid_u16 = frame_id & 0xFFFF
    header = UDP_HEADER_STRUCT.pack(
        UDP_MEDIA_MAGIC,
        kind & 0xFF,
        seq_u32,
        fid_u16,
        frag_idx & 0xFF,
        frag_cnt & 0xFF,
        source & 0xFF,
        flags & 0xFFFF,
    )
    nonce = UDP_NONCE_STRUCT.pack(sender_salt[:4], seq_u32, fid_u16, frag_idx & 0xFF, kind & 0xFF)
    ct = aesgcm.encrypt(nonce, payload, header)
    return header + nonce + ct


@dataclass(frozen=True)
class DecodedUdpPacket:
    kind: int
    seq: int
    frame_id: int
    frag_idx: int
    frag_cnt: int
    source: int
    flags: int
    payload: bytes


def decrypt_udp_packet(aesgcm: AESGCM, raw: bytes) -> DecodedUdpPacket | None:
    if len(raw) < UDP_HEADER_SIZE + UDP_NONCE_SIZE + 16:
        return None
    header = raw[:UDP_HEADER_SIZE]
    magic, kind, seq, frame_id, frag_idx, frag_cnt, source, flags = UDP_HEADER_STRUCT.unpack(header)
    if magic != UDP_MEDIA_MAGIC or frag_cnt == 0 or frag_idx >= frag_cnt:
        return None
    nonce = raw[UDP_HEADER_SIZE : UDP_HEADER_SIZE + UDP_NONCE_SIZE]
    ct = raw[UDP_HEADER_SIZE + UDP_NONCE_SIZE :]
    try:
        plaintext = aesgcm.decrypt(nonce, ct, header)
    except Exception:
        return None
    return DecodedUdpPacket(
        kind=kind,
        seq=seq,
        frame_id=frame_id,
        frag_idx=frag_idx,
        frag_cnt=frag_cnt,
        source=source,
        flags=flags,
        payload=plaintext,
    )


class _SequenceLossTracker:
    """Computes sliding-window packet loss percentage from monotonic uint32 sequence numbers."""

    def __init__(self, window_size: int = 128) -> None:
        self._window_size = window_size
        self._last_seq: int | None = None
        self._results: deque[int] = deque(maxlen=window_size)  # 1 = received, 0 = missing

    def record(self, seq: int) -> None:
        if self._last_seq is None:
            self._last_seq = seq
            self._results.append(1)
            return
        diff = (seq - self._last_seq) & 0xFFFFFFFF
        if diff == 0 or diff > 0x80000000:
            # Duplicate or slightly reordered past packet — ignore for loss ceiling
            return
        if diff > 1:
            missing = min(diff - 1, self._window_size)
            for _ in range(missing):
                self._results.append(0)
        self._results.append(1)
        self._last_seq = seq

    @property
    def loss_pct(self) -> float:
        if not self._results:
            return 0.0
        lost = self._results.count(0)
        return (lost / len(self._results)) * 100.0


class VideoFrameReassembler:
    """Reassembles fragmented UDP video frames without head-of-line blocking."""

    def __init__(self, ttl_s: float = FRAME_REASSEMBLY_TTL_S, max_pending: int = MAX_PENDING_FRAMES) -> None:
        self._ttl_s = ttl_s
        self._max_pending = max_pending
        self._pending: dict[int, tuple[float, int, int, dict[int, bytes]]] = {}

    def add_fragment(
        self, frame_id: int, frag_idx: int, frag_cnt: int, source: int, data: bytes, now: float | None = None
    ) -> tuple[int, int, int, bytes] | None:
        ts = time.monotonic() if now is None else now
        self._evict_stale(ts)

        entry = self._pending.get(frame_id)
        if entry is None:
            if len(self._pending) >= self._max_pending:
                oldest_id = min(self._pending, key=lambda fid: self._pending[fid][0])
                self._pending.pop(oldest_id, None)
            entry = (ts, frag_cnt, source, {})
            self._pending[frame_id] = entry

        created_at, expected_cnt, src, frags = entry
        if expected_cnt != frag_cnt:
            self._pending.pop(frame_id, None)
            return None
        frags[frag_idx] = data
        if len(frags) < expected_cnt:
            return None

        self._pending.pop(frame_id, None)
        full = b"".join(frags[i] for i in range(expected_cnt))
        if len(full) < UDP_VIDEO_META_STRUCT.size:
            return None
        width, height = UDP_VIDEO_META_STRUCT.unpack_from(full, 0)
        jpeg = full[UDP_VIDEO_META_STRUCT.size :]
        return src, width, height, jpeg

    def _evict_stale(self, now: float) -> None:
        stale = [fid for fid, (ts, _, _, _) in self._pending.items() if (now - ts) > self._ttl_s]
        for fid in stale:
            self._pending.pop(fid, None)


class _UdpMediaProtocol(asyncio.DatagramProtocol):
    def __init__(self, channel: "UdpMediaChannel") -> None:
        self._channel = channel

    def datagram_received(self, data: bytes, addr: tuple[str, int]) -> None:
        self._channel._on_datagram(data, addr)

    def error_received(self, exc: Exception) -> None:
        logger.debug("UDP media socket error: %s", exc)


class UdpMediaChannel:
    """Asyncio encrypted UDP media socket for voice/video/screen calls with RTT and loss telemetry."""

    def __init__(
        self,
        key: bytes,
        local_port: int = 47892,
        on_audio: Callable[[bytes], None] | None = None,
        on_video: Callable[[int, int, int, bytes], None] | None = None,
    ) -> None:
        if len(key) != 32:
            raise ValueError("UDP media key must be 32 bytes for AES-256-GCM")
        self._aesgcm = AESGCM(key)
        self._sender_salt = os.urandom(4)
        self._preferred_port = local_port
        self.on_audio = on_audio
        self.on_video = on_video

        self._transport: asyncio.DatagramTransport | None = None
        self.bound_port: int = 0
        self._peer_addr: tuple[str, int] | None = None

        self._seq = 0
        self._frame_id = 0
        self._loss = _SequenceLossTracker()
        self._reassembler = VideoFrameReassembler()
        self._last_rx_mono: float = 0.0
        self._rtt_ms: float = 0.0
        self._closed = False

    async def start(self) -> int:
        loop = asyncio.get_running_loop()
        for port in (self._preferred_port, 0):
            try:
                transport, _ = await loop.create_datagram_endpoint(
                    lambda: _UdpMediaProtocol(self),
                    local_addr=("0.0.0.0", port),
                )
                self._transport = transport
                sockname = transport.get_extra_info("sockname")
                self.bound_port = int(sockname[1]) if sockname else port
                return self.bound_port
            except OSError:
                if port == 0:
                    raise
        return 0

    def set_peer(self, host: str, port: int) -> None:
        if host and port > 0:
            self._peer_addr = (host, int(port))

    @property
    def is_active(self) -> bool:
        return self._last_rx_mono > 0 and (time.monotonic() - self._last_rx_mono) < UDP_ACTIVE_TIMEOUT_S

    def get_stats(self) -> tuple[bool, float, float]:
        return self.is_active, self._rtt_ms, self._loss.loss_pct

    def _next_seq(self) -> int:
        self._seq = (self._seq + 1) & 0xFFFFFFFF
        return self._seq

    def _send_raw(self, packet: bytes) -> bool:
        if self._closed or self._transport is None or self._peer_addr is None:
            return False
        try:
            self._transport.sendto(packet, self._peer_addr)
            return True
        except Exception:
            return False

    def send_probe(self) -> bool:
        payload = struct.pack("!Q", int(time.monotonic() * 1000))
        pkt = encrypt_udp_packet(self._aesgcm, self._sender_salt, KIND_PROBE_PING, self._next_seq(), payload)
        return self._send_raw(pkt)

    def send_audio(self, pcm_bytes: bytes) -> bool:
        if not pcm_bytes:
            return False
        pkt = encrypt_udp_packet(self._aesgcm, self._sender_salt, KIND_AUDIO, self._next_seq(), pcm_bytes)
        return self._send_raw(pkt)

    def send_video(self, source: int, width: int, height: int, jpeg_bytes: bytes) -> bool:
        if not jpeg_bytes:
            return False
        combined = UDP_VIDEO_META_STRUCT.pack(width & 0xFFFF, height & 0xFFFF) + jpeg_bytes
        frag_cnt = (len(combined) + UDP_MAX_FRAG_BYTES - 1) // UDP_MAX_FRAG_BYTES
        if frag_cnt <= 0 or frag_cnt > UDP_MAX_FRAGS:
            return False
        self._frame_id = (self._frame_id + 1) & 0xFFFF
        fid = self._frame_id
        ok = True
        for idx in range(frag_cnt):
            start = idx * UDP_MAX_FRAG_BYTES
            chunk = combined[start : start + UDP_MAX_FRAG_BYTES]
            pkt = encrypt_udp_packet(
                self._aesgcm,
                self._sender_salt,
                KIND_VIDEO,
                self._next_seq(),
                chunk,
                frame_id=fid,
                frag_idx=idx,
                frag_cnt=frag_cnt,
                source=source,
            )
            if not self._send_raw(pkt):
                ok = False
        return ok

    def _on_datagram(self, raw: bytes, addr: tuple[str, int]) -> None:
        if self._closed:
            return
        pkt = decrypt_udp_packet(self._aesgcm, raw)
        if pkt is None:
            return
        # Valid authenticated packet: learn NAT-mapped peer endpoint & update liveness
        self._peer_addr = addr
        self._last_rx_mono = time.monotonic()

        if pkt.kind == KIND_PROBE_PING and len(pkt.payload) == 8:
            pong = encrypt_udp_packet(
                self._aesgcm, self._sender_salt, KIND_PROBE_PONG, self._next_seq(), pkt.payload
            )
            self._send_raw(pong)
            return

        if pkt.kind == KIND_PROBE_PONG and len(pkt.payload) == 8:
            (sent_ms,) = struct.unpack("!Q", pkt.payload)
            now_ms_mono = int(time.monotonic() * 1000)
            if now_ms_mono >= sent_ms:
                sample = float(now_ms_mono - sent_ms)
                self._rtt_ms = sample if self._rtt_ms <= 0 else (0.3 * sample + 0.7 * self._rtt_ms)
            return

        self._loss.record(pkt.seq)

        if pkt.kind == KIND_AUDIO:
            if self.on_audio is not None:
                self.on_audio(pkt.payload)
            return

        if pkt.kind == KIND_VIDEO:
            assembled = self._reassembler.add_fragment(
                pkt.frame_id, pkt.frag_idx, pkt.frag_cnt, pkt.source, pkt.payload
            )
            if assembled is not None and self.on_video is not None:
                src, w, h, jpeg = assembled
                self.on_video(src, w, h, jpeg)

    def close(self) -> None:
        self._closed = True
        if self._transport is not None:
            try:
                self._transport.close()
            except Exception:
                pass
            self._transport = None
