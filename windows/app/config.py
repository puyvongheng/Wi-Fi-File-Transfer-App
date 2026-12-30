"""Persistent application configuration, paths, and Windows startup integration."""

from __future__ import annotations

import json
import logging
import os
import platform
import socket
import sys
import uuid
from dataclasses import asdict, dataclass, field
from pathlib import Path
from typing import Any

logger = logging.getLogger("koyshare.config")

APP_VERSION = "1.0.0"
RUN_KEY_PATH = r"Software\Microsoft\Windows\CurrentVersion\Run"
RUN_VALUE_NAME = "KoyShare"


def default_data_dir() -> Path:
    """Return platform-appropriate per-user data directory for KOY SHARE."""
    if sys.platform == "win32":
        base = os.environ.get("LOCALAPPDATA") or str(Path.home() / "AppData" / "Local")
        return Path(base) / "KOY SHARE"
    return Path.home() / ".local" / "share" / "koy-share"


def default_download_dir() -> Path:
    """Return default directory for received files."""
    downloads = Path.home() / "Downloads"
    if downloads.exists():
        return downloads / "KOY SHARE"
    return Path.home() / "KOY SHARE"


def detect_device_type() -> str:
    """Best-effort detection of desktop vs laptop on Windows."""
    try:
        import psutil

        if psutil.sensors_battery() is not None:
            return "laptop"
    except Exception:
        pass
    return "desktop"


def default_device_name() -> str:
    try:
        name = socket.gethostname().strip()
        if name:
            return name[:48]
    except Exception:
        pass
    return "Windows-PC"


def default_device_id() -> str:
    """Return a deterministic device ID on Windows via MachineGuid so reinstalls keep the same ID."""
    if sys.platform == "win32":
        try:
            import winreg

            with winreg.OpenKey(
                winreg.HKEY_LOCAL_MACHINE,
                r"SOFTWARE\Microsoft\Cryptography",
                0,
                winreg.KEY_READ,
            ) as key:
                guid, _ = winreg.QueryValueEx(key, "MachineGuid")
                if isinstance(guid, str) and guid.strip():
                    return str(uuid.uuid5(uuid.NAMESPACE_DNS, f"koyshare-win-{guid.strip().lower()}"))
        except Exception:
            pass
    return str(uuid.uuid4())


@dataclass
class AppConfig:
    """User-configurable settings persisted to config.json."""

    device_id: str = field(default_factory=default_device_id)
    device_name: str = field(default_factory=default_device_name)
    user_bio: str = ""
    device_type: str = field(default_factory=detect_device_type)
    os_name: str = "windows"
    os_version: str = field(default_factory=lambda: platform.release() or "11")
    theme: str = "dark"  # "dark" | "light" | "system"
    language: str = "en"  # "en" | "km" | "es" | "zh" | "ja"
    download_dir: str = field(default_factory=lambda: str(default_download_dir()))
    auto_discovery: bool = True
    auto_start: bool = False
    auto_accept_trusted: bool = True
    ask_before_receiving: bool = True
    verify_sha256: bool = True
    notifications_enabled: bool = True
    notify_on_start: bool = True
    notify_on_complete: bool = True
    notify_on_error: bool = True
    max_simultaneous_transfers: int = 4
    preferred_interface: str = "auto"  # "auto" or interface name
    tcp_port: int = 47890
    quic_port: int = 0
    discovery_udp_port: int = 47891
    discovery_announce_interval_s: float = 3.0
    discovery_stale_timeout_s: float = 12.0
    chunk_size_bytes: int = 512 * 1024  # 512 KiB default
    enable_quic: bool = False
    network_mode: str = "local"  # "local" | "online"
    call_quality_mode: str = "auto"  # "auto" | "720p30" | "480p20" | "360p12" | "audio_only"
    prefer_udp_media: bool = True
    udp_media_port: int = 47892
    remote_peers: list[dict[str, Any]] = field(default_factory=list)
    data_dir: str = field(default_factory=lambda: str(default_data_dir()))

    @property
    def data_path(self) -> Path:
        return Path(self.data_dir)

    @property
    def download_path(self) -> Path:
        return Path(self.download_dir)

    @property
    def db_path(self) -> Path:
        return self.data_path / "koy_share.db"

    @property
    def identity_dir(self) -> Path:
        return self.data_path / "identity"

    @property
    def log_dir(self) -> Path:
        return self.data_path / "logs"

    @property
    def config_file(self) -> Path:
        return self.data_path / "config.json"

    def ensure_dirs(self) -> None:
        self.data_path.mkdir(parents=True, exist_ok=True)
        self.download_path.mkdir(parents=True, exist_ok=True)
        self.identity_dir.mkdir(parents=True, exist_ok=True)
        self.log_dir.mkdir(parents=True, exist_ok=True)

    def save(self) -> None:
        self.ensure_dirs()
        payload = asdict(self)
        tmp = self.config_file.with_suffix(".tmp")
        tmp.write_text(json.dumps(payload, indent=2, ensure_ascii=False), encoding="utf-8")
        tmp.replace(self.config_file)

    @classmethod
    def load(cls, data_dir: Path | None = None) -> "AppConfig":
        target_dir = Path(data_dir) if data_dir else default_data_dir()
        cfg_file = target_dir / "config.json"
        if cfg_file.exists():
            try:
                raw: dict[str, Any] = json.loads(cfg_file.read_text(encoding="utf-8"))
                known_fields = set(cls.__dataclass_fields__.keys())
                filtered = {k: v for k, v in raw.items() if k in known_fields}
                filtered["data_dir"] = str(target_dir)
                cfg = cls(**filtered)
                cfg.ensure_dirs()
                return cfg
            except Exception as exc:
                logger.warning("Failed to load config.json (%s); using defaults.", exc)
        cfg = cls(data_dir=str(target_dir))
        cfg.ensure_dirs()
        cfg.save()
        return cfg


def set_windows_autostart(enabled: bool, executable_path: str | None = None) -> bool:
    """Register or remove KOY SHARE from HKCU Windows startup Run key."""
    if sys.platform != "win32":
        return False
    try:
        import winreg

        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, RUN_KEY_PATH, 0, winreg.KEY_SET_VALUE) as key:
            if enabled:
                if executable_path is None:
                    if getattr(sys, "frozen", False):
                        executable_path = f'"{sys.executable}"'
                    else:
                        main_py = Path(__file__).resolve().parent.parent / "main.py"
                        executable_path = f'"{sys.executable}" "{main_py}"'
                winreg.SetValueEx(key, RUN_VALUE_NAME, 0, winreg.REG_SZ, executable_path)
            else:
                try:
                    winreg.DeleteValue(key, RUN_VALUE_NAME)
                except FileNotFoundError:
                    pass
        return True
    except Exception as exc:
        logger.warning("Could not update Windows auto-start registry key: %s", exc)
        return False


def request_windows_firewall_rules() -> bool:
    """Request UAC elevation to allow inbound TCP 47890, UDP 47891, and UDP 47892 on all Windows Firewall profiles."""
    if sys.platform != "win32":
        return False
    try:
        import ctypes

        cmd = (
            "netsh advfirewall firewall delete rule name=\"KOY SHARE TCP 47890\" & "
            "netsh advfirewall firewall add rule name=\"KOY SHARE TCP 47890\" dir=in action=allow protocol=TCP localport=47890 profile=any & "
            "netsh advfirewall firewall delete rule name=\"KOY SHARE UDP 47891\" & "
            "netsh advfirewall firewall add rule name=\"KOY SHARE UDP 47891\" dir=in action=allow protocol=UDP localport=47891 profile=any & "
            "netsh advfirewall firewall delete rule name=\"KOY SHARE UDP 47892\" & "
            "netsh advfirewall firewall add rule name=\"KOY SHARE UDP 47892\" dir=in action=allow protocol=UDP localport=47892 profile=any & "
            "netsh advfirewall firewall delete rule name=\"KOY SHARE TCP 47893\" & "
            "netsh advfirewall firewall add rule name=\"KOY SHARE TCP 47893\" dir=in action=allow protocol=TCP localport=47893 profile=any"
        )
        res = ctypes.windll.shell32.ShellExecuteW(None, "runas", "cmd.exe", f"/c {cmd}", None, 0)
        return int(res) > 32
    except Exception as exc:
        logger.warning("Could not request firewall elevation: %s", exc)
        return False
