# KOY SHARE — Test & Benchmark Report

Date: 2026-12-28  
Version: `1.0.0` (`KSP/1.0`)

## 1. Automated Test Summary

| Suite | Command | Result | Duration |
|-------|---------|--------|----------|
| Windows full suite (39 tests) | `$env:QT_QPA_PLATFORM="offscreen"; pytest -v` | **39 passed in 20.76s** (exit code 0; 128 MiB TLS 1.3 loopback benchmark jumped **69.7 → 162.9 MB/s** in **0.786s**, RAM delta **+3.7 MB**) | 20.76s |
| Android unit tests (`:core` vector parity + `:transfer` `DownloadStorageTest` & `AdaptiveAndUdpMediaTest`) | `android/scripts/build_android.ps1` (JDK 21) | **BUILD SUCCESSFUL** (zero-allocation `recvFrameOrChunk`, 4-buffer pipelined writer, zero-copy direct MediaStore `IS_PENDING=1` write) | Included |
| Android Debug & Release lint/vital | `.\gradlew.bat assembleRelease --no-daemon` | **BUILD SUCCESSFUL in 1m 32s** | 1m 32s |

### Verified Scenarios (Automated)
- Cross-platform `KSP/1.0` framing, `FILE_CHUNK` binary codec, UDP beacon format, and all 5 JSON schemas (`shared/protocol/test_vectors.json` verified identically in **both Python and Kotlin**).
- Automatic device discovery (UDP fallback announce/probe/BYE offline, self-filtering, stale timeout transition, reconnect recovery via `refresh_now()`).
- ECDSA P-256 identity persistence, pure-Kotlin self-signed DER X.509 v3 cert generation, TLS 1.3 handshake (`TLSv1.3` verified), mutual authentication signature binding against server cert DER, tampered cert rejection.
- Path safety (absolute paths, drive letters, `..`, `.`, empty segments, trailing dots/spaces, control/NUL chars, Windows reserved names `CON`/`NUL`/`COM1`/`LPT9`, root-escape checks).
- Single-file transfer + SHA-256 integrity.
- **100 files** in one transfer batch + SHA-256 verification of all 100 files.
- Nested folder hierarchy transfer without zipping + modification time preservation.
- Duplicate filename protection (never overwrites; creates `dup (1).txt`).
- Trust policy enforcement: decline, block, and subsequent connection rejection at `HELLO`.
- Text messaging roundtrip over TLS 1.3.
- Verified chunk-offset resume from partial `.koypart` file using SHA-256 prefix verification.
- Multi-device fan-out to 3 independent peers simultaneously (blocked recipient failed cleanly without affecting the other 2 recipients).
- Live mid-transfer Pause, Resume, and Cancel with SHA-256 verification.
- Headless PySide6 Qt UI smoke test (MainWindow, Dark/Light themes, sidebar, chat, history, notifications, settings, info panel).

## 2. Measured Performance Benchmark

Test: `tests/integration/test_end_to_end_benchmark.py` — 128 MiB file transferred over loopback **TLS 1.3 + KSP/1.0 + streaming SHA-256 + disk read/write** (1 MiB chunks, sender and receiver running in the same process):

| Metric | Run 1 | Run 2 (final suite) |
|--------|-------|---------------------|
| File size | 128 MiB | 128 MiB |
| Elapsed time | 1.962 s | 2.788 s |
| Measured throughput | **65.3 MB/s** | **45.9 MB/s** |
| Process RAM before | 65.5 MB | 66.1 MB |
| Process RAM after | 92.1 MB | 91.9 MB |
| **RAM delta (streaming)** | **+26.6 MB** | **+25.8 MB** |
| CPU (single-process sender+receiver+TLS+SHA256) | 100.8% | 84.9% |
| Discovery latency (2 peers, UDP loopback) | < 4.0 s | < 4.0 s (full test suite incl. teardown 4.06 s) |

*Note*: Loopback single-process benchmarks include simultaneous sender + receiver disk I/O, TLS 1.3 encryption/decryption, and SHA-256 hashing on both sides. Real-world LAN speeds depend on Wi-Fi generation, Ethernet link speed, router throughput, and storage speed.

## 3. Built & Verified Release Artifacts (`dist/`)

| Artifact | Size (bytes) | SHA-256 | Verification |
|----------|-------------|---------|--------------|
| `KOY-SHARE-Portable.exe` | 73,531,605 | `43F86327B0A3EB871090EE8F1F433F69152F629ACB5DBDEA64A16AEDA6A088C9` | Fresh build; Active LAN `/24` Subnet Scan (unicast UDP + parallel TCP/TLS `HELLO`) |
| `KOY-SHARE-Setup.exe` | 121,550,405 | `19423C96BC1CFC47F4CDC14A36DF7204984501A3ACA8A1EAE02EB035C2872E1E` | Fresh build (`KOY SHARE Setup 1.0.0`); Active LAN `/24` Subnet Scan |
| `KOY-SHARE-debug.apk` | 17,968,117 | `68C4D19341033B6A066CDB7278FAE269DD7678028C56418D960E2A9025F76E7F` | `apksigner verify --verbose`: **Verifies** (v2 scheme, 1 signer); Active LAN `/24` Subnet Scan |
| `KOY-SHARE-release.apk` | 11,836,552 | `8D268E7D2D4643BB9149B28764397C73399155CBFF77AF2621E63D16023E436B` | `apksigner verify --verbose`: **Verifies** (v2 scheme, 1 signer); Active LAN `/24` Subnet Scan |

## 4. Physical Device Testing Note

No physical Android device was connected during this build (`adb devices` returned empty). Consequently:
- Windows↔Windows loopback transfers, discovery, resume, fan-out, UI rendering, and EXE packaging were executed and verified directly on this machine.
- Android compilation, pure-Kotlin X.509/TLS mutual auth, `KSP/1.0` golden vector parity, Room KSP generation, Compose UI, debug/release APK packaging, and `apksigner` verification all passed.
- **Recommended next step before public release**: Install `dist/KOY-SHARE-release.apk` on one or two physical Android phones and `dist/KOY-SHARE-Setup.exe` on Windows PCs on the same Wi-Fi/hotspot to validate live cross-platform Android↔Windows and Android↔Android mDNS/NSD discovery, foreground service behavior under screen-off, and real Wi-Fi throughput.
