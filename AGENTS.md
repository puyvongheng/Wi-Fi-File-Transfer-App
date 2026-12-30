# KOY SHARE — Developer & AI Agent Guide

## Project Overview
KOY SHARE is a cross-platform, local-network, Telegram-inspired device messaging and high-speed file-sharing monorepo with two native apps:
- `windows/` — Python 3.11+, PySide6, asyncio, SQLite, zeroconf (mDNS) + UDP fallback, TLS 1.3 (`cryptography`), PyInstaller packaging.
- `android/` — Kotlin, Jetpack Compose Material 3, Room, Android NSD + UDP fallback, Foreground Service, WorkManager, pure-Kotlin DER X.509 ECDSA P-256 + TLS 1.3.
- `shared/` — Canonical KSP/1.0 wire protocol spec, constants, JSON schemas, and cross-platform golden binary test vectors (`shared/protocol/test_vectors.json`).

## Critical Rules
1. **Protocol parity**: Any change to `shared/protocol/constants.json` or frame encoding MUST be reflected in BOTH `windows/network/protocol.py` AND `android/core/.../KspProtocol.kt`, and pass `test_vectors.json` tests on both platforms.
2. **No fake functionality**: Never simulate devices, transfer progress, speeds, or checksums in production code.
3. **Security**:
   - TLS 1.3 with ECDSA P-256 mutual certificate fingerprint authentication (`HELLO` signature over `SHA256(server_cert_der || client_nonce || "KSP1-AUTH")`).
   - Always sanitize relative paths (`windows/network/security.py` and `android/core/.../PathSanitizer.kt`) and write incoming data to `.koypart` temporary files before SHA-256 verification and atomic rename.
   - Never silently overwrite existing files; append ` (1)`, ` (2)`, etc.
   - Never commit keystores, passwords, or `.env` files.
4. **Threading**:
   - Windows: All networking runs in a dedicated `asyncio` thread inside `windows/app/runtime.py`. Communicate with Qt widgets ONLY via `QObject` signals, throttled to <= 15 Hz.
   - Android: Use Kotlin Coroutines (`Dispatchers.IO`) and `StateFlow`; run ongoing transfers inside `TransferForegroundService`.
5. **Memory safety**: Never load entire large files into RAM. Stream chunks bounded by `MAX_CHUNK_SIZE` (default 256 KiB – 1 MiB, max 4 MiB).

## Commands
### Windows Tests
```powershell
pytest
$env:QT_QPA_PLATFORM="offscreen"; pytest tests/integration/test_windows_ui_smoke.py
```

### Android Build & Tests
Always use JDK 21 (not JDK 23):
```powershell
$env:JAVA_HOME="C:\Program Files\Java\jdk-21"
cd android
.\gradlew.bat testDebugUnitTest
.\gradlew.bat assembleDebug
```

### Release Packaging
```powershell
pwsh windows/packaging/build_windows.ps1
pwsh android/scripts/build_android.ps1
```
