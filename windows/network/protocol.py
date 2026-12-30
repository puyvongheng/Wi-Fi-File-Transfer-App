"""KSP/1.0 binary framing, FILE_CHUNK payload, and UDP discovery beacon codec.

Must remain byte-for-byte compatible with shared/protocol/PROTOCOL_SPEC.md
and android/core/.../KspProtocol.kt.
"""

from __future__ import annotations

import asyncio
import json
import struct
from dataclasses import dataclass
from enum import IntEnum
from typing import Any

PROTOCOL_LABEL = "KSP/1.0"
PROTOCOL_VERSION = 1
FRAME_MAGIC = b"KS"
FRAME_HEADER_STRUCT = struct.Struct(">2sBBBHI")  # 11 bytes
FRAME_HEADER_SIZE = FRAME_HEADER_STRUCT.size
CHUNK_HEADER_STRUCT = struct.Struct(">IQ")  # 12 bytes: item_index (u32), offset (u64)
CHUNK_HEADER_SIZE = CHUNK_HEADER_STRUCT.size
MEDIA_AUDIO_HEADER_STRUCT = struct.Struct(">Q")  # 8 bytes: timestamp_ms (u64)
MEDIA_AUDIO_HEADER_SIZE = MEDIA_AUDIO_HEADER_STRUCT.size
MEDIA_VIDEO_HEADER_STRUCT = struct.Struct(">QBHH")  # 13 bytes: ts_ms(u64), src(u8), w(u16), h(u16)
MEDIA_VIDEO_HEADER_SIZE = MEDIA_VIDEO_HEADER_STRUCT.size

DEFAULT_AUDIO_RATE_HZ = 16000
DEFAULT_AUDIO_CHANNELS = 1
VIDEO_SOURCE_CAMERA = 1
VIDEO_SOURCE_SCREEN = 2

MAX_FRAME_PAYLOAD_BYTES = 64 * 1024 * 1024  # 64 MiB (supports huge folder manifests)
DEFAULT_CHUNK_SIZE_BYTES = 512 * 1024  # 512 KiB
MIN_CHUNK_SIZE_BYTES = 64 * 1024  # 64 KiB
MAX_CHUNK_SIZE_BYTES = 4 * 1024 * 1024  # 4 MiB

DISCOVERY_MAGIC = b"KOYD"
DISCOVERY_VERSION = 1
DISCOVERY_HEADER_STRUCT = struct.Struct(">4sBBH")  # 8 bytes
DISCOVERY_MULTICAST_IPV4 = "239.255.77.88"
DISCOVERY_BROADCAST_IPV4 = "255.255.255.255"
DEFAULT_TCP_PORT = 47890
DEFAULT_UDP_PORT = 47891
DEFAULT_QUIC_PORT = 47892
MDNS_SERVICE_TYPE = "_koyshare._tcp.local."
AUTH_CONTEXT_LABEL = b"KSP1-AUTH"
PART_FILE_SUFFIX = ".koypart"


class FrameType(IntEnum):
    HELLO = 0x01
    HELLO_ACK = 0x02
    TRANSFER_OFFER = 0x03
    TRANSFER_ACCEPT = 0x04
    TRANSFER_REJECT = 0x05
    FILE_START = 0x06
    FILE_CHUNK = 0x07
    FILE_END = 0x08
    FILE_ACK = 0x09
    TRANSFER_PAUSE = 0x0A
    TRANSFER_RESUME = 0x0B
    TRANSFER_CANCEL = 0x0C
    TRANSFER_COMPLETE = 0x0D
    PING = 0x0E
    PONG = 0x0F
    TEXT_MESSAGE = 0x10
    RESUME_QUERY = 0x11
    RESUME_STATE = 0x12
    GROUP_SYNC = 0x13
    PROFILE_SYNC = 0x14
    MESSAGE_RECEIPT = 0x15
    TYPING_INDICATOR = 0x16
    MESSAGE_DELETE = 0x17
    CALL_INVITE = 0x20
    CALL_ACCEPT = 0x21
    CALL_REJECT = 0x22
    CALL_END = 0x23
    CALL_STATE = 0x24
    MEDIA_AUDIO = 0x25
    MEDIA_VIDEO = 0x26
    ERROR = 0x7F


class BeaconType(IntEnum):
    ANNOUNCE = 0x01
    PROBE = 0x02
    BYE = 0x03


class ProtocolError(Exception):
    """Raised on malformed KSP/1.0 frames or discovery packets."""


@dataclass(slots=True)
class Frame:
    frame_type: FrameType
    payload: bytes
    sequence: int = 0
    flags: int = 0

    def json(self) -> dict[str, Any]:
        if not self.payload:
            return {}
        try:
            obj = json.loads(self.payload.decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError) as exc:
            raise ProtocolError(f"Invalid JSON in {self.frame_type.name} frame: {exc}") from exc
        if not isinstance(obj, dict):
            raise ProtocolError(f"Expected JSON object in {self.frame_type.name} frame")
        return obj


def encode_frame(
    frame_type: FrameType,
    payload: bytes,
    sequence: int = 0,
    flags: int = 0,
) -> bytes:
    """Encode a KSP/1.0 frame header + payload."""
    if len(payload) > MAX_FRAME_PAYLOAD_BYTES:
        raise ProtocolError(
            f"Payload length {len(payload)} exceeds limit {MAX_FRAME_PAYLOAD_BYTES}"
        )
    header = FRAME_HEADER_STRUCT.pack(
        FRAME_MAGIC,
        PROTOCOL_VERSION,
        int(frame_type),
        flags & 0xFF,
        sequence & 0xFFFF,
        len(payload),
    )
    return header + payload


def encode_json_frame(
    frame_type: FrameType,
    obj: dict[str, Any],
    sequence: int = 0,
    flags: int = 0,
) -> bytes:
    """Encode a UTF-8 JSON control frame deterministically."""
    payload = json.dumps(obj, separators=(",", ":"), sort_keys=True, ensure_ascii=False).encode(
        "utf-8"
    )
    return encode_frame(frame_type, payload, sequence=sequence, flags=flags)


def encode_chunk_payload(item_index: int, offset: int, data: bytes | memoryview) -> bytes:
    """Encode binary FILE_CHUNK payload: [item_index:u32][offset:u64][data]."""
    return CHUNK_HEADER_STRUCT.pack(item_index, offset) + bytes(data)


def decode_chunk_payload(payload: bytes) -> tuple[int, int, memoryview]:
    """Decode binary FILE_CHUNK payload without copying the chunk slice."""
    if len(payload) < CHUNK_HEADER_SIZE:
        raise ProtocolError(f"FILE_CHUNK payload too short: {len(payload)}")
    item_index, offset = CHUNK_HEADER_STRUCT.unpack_from(payload, 0)
    return item_index, offset, memoryview(payload)[CHUNK_HEADER_SIZE:]


def encode_media_audio(timestamp_ms: int, pcm_bytes: bytes | memoryview) -> bytes:
    """Encode MEDIA_AUDIO payload: [timestamp_ms:u64 BE][16kHz 16-bit LE mono PCM]."""
    return MEDIA_AUDIO_HEADER_STRUCT.pack(timestamp_ms & 0xFFFFFFFFFFFFFFFF) + bytes(pcm_bytes)


def decode_media_audio(payload: bytes) -> tuple[int, bytes]:
    """Decode MEDIA_AUDIO payload into (timestamp_ms, pcm_bytes)."""
    if len(payload) < MEDIA_AUDIO_HEADER_SIZE:
        raise ProtocolError(f"MEDIA_AUDIO payload too short: {len(payload)}")
    (ts_ms,) = MEDIA_AUDIO_HEADER_STRUCT.unpack_from(payload, 0)
    return ts_ms, payload[MEDIA_AUDIO_HEADER_SIZE:]


def encode_media_video(
    timestamp_ms: int,
    source: int,
    width: int,
    height: int,
    jpeg_bytes: bytes | memoryview,
) -> bytes:
    """Encode MEDIA_VIDEO payload: [ts_ms:u64 BE][source:u8][width:u16 BE][height:u16 BE][JPEG]."""
    header = MEDIA_VIDEO_HEADER_STRUCT.pack(
        timestamp_ms & 0xFFFFFFFFFFFFFFFF,
        source & 0xFF,
        width & 0xFFFF,
        height & 0xFFFF,
    )
    return header + bytes(jpeg_bytes)


def decode_media_video(payload: bytes) -> tuple[int, int, int, int, bytes]:
    """Decode MEDIA_VIDEO payload into (timestamp_ms, source, width, height, jpeg_bytes)."""
    if len(payload) < MEDIA_VIDEO_HEADER_SIZE:
        raise ProtocolError(f"MEDIA_VIDEO payload too short: {len(payload)}")
    ts_ms, src, width, height = MEDIA_VIDEO_HEADER_STRUCT.unpack_from(payload, 0)
    return ts_ms, src, width, height, payload[MEDIA_VIDEO_HEADER_SIZE:]


def decode_frame_header(header: bytes) -> tuple[FrameType, int, int, int]:
    """Validate and unpack an 11-byte frame header."""
    if len(header) != FRAME_HEADER_SIZE:
        raise ProtocolError(f"Expected {FRAME_HEADER_SIZE}-byte header, got {len(header)}")
    magic, version, ftype_raw, flags, seq, length = FRAME_HEADER_STRUCT.unpack(header)
    if magic != FRAME_MAGIC:
        raise ProtocolError(f"Invalid frame magic: {magic!r}")
    if version != PROTOCOL_VERSION:
        raise ProtocolError(f"Unsupported protocol version: {version}")
    if length > MAX_FRAME_PAYLOAD_BYTES:
        raise ProtocolError(f"Frame payload length {length} exceeds maximum {MAX_FRAME_PAYLOAD_BYTES}")
    try:
        ftype = FrameType(ftype_raw)
    except ValueError as exc:
        raise ProtocolError(f"Unknown frame type: 0x{ftype_raw:02x}") from exc
    return ftype, flags, seq, length


def decode_frame(raw: bytes) -> Frame:
    """Decode a single complete frame from raw bytes."""
    if len(raw) < FRAME_HEADER_SIZE:
        raise ProtocolError("Truncated frame header")
    ftype, flags, seq, length = decode_frame_header(raw[:FRAME_HEADER_SIZE])
    if len(raw) < FRAME_HEADER_SIZE + length:
        raise ProtocolError("Truncated frame payload")
    payload = raw[FRAME_HEADER_SIZE : FRAME_HEADER_SIZE + length]
    return Frame(frame_type=ftype, payload=payload, sequence=seq, flags=flags)


async def read_frame(reader: asyncio.StreamReader) -> Frame:
    """Read a complete KSP/1.0 frame from an asyncio StreamReader."""
    header = await reader.readexactly(FRAME_HEADER_SIZE)
    ftype, flags, seq, length = decode_frame_header(header)
    payload = await reader.readexactly(length) if length > 0 else b""
    return Frame(frame_type=ftype, payload=payload, sequence=seq, flags=flags)


def encode_udp_beacon(beacon_type: BeaconType, payload: dict[str, Any]) -> bytes:
    """Encode a UDP discovery packet (KOYD + v1 + type + len + JSON)."""
    raw = json.dumps(payload, separators=(",", ":"), sort_keys=True, ensure_ascii=False).encode(
        "utf-8"
    )
    if len(raw) > 65500:
        raise ProtocolError(f"UDP beacon payload too large: {len(raw)}")
    return DISCOVERY_HEADER_STRUCT.pack(DISCOVERY_MAGIC, DISCOVERY_VERSION, int(beacon_type), len(raw)) + raw


def decode_udp_beacon(packet: bytes) -> tuple[BeaconType, dict[str, Any]]:
    """Decode and validate a UDP discovery packet."""
    if len(packet) < DISCOVERY_HEADER_STRUCT.size:
        raise ProtocolError("UDP beacon too short")
    magic, version, btype_raw, length = DISCOVERY_HEADER_STRUCT.unpack_from(packet, 0)
    if magic != DISCOVERY_MAGIC:
        raise ProtocolError(f"Invalid UDP beacon magic: {magic!r}")
    if version != DISCOVERY_VERSION:
        raise ProtocolError(f"Unsupported UDP beacon version: {version}")
    end = DISCOVERY_HEADER_STRUCT.size + length
    if len(packet) < end:
        raise ProtocolError("Truncated UDP beacon JSON")
    try:
        btype = BeaconType(btype_raw)
        obj = json.loads(packet[DISCOVERY_HEADER_STRUCT.size : end].decode("utf-8"))
    except (ValueError, UnicodeDecodeError, json.JSONDecodeError) as exc:
        raise ProtocolError(f"Malformed UDP beacon: {exc}") from exc
    if not isinstance(obj, dict):
        raise ProtocolError("UDP beacon payload must be a JSON object")
    return btype, obj
