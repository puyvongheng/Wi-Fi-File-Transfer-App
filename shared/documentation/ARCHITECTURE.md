# KOY SHARE Architecture Overview

```mermaid
flowchart LR
  subgraph Windows["Windows Desktop App (PySide6 + asyncio)"]
    WUI["PySide6 3-Column UI"]
    WCTRL["KoyShareController"]
    WRT["AsyncNetworkRuntime"]
    WDISC["DiscoveryManager (mDNS + UDP)"]
    WTR["TransferManager + SharedChunkReader"]
    WNET["TCP/TLS 1.3 (KSP/1.0)"]
    WDB[("SQLite WAL")]
    WUI <-->|Qt Signals| WCTRL
    WCTRL <--> WRT
    WCTRL <--> WDB
    WRT <--> WDISC
    WRT <--> WTR
    WTR <--> WNET
  end

  subgraph Android["Android Native App (Kotlin + Compose)"]
    AUI["Jetpack Compose UI (4 Tabs + Chat)"]
    AVM["MainViewModel"]
    ADISC["DiscoveryManager (NSD + UDP)"]
    ATR["TransferEngine + ForegroundService"]
    ANET["TCP/TLS 1.3 (KSP/1.0)"]
    ADB[("Room DB")]
    AUI <-->|StateFlow| AVM
    AVM <--> ADB
    AVM <--> ADISC
    AVM <--> ATR
    ATR <--> ANET
  end

  WDISC <==>|"_koyshare._tcp / UDP 47891"| ADISC
  WNET <==>|"KSP/1.0 over TLS 1.3 (TCP 47890)"| ANET
```

## Module Boundaries

### Shared (`shared/`)
- `protocol/PROTOCOL_SPEC.md` — authoritative wire format specification.
- `protocol/constants.json` — single source of truth for ports, magic bytes, frame IDs, and limits.
- `protocol/test_vectors.json` — golden byte vectors verified identically by Python (`pytest`) and Kotlin (`JUnit`).
- `schemas/*.schema.json` — JSON Schema definitions for all control/beacon messages.

### Windows (`windows/`)
- `app/` — configuration, i18n, structured logging, `AsyncNetworkRuntime` (dedicated thread running asyncio), and `KoyShareController`.
- `database/` — thread-safe SQLite repository with WAL mode and schema migrations.
- `discovery/` — interface detection (`psutil`), mDNS (`zeroconf`), UDP multicast/broadcast fallback, stale pruning, Wi-Fi recovery.
- `network/` — KSP/1.0 framing, ECDSA P-256 identity & TLS 1.3 mutual auth, path sanitization, TCP/TLS transport, optional QUIC interface, async server.
- `transfer/` — file/folder scanner, `SharedChunkReader` ring cache for multi-device fan-out, streaming send/receive sessions (`.koypart` + SHA-256 + verified resume), transfer manager.
- `notifications/` — system tray native notifications + in-app notification center.
- `ui/` — Telegram-inspired 3-column PySide6 interface with Dark/Light/System themes.
- `packaging/` — icon generation, PyInstaller specs, standalone GUI installer (`KOY-SHARE-Setup.exe`), Inno Setup script, PowerShell build script.

### Android (`android/`)
- `:core` — KSP/1.0 protocol, pure-Kotlin DER X.509 ECDSA P-256 identity generator, `PathSanitizer`, domain models, settings store.
- `:database` — Room database entities, DAOs, repository.
- `:discovery` — `NsdDiscoveryService`, `UdpDiscoveryFallback` with `MulticastLock`, `NetworkMonitor`, `DiscoveryManager`.
- `:network` — TLS 1.3 socket factory with mTLS challenge verification, `KspConnection`, `KspServer`, QUIC interface.
- `:notifications` — Notification channels, progress notifications with cancel action, completion/approval notifications.
- `:transfer` — `TransferEngine`, SAF streaming readers/writers, `MultiDeviceCoordinator`, `TransferForegroundService`, `TransferRecoveryWorker`.
- `:app` — Jetpack Compose Material 3 UI (`Devices`, `DeviceChat`, `Transfers`, `Files`, `Settings`).
