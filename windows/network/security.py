"""Device cryptographic identity, TLS 1.3 context factory, mutual auth, and path safety."""

from __future__ import annotations

import base64
import hashlib
import os
import re
import secrets
import ssl
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from pathlib import Path

from cryptography import x509
from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import NameOID

from windows.network.protocol import AUTH_CONTEXT_LABEL

WINDOWS_RESERVED_NAMES = frozenset(
    {
        "CON",
        "PRN",
        "AUX",
        "NUL",
        *(f"COM{i}" for i in range(1, 10)),
        *(f"LPT{i}" for i in range(1, 10)),
    }
)

_DRIVE_PREFIX_RE = re.compile(r"^[A-Za-z]:")


class SecurityError(Exception):
    """Raised when TLS, identity, signature, or path validation fails."""


@dataclass
class DeviceIdentity:
    """Persistent ECDSA P-256 identity and self-signed X.509 v3 certificate."""

    cert_path: Path
    key_path: Path
    private_key: ec.EllipticCurvePrivateKey
    certificate: x509.Certificate
    cert_der: bytes
    fingerprint: str  # 64-char lowercase hex SHA-256 of DER cert

    @property
    def short_fingerprint(self) -> str:
        return self.fingerprint[:16]

    @property
    def cert_der_b64(self) -> str:
        return base64.b64encode(self.cert_der).decode("ascii")

    def sign_client_auth(self, server_cert_der: bytes, client_nonce_bytes: bytes) -> str:
        """Sign SHA-256(server_cert_der || client_nonce || KSP1-AUTH) for mutual auth."""
        digest = compute_auth_digest(server_cert_der, client_nonce_bytes)
        sig = self.private_key.sign(digest, ec.ECDSA(hashes.SHA256()))
        return base64.b64encode(sig).decode("ascii")

    def build_server_ssl_context(self) -> ssl.SSLContext:
        """Create TLS 1.3 server context presenting this device's certificate."""
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.minimum_version = ssl.TLSVersion.TLSv1_3
        ctx.load_cert_chain(certfile=str(self.cert_path), keyfile=str(self.key_path))
        ctx.check_hostname = False
        # Client authenticates cryptographically via HELLO ECDSA signature bound to server cert.
        ctx.verify_mode = ssl.CERT_NONE
        return ctx

    def build_client_ssl_context(self) -> ssl.SSLContext:
        """Create TLS 1.3 client context; peer fingerprint is pinned right after handshake."""
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        ctx.minimum_version = ssl.TLSVersion.TLSv1_3
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_NONE
        return ctx


def compute_fingerprint(cert_der: bytes) -> str:
    return hashlib.sha256(cert_der).hexdigest().lower()


def compute_auth_digest(server_cert_der: bytes, client_nonce_bytes: bytes) -> bytes:
    hasher = hashlib.sha256()
    hasher.update(server_cert_der)
    hasher.update(client_nonce_bytes)
    hasher.update(AUTH_CONTEXT_LABEL)
    return hasher.digest()


def generate_nonce(length: int = 32) -> bytes:
    return secrets.token_bytes(length)


def verify_client_auth(
    server_cert_der: bytes,
    client_cert_der_b64: str,
    client_nonce_hex: str,
    auth_signature_b64: str,
    claimed_fingerprint: str,
) -> str:
    """Verify client's X.509 cert and ECDSA signature bound to the TLS server cert.

    Returns the verified 64-char SHA-256 fingerprint.
    """
    try:
        client_cert_der = base64.b64decode(client_cert_der_b64, validate=True)
        client_nonce = bytes.fromhex(client_nonce_hex)
        signature = base64.b64decode(auth_signature_b64, validate=True)
    except Exception as exc:
        raise SecurityError(f"Malformed client auth encoding: {exc}") from exc

    if len(client_nonce) < 16:
        raise SecurityError("Client auth nonce too short")

    actual_fp = compute_fingerprint(client_cert_der)
    if actual_fp != claimed_fingerprint.lower():
        raise SecurityError("Client fingerprint mismatch against presented certificate")

    try:
        cert = x509.load_der_x509_certificate(client_cert_der)
    except Exception as exc:
        raise SecurityError(f"Invalid client X.509 certificate: {exc}") from exc

    pub_key = cert.public_key()
    if not isinstance(pub_key, ec.EllipticCurvePublicKey):
        raise SecurityError("Client certificate must use ECDSA P-256 key")

    digest = compute_auth_digest(server_cert_der, client_nonce)
    try:
        pub_key.verify(signature, digest, ec.ECDSA(hashes.SHA256()))
    except InvalidSignature as exc:
        raise SecurityError("Invalid client mutual-auth signature") from exc

    return actual_fp


def load_or_create_identity(identity_dir: Path, device_id: str, device_name: str) -> DeviceIdentity:
    """Load persisted ECDSA P-256 identity or generate a new self-signed X.509 v3 cert."""
    identity_dir.mkdir(parents=True, exist_ok=True)
    cert_path = identity_dir / "device_cert.pem"
    key_path = identity_dir / "device_key.pem"

    if cert_path.exists() and key_path.exists():
        try:
            key = serialization.load_pem_private_key(key_path.read_bytes(), password=None)
            cert = x509.load_pem_x509_certificate(cert_path.read_bytes())
            if isinstance(key, ec.EllipticCurvePrivateKey):
                cert_der = cert.public_bytes(serialization.Encoding.DER)
                return DeviceIdentity(
                    cert_path=cert_path,
                    key_path=key_path,
                    private_key=key,
                    certificate=cert,
                    cert_der=cert_der,
                    fingerprint=compute_fingerprint(cert_der),
                )
        except Exception:
            pass

    private_key = ec.generate_private_key(ec.SECP256R1())
    now = datetime.now(timezone.utc)
    cn = f"KOY-{device_id[:16]}"
    subject = issuer = x509.Name(
        [
            x509.NameAttribute(NameOID.ORGANIZATION_NAME, "KOY SHARE"),
            x509.NameAttribute(NameOID.COMMON_NAME, cn),
        ]
    )
    cert = (
        x509.CertificateBuilder()
        .subject_name(subject)
        .issuer_name(issuer)
        .public_key(private_key.public_key())
        .serial_number(x509.random_serial_number())
        .not_valid_before(now - timedelta(days=1))
        .not_valid_after(now + timedelta(days=3650))
        .add_extension(x509.BasicConstraints(ca=False, path_length=None), critical=True)
        .add_extension(
            x509.KeyUsage(
                digital_signature=True,
                key_encipherment=False,
                content_commitment=False,
                data_encipherment=False,
                key_agreement=True,
                key_cert_sign=False,
                crl_sign=False,
                encipher_only=False,
                decipher_only=False,
            ),
            critical=True,
        )
        .sign(private_key=private_key, algorithm=hashes.SHA256())
    )

    key_pem = private_key.private_bytes(
        encoding=serialization.Encoding.PEM,
        format=serialization.PrivateFormat.PKCS8,
        encryption_algorithm=serialization.NoEncryption(),
    )
    cert_pem = cert.public_bytes(serialization.Encoding.PEM)

    key_path.write_bytes(key_pem)
    cert_path.write_bytes(cert_pem)
    try:
        os.chmod(key_path, 0o600)
    except OSError:
        pass

    cert_der = cert.public_bytes(serialization.Encoding.DER)
    return DeviceIdentity(
        cert_path=cert_path,
        key_path=key_path,
        private_key=private_key,
        certificate=cert,
        cert_der=cert_der,
        fingerprint=compute_fingerprint(cert_der),
    )


def sanitize_relative_path(raw_path: str) -> str:
    """Validate and normalize a wire relative path, raising SecurityError on unsafe paths."""
    if not raw_path or "\x00" in raw_path:
        raise SecurityError("Empty path or NUL byte detected")

    # Reject control characters
    if any(ord(ch) < 0x20 for ch in raw_path):
        raise SecurityError(f"Control character in path: {raw_path!r}")

    # Reject Windows drive letters and UNC/absolute prefixes BEFORE normalizing
    if raw_path.startswith(("/", "\\")):
        raise SecurityError(f"Absolute path rejected: {raw_path!r}")
    if _DRIVE_PREFIX_RE.match(raw_path):
        raise SecurityError(f"Drive-prefixed path rejected: {raw_path!r}")

    normalized = raw_path.replace("\\", "/")
    if normalized.startswith("/") or normalized.endswith("/"):
        raise SecurityError(f"Invalid leading/trailing slash: {raw_path!r}")

    parts = normalized.split("/")
    for part in parts:
        if not part or part in (".", ".."):
            raise SecurityError(f"Traversal or empty segment in path: {raw_path!r}")
        if part.endswith(".") or part.endswith(" "):
            raise SecurityError(f"Invalid trailing dot/space in segment: {part!r}")
        stem = part.split(".", 1)[0].upper()
        if stem in WINDOWS_RESERVED_NAMES:
            raise SecurityError(f"Reserved Windows filename rejected: {part!r}")
        if any(ch in '<>:"|?*' for ch in part):
            raise SecurityError(f"Illegal filename character in segment: {part!r}")

    return "/".join(parts)


def resolve_safe_destination(root_dir: Path, relative_path: str) -> Path:
    """Return canonical destination Path guaranteed to reside inside root_dir."""
    clean_rel = sanitize_relative_path(relative_path)
    root_resolved = root_dir.resolve()
    candidate = (root_resolved / Path(*clean_rel.split("/"))).resolve()
    try:
        candidate.relative_to(root_resolved)
    except ValueError as exc:
        raise SecurityError(f"Path escapes destination root: {relative_path!r}") from exc
    return candidate


def format_fingerprint_short(fingerprint: str) -> str:
    """Human-readable colon-grouped preview for approval dialogs."""
    fp = fingerprint.upper()
    return ":".join(fp[i : i + 4] for i in range(0, min(len(fp), 24), 4))
