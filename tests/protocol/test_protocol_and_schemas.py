"""Cross-platform KSP/1.0 wire protocol and JSON Schema compliance tests."""

from __future__ import annotations

import json
from pathlib import Path

import jsonschema
import pytest

from windows.network.protocol import (
    BeaconType,
    FrameType,
    ProtocolError,
    decode_chunk_payload,
    decode_frame,
    decode_media_audio,
    decode_media_video,
    decode_udp_beacon,
    encode_chunk_payload,
    encode_frame,
    encode_media_audio,
    encode_media_video,
    encode_udp_beacon,
)


def _load_vectors(repo_root: Path) -> dict:
    return json.loads((repo_root / "shared/protocol/test_vectors.json").read_text(encoding="utf-8"))


def test_constants_and_schemas_are_valid(repo_root: Path) -> None:
    constants = json.loads((repo_root / "shared/protocol/constants.json").read_text(encoding="utf-8"))
    assert constants["protocol_label"] == "KSP/1.0"
    assert constants["frame_header_size"] == 11
    for schema_file in (repo_root / "shared/schemas").glob("*.schema.json"):
        schema = json.loads(schema_file.read_text(encoding="utf-8"))
        jsonschema.Draft202012Validator.check_schema(schema)


def test_golden_frames_roundtrip(repo_root: Path) -> None:
    vectors = _load_vectors(repo_root)
    for vec in vectors["frames"]:
        raw = bytes.fromhex(vec["frame_hex"])
        frame = decode_frame(raw)
        assert int(frame.frame_type) == vec["frame_type"]
        assert frame.flags == vec["flags"]
        assert frame.sequence == vec["sequence"]

        if frame.frame_type == FrameType.FILE_CHUNK:
            idx, offset, data = decode_chunk_payload(frame.payload)
            assert idx == vec["item_index"]
            assert offset == vec["offset"]
            assert bytes(data).hex() == vec["data_hex"]
            reencoded = encode_frame(
                frame.frame_type,
                encode_chunk_payload(idx, offset, data),
                sequence=frame.sequence,
                flags=frame.flags,
            )
            assert reencoded.hex() == vec["frame_hex"]
        elif frame.frame_type == FrameType.MEDIA_AUDIO:
            ts_ms, pcm = decode_media_audio(frame.payload)
            assert ts_ms == vec["timestamp_ms"]
            assert pcm.hex() == vec["pcm_hex"]
            reencoded = encode_frame(
                frame.frame_type,
                encode_media_audio(ts_ms, pcm),
                sequence=frame.sequence,
                flags=frame.flags,
            )
            assert reencoded.hex() == vec["frame_hex"]
        elif frame.frame_type == FrameType.MEDIA_VIDEO:
            ts_ms, src, width, height, jpeg = decode_media_video(frame.payload)
            assert ts_ms == vec["timestamp_ms"]
            assert src == vec["source"]
            assert width == vec["width"]
            assert height == vec["height"]
            assert jpeg.hex() == vec["jpeg_hex"]
            reencoded = encode_frame(
                frame.frame_type,
                encode_media_video(ts_ms, src, width, height, jpeg),
                sequence=frame.sequence,
                flags=frame.flags,
            )
            assert reencoded.hex() == vec["frame_hex"]
        else:
            assert frame.payload.decode("utf-8") == vec["payload_utf8"]
            reencoded = encode_frame(
                frame.frame_type,
                frame.payload,
                sequence=frame.sequence,
                flags=frame.flags,
            )
            assert reencoded.hex() == vec["frame_hex"]


def test_golden_udp_beacon_matches_schema(repo_root: Path) -> None:
    vectors = _load_vectors(repo_root)
    schema = json.loads(
        (repo_root / "shared/schemas/discovery_beacon.schema.json").read_text(encoding="utf-8")
    )
    for vec in vectors["udp_beacons"]:
        raw = bytes.fromhex(vec["packet_hex"])
        btype, payload = decode_udp_beacon(raw)
        assert int(btype) == vec["beacon_type"]
        assert payload == vec["payload"]
        jsonschema.validate(payload, schema)
        assert encode_udp_beacon(BeaconType(vec["beacon_type"]), payload).hex() == vec["packet_hex"]


def test_rejects_bad_magic_and_truncated_frames() -> None:
    with pytest.raises(ProtocolError):
        decode_frame(b"NO\x01\x0e\x00\x00\x01\x00\x00\x00\x00")
    with pytest.raises(ProtocolError):
        decode_frame(b"KS\x01")
    with pytest.raises(ProtocolError):
        decode_frame(b"KS\x01\x0e\x00\x00\x01\x00\x00\x00\x05ab")


def test_large_transfer_offer_payload_over_8mib_succeeds() -> None:
    # Regression test for 12.9 GB Download folder with >11 MB TRANSFER_OFFER JSON manifest
    big_payload = b"{" + (b"a" * (12 * 1024 * 1024)) + b"}"
    encoded = encode_frame(FrameType.TRANSFER_OFFER, big_payload, sequence=1)
    decoded = decode_frame(encoded)
    assert decoded.frame_type == FrameType.TRANSFER_OFFER
    assert len(decoded.payload) == len(big_payload)
