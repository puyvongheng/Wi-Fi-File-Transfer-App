# Troubleshooting Guide

## Devices do not appear automatically

1. **Same local subnet**: Confirm both devices are connected to the same Wi-Fi network, router LAN, or mobile hotspot (not a guest network).
2. **Wi-Fi client isolation (AP isolation)**: Public, hotel, campus, and some guest Wi-Fi routers block peer-to-peer mDNS/UDP traffic between wireless clients. Switch to a trusted private Wi-Fi network or enable a phone mobile hotspot.
3. **Windows Defender Firewall**: When launching `KOY-SHARE.exe` for the first time, allow **Private networks** access for:
   - TCP port `47890` (KSP/1.0 TLS 1.3 file transfer)
   - UDP port `47891` (UDP discovery fallback)
   - UDP port `5353` (mDNS / DNS-SD)
4. **VPN / Virtual adapters**: Select the physical Wi-Fi or Ethernet adapter under **Settings → Network interface** on Windows.
5. **Android battery optimization**: If transfers pause when the screen turns off, disable aggressive battery restrictions for KOY SHARE in Android App Settings.

## Transfer speed is lower than expected

- Measured throughput depends on actual Wi-Fi generation (Wi-Fi 4/5/6/6E), signal strength, router bandwidth, Ethernet link speed (100 Mbps / 1 Gbps / 2.5 Gbps / 10 Gbps), and device storage write speed.
- Note: Aspirational LAN speeds (up to 900 MB/s) require 10 GbE hardware and fast NVMe storage; ordinary Wi-Fi 5/6 typically achieves 20–120 MB/s. KOY SHARE always displays actual measured throughput.

## Certificate mismatch warning for a trusted device

If a trusted device was reinstalled or its app data was cleared, its ECDSA P-256 identity key changes. KOY SHARE blocks connections automatically to prevent impersonation. Verify the physical device, click **Untrust** (or remove trust in Device Info), and re-trust the new key ID.

## Interrupted transfers / `.koypart` files

Incoming files stream into hidden `.<transfer-id>_<filename>.koypart` temporary files until SHA-256 verification completes, preventing corrupt files in your downloads folder. Retrying an interrupted transfer automatically resumes from the verified SHA-256 prefix offset.

## Android Gradle build fails with Java version error

Default system `java` may be JDK 23. Set `JAVA_HOME` to JDK 21 before running Gradle:
```powershell
$env:JAVA_HOME = "C:\Program Files\Java\jdk-21"
```
