"""Security tests: ECDSA identity, TLS 1.3 handshake, mutual auth, and path safety."""

from __future__ import annotations

import asyncio
import json
from pathlib import Path

import pytest

from windows.network.protocol import FrameType
from windows.network.security import (
    SecurityError,
    compute_fingerprint,
    generate_nonce,
    load_or_create_identity,
    resolve_safe_destination,
    sanitize_relative_path,
    verify_client_auth,
)
from windows.network.server import KoyShareServer
from windows.network.transport import TcpTlsConnection, open_tcp_tls_connection


def test_path_validation_vectors(repo_root: Path) -> None:
    vectors = json.loads((repo_root / "shared/protocol/test_vectors.json").read_text(encoding="utf-8"))
    for valid_path in vectors["path_validation"]["valid"]:
        assert sanitize_relative_path(valid_path) == valid_path
    for invalid_path in vectors["path_validation"]["invalid"]:
        with pytest.raises(SecurityError):
            sanitize_relative_path(invalid_path)


def test_resolve_safe_destination_stays_inside_root(tmp_path: Path) -> None:
    dest_root = tmp_path / "downloads"
    dest_root.mkdir()
    resolved = resolve_safe_destination(dest_root, "folder/sub/item.bin")
    assert resolved == (dest_root / "folder" / "sub" / "item.bin").resolve()
    with pytest.raises(SecurityError):
        resolve_safe_destination(dest_root, "../escape.bin")


def test_identity_persists_and_mutual_auth_verifies(tmp_path: Path) -> None:
    id1 = load_or_create_identity(tmp_path / "srv", "server-uuid-1234", "Server")
    id1_reload = load_or_create_identity(tmp_path / "srv", "server-uuid-1234", "Server")
    assert id1.fingerprint == id1_reload.fingerprint
    assert len(id1.fingerprint) == 64

    client = load_or_create_identity(tmp_path / "cli", "client-uuid-5678", "Client")
    nonce = generate_nonce(32)
    sig = client.sign_client_auth(id1.cert_der, nonce)
    verified = verify_client_auth(
        server_cert_der=id1.cert_der,
        client_cert_der_b64=client.cert_der_b64,
        client_nonce_hex=nonce.hex(),
        auth_signature_b64=sig,
        claimed_fingerprint=client.fingerprint,
    )
    assert verified == client.fingerprint

    # Wrong server cert binding must fail (MITM prevention)
    other_srv = load_or_create_identity(tmp_path / "other", "other-uuid", "Other")
    with pytest.raises(SecurityError):
        verify_client_auth(
            server_cert_der=other_srv.cert_der,
            client_cert_der_b64=client.cert_der_b64,
            client_nonce_hex=nonce.hex(),
            auth_signature_b64=sig,
            claimed_fingerprint=client.fingerprint,
        )

    # Tampered claimed fingerprint must fail
    with pytest.raises(SecurityError):
        verify_client_auth(
            server_cert_der=id1.cert_der,
            client_cert_der_b64=client.cert_der_b64,
            client_nonce_hex=nonce.hex(),
            auth_signature_b64=sig,
            claimed_fingerprint="0" * 64,
        )


@pytest.mark.asyncio
async def test_tls13_handshake_and_hello_mutual_auth(tmp_path: Path) -> None:
    srv_id = load_or_create_identity(tmp_path / "srv", "srv-01", "ServerPC")
    cli_id = load_or_create_identity(tmp_path / "cli", "cli-01", "ClientPC")
    verified_peer_fp: list[str] = []
    negotiated_tls: list[str] = []

    async def handle(conn: TcpTlsConnection) -> None:
        negotiated_tls.append(conn.tls_version)
        frame = await conn.recv_frame()
        assert frame.frame_type == FrameType.HELLO
        hello = frame.json()
        fp = verify_client_auth(
            server_cert_der=srv_id.cert_der,
            client_cert_der_b64=hello["cert_der_b64"],
            client_nonce_hex=hello["client_nonce"],
            auth_signature_b64=hello["auth_signature_b64"],
            claimed_fingerprint=hello["fingerprint"],
        )
        verified_peer_fp.append(fp)
        await conn.send_json(
            FrameType.HELLO_ACK,
            {
                "protocol": "KSP/1.0",
                "device_id": "srv-01",
                "device_name": "ServerPC",
                "device_type": "desktop",
                "os": "windows",
                "fingerprint": srv_id.fingerprint,
            },
        )

    server = KoyShareServer(srv_id, handle, host="127.0.0.1", port=0)
    port = await server.start()
    try:
        conn = await open_tcp_tls_connection("127.0.0.1", port, cli_id.build_client_ssl_context())
        assert conn.tls_version == "TLSv1.3"
        assert compute_fingerprint(conn.peer_cert_der) == srv_id.fingerprint

        nonce = generate_nonce(32)
        await conn.send_json(
            FrameType.HELLO,
            {
                "protocol": "KSP/1.0",
                "device_id": "cli-01",
                "device_name": "ClientPC",
                "device_type": "laptop",
                "os": "windows",
                "fingerprint": cli_id.fingerprint,
                "cert_der_b64": cli_id.cert_der_b64,
                "client_nonce": nonce.hex(),
                "auth_signature_b64": cli_id.sign_client_auth(conn.peer_cert_der, nonce),
            },
        )
        ack = await conn.recv_frame()
        assert ack.frame_type == FrameType.HELLO_ACK
        assert ack.json()["fingerprint"] == srv_id.fingerprint
        await conn.close()
    finally:
        await server.stop()

    assert negotiated_tls == ["TLSv1.3"]
    assert verified_peer_fp == [cli_id.fingerprint]
