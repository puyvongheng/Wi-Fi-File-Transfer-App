# KOY SHARE Protocol Specification (`KSP/1.0`)

Version: `1.0`  
Magic: `0x4B 0x53` (`"KS"`)  
Transport: TCP over TLS 1.3 (default port `47890`), optional QUIC (`47892`)  
Discovery: mDNS / DNS-SD (`_koyshare._tcp.local.`) + UDP multicast/broadcast fallback (`239.255.77.88:47891`)

## 1. Frame Format (11-byte Big-Endian Header)

Every message on a KSP/1.0 stream uses a fixed 11-byte header:

| Offset | Size | Field | Description |
|--------|------|-------|-------------|
| 0 | 2 | `magic` | ASCII `"KS"` (`0x4B, 0x53`) |
| 2 | 1 | `version` | Protocol version (`0x01`) |
| 3 | 1 | `frame_type` | Message type ID |
| 4 | 1 | `flags` | Reserved bitflags (`0x00`) |
| 5 | 2 | `sequence` | Unsigned 16-bit big-endian sequence number |
| 7 | 4 | `payload_length` | Unsigned 32-bit big-endian payload size (max `8,388,608` bytes) |

### Frame Types

| Hex | Name | Payload Format |
|-----|------|----------------|
| `0x01` | `HELLO` | UTF-8 JSON (`hello.schema.json`) |
| `0x02` | `HELLO_ACK` | UTF-8 JSON (`hello.schema.json`) |
| `0x03` | `TRANSFER_OFFER` | UTF-8 JSON (`transfer_offer.schema.json`) |
| `0x04` | `TRANSFER_ACCEPT` | UTF-8 JSON (`transfer_control.schema.json`) |
| `0x05` | `TRANSFER_REJECT` | UTF-8 JSON (`transfer_control.schema.json`) |
| `0x06` | `FILE_START` | UTF-8 JSON (`transfer_control.schema.json`) |
| `0x07` | `FILE_CHUNK` | Binary: `[item_index:u32][offset:u64][data...]` |
| `0x08` | `FILE_END` | UTF-8 JSON (`transfer_control.schema.json`) |
| `0x09` | `FILE_ACK` | UTF-8 JSON (`transfer_control.schema.json`) |
| `0x0A` | `TRANSFER_PAUSE` | UTF-8 JSON (`transfer_control.schema.json`) |
| `0x0B` | `TRANSFER_RESUME` | UTF-8 JSON (`transfer_control.schema.json`) |
| `0x0C` | `TRANSFER_CANCEL` | UTF-8 JSON (`transfer_control.schema.json`) |
| `0x0D` | `TRANSFER_COMPLETE` | UTF-8 JSON (`transfer_control.schema.json`) |
| `0x0E` | `PING` | UTF-8 JSON `{ "ts": <epoch_ms> }` |
| `0x0F` | `PONG` | UTF-8 JSON `{ "ts": <epoch_ms> }` |
| `0x10` | `TEXT_MESSAGE` | UTF-8 JSON (`text_message.schema.json`) |
| `0x11` | `RESUME_QUERY` | UTF-8 JSON (`transfer_control.schema.json`) |
| `0x12` | `RESUME_STATE` | UTF-8 JSON (`transfer_control.schema.json`) |
| `0x13` | `GROUP_SYNC` | UTF-8 JSON `{ "action": "upsert\|delete", "group_id", "name", "member_ids": [...], "updated_at_ms" }` (optional `group_id`/`group_name`/`group_member_ids` also carried on group `TEXT_MESSAGE` and `TRANSFER_OFFER` frames) |
| `0x14` | `PROFILE_SYNC` | UTF-8 JSON `{ "device_name", "avatar_b64", "updated_at_ms" }` (`avatar_b64` <= 128 KiB JPEG/PNG base64; empty string clears avatar; optional `avatar_b64` also exchanged on `HELLO`/`HELLO_ACK`) |
| `0x20` | `CALL_INVITE` | UTF-8 JSON `{ "call_id", "mode": "audio\|video\|screen", "audio_rate": 16000, "audio_channels": 1 }` |
| `0x21` | `CALL_ACCEPT` | UTF-8 JSON `{ "call_id", "mode", "audio_rate": 16000, "audio_channels": 1 }` |
| `0x22` | `CALL_REJECT` | UTF-8 JSON `{ "call_id", "reason" }` |
| `0x23` | `CALL_END` | UTF-8 JSON `{ "call_id", "reason" }` |
| `0x24` | `CALL_STATE` | UTF-8 JSON `{ "call_id", "mic_muted": bool, "video_source": "none\|camera\|screen" }` |
| `0x25` | `MEDIA_AUDIO` | Binary: `[timestamp_ms:u64 BE][raw 16 kHz 16-bit LE mono PCM]` |
| `0x26` | `MEDIA_VIDEO` | Binary: `[timestamp_ms:u64 BE][source:u8 (1=cam,2=screen)][width:u16 BE][height:u16 BE][JPEG bytes]` |
| `0x7F` | `ERROR` | UTF-8 JSON `{ "code": "...", "message": "..." }` |

## 2. `FILE_CHUNK` Binary Payload

| Offset | Size | Field | Description |
|--------|------|-------|-------------|
| 0 | 4 | `item_index` | Zero-based index into `TRANSFER_OFFER.items` (`uint32` BE) |
| 4 | 8 | `offset` | Byte offset inside the item (`uint64` BE) |
| 12 | N | `data` | Raw file bytes (64 KiB – 4 MiB, default 512 KiB) |

## 3. Discovery Protocol

### 3.1 mDNS / DNS-SD
- Service type: `_koyshare._tcp.local.` (Android NSD: `_koyshare._tcp.`)
- Instance name: `KOY-<short-device-id>`
- Port: TCP/TLS listening port (default `47890`)
- TXT records:
  - `v`: `"1"`
  - `id`: persistent UUIDv4 device ID
  - `name`: display name (UTF-8, truncated to <= 60 bytes)
  - `type`: `desktop` | `laptop` | `phone` | `tablet` | `unknown`
  - `os`: `windows` | `android` | `linux` | `macos`
  - `osv`: OS version string
  - `fp`: first 16 hex chars of SHA-256 certificate fingerprint (preview; full fp verified in TLS handshake)
  - `caps`: comma-separated capabilities (`tcp,tls13,resume,folder,multidevice`)
  - `qport`: optional QUIC port (`"0"` if disabled)

### 3.2 UDP Fallback Packet
- Multicast group: `239.255.77.88`, Broadcast: `255.255.255.255`, Port: `47891`
- Binary header (8 bytes):
  - `[0..3]` Magic ASCII `"KOYD"`
  - `[4]` Version `0x01`
  - `[5]` Beacon type: `0x01` `ANNOUNCE`, `0x02` `PROBE`, `0x03` `BYE`
  - `[6..7]` JSON payload length (`uint16` BE)
- Body: UTF-8 JSON matching `discovery_beacon.schema.json`.

## 4. Security & Mutual Authentication (TLS 1.3)

1. Each device generates and persists an ECDSA P-256 keypair and self-signed X.509 v3 certificate.
2. Device fingerprint = lowercase 64-character hex SHA-256 digest of the DER-encoded X.509 certificate.
3. Transport uses TLS 1.3 (`TLSv1_3` on Windows OpenSSL 3; `TLSv1.3` on Android API 29+, `TLSv1.2` fallback only on API 26–28 if Conscrypt lacks TLS 1.3).
4. **Mutual Authentication over Self-Signed Certificates**:
   - The server presents its X.509 cert during the TLS handshake. The client extracts `server_cert_der` immediately after handshake, verifies `SHA256(server_cert_der)` against its trust store (`trusted` pins must match strictly; `blocked` closes immediately; `unknown` marks TOFU candidate).
   - The client generates a random 32-byte `client_nonce` (hex) and signs `SHA256(server_cert_der || client_nonce_bytes || b"KSP1-AUTH")` using its ECDSA P-256 private key (`SHA256withECDSA`, DER signature, base64-encoded).
   - The client sends `HELLO` containing `cert_der_b64`, `client_nonce`, and `auth_signature_b64`.
   - The server verifies:
     1. `cert_der_b64` parses as a valid X.509 certificate with an EC P-256 public key.
     2. `fingerprint == SHA256(cert_der)`.
     3. `auth_signature_b64` verifies against `SHA256(own_server_cert_der || client_nonce_bytes || b"KSP1-AUTH")`.
     4. Trust store allows the peer (`blocked` → `ERROR` + disconnect; `trusted` with mismatched fingerprint → `ERROR` + disconnect).
   - This eliminates self-signed CA rejection issues across OpenSSL and Android Conscrypt while providing cryptographic mutual authentication bound directly to the TLS server certificate.

## 5. Transfer Lifecycle & Verified Resume

1. Sender sends `TRANSFER_OFFER` listing all items (`index`, `relative_path`, `size`, `mtime_ms`, `mime_type`, optional `sha256`), `total_size`, `is_folder`, `folder_name`, `group_id`.
2. Receiver checks trust policy:
   - `blocked` → `TRANSFER_REJECT` (`reason: "blocked"`)
   - `trusted` + `auto_accept_trusted` → auto-send `TRANSFER_ACCEPT`
   - otherwise → prompt user → `TRANSFER_ACCEPT` or `TRANSFER_REJECT`.
3. For resumed transfers (`resume: true` in offer or `RESUME_QUERY`):
   - Receiver checks existing `.koypart` file for each item, caps at a safe boundary, computes SHA-256 digest of bytes `[0..existing_size)`, and responds with `RESUME_STATE`.
   - Sender computes SHA-256 of local file `[0..existing_size)`. If equal, sender streams from `offset = existing_size`. If mismatched or missing, sender sends from `offset = 0`.
4. For each item:
   - Sender sends `FILE_START`, streams `FILE_CHUNK` frames (with incremental SHA-256), sends `FILE_END` containing final `sha256`.
   - Receiver verifies incremental SHA-256 matches `FILE_END.sha256`, flushes & fsyncs `.koypart`, preserves `mtime_ms`, atomically renames to a collision-free filename (`name (1).ext`), and sends `FILE_ACK` (`status: "ok"`).
5. After all items succeed, sender sends `TRANSFER_COMPLETE`.

## 6. Path Safety & Duplicate Handling

- Reject absolute paths (`/`, `\`, `C:\`), drive prefixes, `..`, `.`, empty path segments, NUL or control chars (`< 0x20`), trailing dots/spaces in Windows segments, and reserved Windows device names (`CON`, `PRN`, `AUX`, `NUL`, `COM1`-`COM9`, `LPT1`-`LPT9`).
- Always normalize separators to `/` on the wire.
- Resolve canonical target path and verify it stays strictly inside the destination root directory.
- On collision, append ` (1)`, ` (2)`, ... before the final extension without overwriting existing files.
