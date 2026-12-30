<p align="center">
  <img src="windows/packaging/assets/koy_share.png" alt="KOY SHARE Logo" width="88" />
</p>

# KOY SHARE

**Cross-Platform High-Speed Local-Network Messaging & File Sharing**

KOY SHARE provides a Telegram-inspired device messaging and high-speed file-sharing experience over local Wi-Fi, mobile hotspot, and Ethernet — with **no internet, no cloud storage, no user accounts, and no manual IP entry**.

## Download

| Platform | File | Size | Download |
| --- | --- | --- | --- |
| **Android** (API 26+) | `KOY-SHARE-release.apk` | ~11.4 MB | [Download APK](https://github.com/puyvongheng/Wi-Fi-File-Transfer-App/releases/download/v1.0.0/KOY-SHARE-release.apk) |
| **Windows Installer** | `KOY-SHARE-Setup.exe` | ~115.9 MB | [Download Setup EXE](https://github.com/puyvongheng/Wi-Fi-File-Transfer-App/releases/download/v1.0.0/KOY-SHARE-Setup.exe) |
| **Windows Portable** | `KOY-SHARE-Portable.exe` | ~70.1 MB | [Download Portable EXE](https://github.com/puyvongheng/Wi-Fi-File-Transfer-App/releases/download/v1.0.0/KOY-SHARE-Portable.exe) |

Browse all versions on the [GitHub Releases page](https://github.com/puyvongheng/Wi-Fi-File-Transfer-App/releases).

## Demo Screenshots

### Windows Desktop
![KOY SHARE Windows Desktop Demo](docs/images/windows-desktop-demo.jpg)

### Android Mobile
<p align="center">
  <img src="docs/images/android-chat-demo.jpg" alt="KOY SHARE Android Chat Demo" width="320" />
</p>

- **Windows Desktop (`windows/`)** — Python 3.11+, PySide6, asyncio, SQLite (WAL), zeroconf (mDNS) + UDP fallback, TLS 1.3 (`cryptography`), PyInstaller packaging.
- **Android Native (`android/`)** — Kotlin, Jetpack Compose Material 3, Room, Android NSD + UDP fallback, Foreground Service, WorkManager, pure-Kotlin DER X.509 ECDSA P-256 + TLS 1.3.
- **Shared Protocol (`shared/`)** — Canonical `KSP/1.0` binary framing specification, constants, JSON schemas, and cross-platform golden byte test vectors.

## Features

- **Automatic Device Discovery**: mDNS/DNS-SD (`_koyshare._tcp.local.`) primary discovery with UDP multicast (`239.255.77.88:47891`) + broadcast fallback, interface change monitoring, stale timeout pruning, and automatic Wi-Fi reconnect recovery.
- **Telegram-Inspired UI**:
  - Windows: 3-column desktop layout (device sidebar, conversation & drag-and-drop transfer pane, right device info panel) with Dark / Light / System themes.
  - Android: Material 3 bottom navigation (`Devices`, `Transfers`, `Files`, `Settings`) and Telegram-style device chat with SAF file, multi-file, and folder pickers.
- **Multi-Device Sharing**: Send to one device, selected devices, or all online devices simultaneously — each recipient tracks progress, speed, ETA, status, and errors independently. Shared LRU chunk cache (`SharedChunkReader`) avoids redundant disk reads during fan-out.
- **Complete File Engine**: Single files, multiple files, and nested folders streamed directly without zipping. Preserves relative structure, file size, and modification time. Duplicate filenames never overwrite (`file (1).ext`, `file (2).ext`).
- **Pause, Resume, Cancel & Retry**: Live mid-transfer pause/resume/cancel plus verified chunk-offset resume using `.koypart` temporary files and SHA-256 prefix verification.
- **Security & Privacy**:
  - Per-device ECDSA P-256 self-signed X.509 v3 certificate persisted locally.
  - TLS 1.3 encryption with mutual authentication bound to the server TLS certificate (`SHA256(server_cert_der || client_nonce || "KSP1-AUTH")`).
  - Trust store (`unknown`, `trusted`, `blocked`) with configurable auto-accept for trusted devices and incoming approval dialog with key ID preview.
  - Strict path traversal, absolute path, drive letter, control char, and Windows reserved name rejection.
  - Never executes received files automatically.

## Quick Start

### Windows Desktop
Download and run either:
- `dist/KOY-SHARE-Setup.exe` (installer with Start Menu & Desktop shortcuts and uninstaller), or
- `dist/KOY-SHARE-Portable.exe` (standalone single executable).

Or run from source:
```powershell
pip install -r windows/requirements.txt
python windows/main.py
```

### Android
Install `dist/KOY-SHARE-release.apk` (or `dist/KOY-SHARE-debug.apk`) on Android 8.0+ (API 26+).

## Project Structure

```
├── shared/
│   ├── protocol/        # PROTOCOL_SPEC.md, constants.json, test_vectors.json
│   ├── schemas/         # JSON Schemas for beacons, HELLO, offers, control, messages
│   └── documentation/   # ARCHITECTURE.md
├── windows/
│   ├── app/             # config, controller, runtime (asyncio thread), i18n, logging
│   ├── database/        # SQLite WAL schema, models, thread-safe repository
│   ├── discovery/       # interface monitor, mDNS (zeroconf), UDP fallback, manager
│   ├── network/         # KSP/1.0 codec, ECDSA/TLS 1.3 security, transport, server
│   ├── transfer/        # scanner, SharedChunkReader, send/receive sessions, manager
│   ├── notifications/   # system tray native popups + in-app notification center
│   ├── ui/              # Telegram-inspired PySide6 theme, icons, widgets, main window
│   └── packaging/       # icon generator, PyInstaller specs, GUI Setup, Inno script
├── android/
│   ├── core/            # KSP/1.0 codec, pure-Kotlin X.509 ECDSA identity, PathSanitizer
│   ├── database/        # Room entities, DAOs, repository
│   ├── discovery/       # NSD, UDP fallback (MulticastLock), NetworkMonitor
│   ├── network/         # TLS 1.3 context factory, KspConnection, KspServer
│   ├── notifications/   # channels, ongoing progress notification, cancel action
│   ├── transfer/        # TransferEngine, ForegroundService, WorkManager recovery
│   ├── app/             # Jetpack Compose Material 3 UI & MainViewModel
│   └── scripts/         # build_android.ps1
├── tests/
│   ├── protocol/        # wire framing, schemas, golden vector tests
│   ├── discovery/       # UDP fallback, BYE, stale timeout, reconnect recovery
│   ├── transfer/        # security, TLS 1.3, 100 files, folder, dups, resume, fan-out
│   └── integration/     # 128 MiB streaming benchmark & headless Qt UI smoke test
└── docs/                # BUILD_AND_RELEASE.md, TROUBLESHOOTING.md, TEST_REPORT.md
```

## Documentation
- [Protocol Specification](shared/protocol/PROTOCOL_SPEC.md)
- [Architecture Overview](shared/documentation/ARCHITECTURE.md)
- [Build & Release Guide](docs/BUILD_AND_RELEASE.md)
- [Troubleshooting Guide](docs/TROUBLESHOOTING.md)
- [Test & Benchmark Report](docs/TEST_REPORT.md)

## License
MIT License — see [LICENSE](LICENSE).
