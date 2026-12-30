# Build & Release Guide

## Prerequisites

### Windows
- Python 3.11+
- Dependencies: `pip install -r windows/requirements.txt`
- Optional: Inno Setup 6 (`iscc`) if building from `windows/packaging/koy-share.iss`

### Android
- **JDK 21** (recommended) or JDK 17 — *do not use JDK 23 with AGP 8.7.3*.
- Android SDK with API 35 platform & Build Tools 35.0.0+.
- Set `ANDROID_HOME` (defaults to `%LOCALAPPDATA%\Android\Sdk`).

## Running Automated Tests

### Windows Test Suite & Benchmark
```powershell
$env:QT_QPA_PLATFORM = "offscreen"
pytest -v -s
```

### Android Unit Tests
```powershell
$env:JAVA_HOME = "C:\Program Files\Java\jdk-21"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
cd android
.\gradlew.bat testDebugUnitTest --no-daemon
```

## Building Release Artifacts

### Windows EXEs (`KOY-SHARE-Portable.exe` & `KOY-SHARE-Setup.exe`)
```powershell
powershell -ExecutionPolicy Bypass -File windows/packaging/build_windows.ps1
```
Outputs in `dist/`:
- `KOY-SHARE-Portable.exe` (self-tested with `--version` and `--self-test`)
- `KOY-SHARE-Setup.exe` (standalone GUI installer with shortcuts, HKCU Add/Remove Programs registration, and `Uninstall.bat`)

### Android APKs (`KOY-SHARE-debug.apk` & signed `KOY-SHARE-release.apk`)
```powershell
powershell -ExecutionPolicy Bypass -File android/scripts/build_android.ps1
```
For production releases, provide your own signing keystore via environment variables (never commit keystores or passwords):
```powershell
$env:KOY_KEYSTORE_PATH = "C:\path\to\release.keystore"
$env:KOY_KEY_ALIAS = "koyshare"
$env:KOY_KEYSTORE_PASS = "<your-store-password>"
$env:KOY_KEY_PASS = "<your-key-password>"
powershell -ExecutionPolicy Bypass -File android/scripts/build_android.ps1
```
Outputs in `dist/`:
- `KOY-SHARE-debug.apk`
- `KOY-SHARE-release.apk`

Both APKs are verified automatically with `apksigner.bat verify --verbose`.
