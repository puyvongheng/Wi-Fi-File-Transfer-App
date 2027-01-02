"""Network interface enumeration (IPv4/IPv6) and change detection using psutil."""

from __future__ import annotations

import ipaddress
import socket
from dataclasses import dataclass

import psutil


@dataclass(frozen=True)
class NetworkInterfaceInfo:
    name: str
    ipv4_addresses: tuple[str, ...]
    ipv6_addresses: tuple[str, ...]
    broadcast_addresses: tuple[str, ...]
    is_up: bool
    speed_mbps: int


def list_active_interfaces(include_loopback: bool = False) -> list[NetworkInterfaceInfo]:
    """Return active network interfaces with IPv4/IPv6 and broadcast addresses."""
    stats = psutil.net_if_stats()
    addrs = psutil.net_if_addrs()
    result: list[NetworkInterfaceInfo] = []

    for name, addr_list in addrs.items():
        st = stats.get(name)
        is_up = bool(st.isup) if st else False
        if not is_up:
            continue
        ipv4s: list[str] = []
        ipv6s: list[str] = []
        bcasts: list[str] = []
        for addr in addr_list:
            if addr.family == socket.AF_INET:
                ip_str = addr.address
                try:
                    ip_obj = ipaddress.IPv4Address(ip_str)
                except ValueError:
                    continue
                if ip_obj.is_loopback and not include_loopback:
                    continue
                if ip_obj.is_link_local and not include_loopback:
                    continue
                ipv4s.append(ip_str)
                if addr.broadcast:
                    bcasts.append(addr.broadcast)
                elif addr.netmask:
                    try:
                        net = ipaddress.IPv4Network(f"{ip_str}/{addr.netmask}", strict=False)
                        if not ip_obj.is_loopback:
                            bcasts.append(str(net.broadcast_address))
                    except ValueError:
                        pass
            elif addr.family == socket.AF_INET6:
                ip_str = addr.address.split("%", 1)[0]
                try:
                    ip_obj = ipaddress.IPv6Address(ip_str)
                except ValueError:
                    continue
                if ip_obj.is_loopback and not include_loopback:
                    continue
                ipv6s.append(ip_str)

        if ipv4s or ipv6s:
            result.append(
                NetworkInterfaceInfo(
                    name=name,
                    ipv4_addresses=tuple(dict.fromkeys(ipv4s)),
                    ipv6_addresses=tuple(dict.fromkeys(ipv6s)),
                    broadcast_addresses=tuple(dict.fromkeys(bcasts)),
                    is_up=is_up,
                    speed_mbps=int(st.speed) if st else 0,
                )
            )
    return result


def get_preferred_ipv4(preferred_interface: str = "auto") -> str:
    """Return best LAN IPv4 address for announcing this device."""
    interfaces = list_active_interfaces(include_loopback=False)
    if preferred_interface and preferred_interface != "auto":
        for iface in interfaces:
            if iface.name == preferred_interface and iface.ipv4_addresses:
                return iface.ipv4_addresses[0]
    # Prefer interfaces with higher link speed and non-APIPA RFC1918 addresses
    ranked = sorted(
        (iface for iface in interfaces if iface.ipv4_addresses),
        key=lambda i: (
            any(
                ip.startswith(("192.168.", "10.", "172."))
                for ip in i.ipv4_addresses
            ),
            i.speed_mbps,
        ),
        reverse=True,
    )
    if ranked:
        return ranked[0].ipv4_addresses[0]
    return "127.0.0.1"


def get_interface_fingerprint(preferred_interface: str = "auto") -> tuple[str, ...]:
    """Snapshot tuple used to detect Wi-Fi reconnects or IP address changes."""
    ifaces = list_active_interfaces(include_loopback=False)
    if preferred_interface and preferred_interface != "auto":
        ifaces = [i for i in ifaces if i.name == preferred_interface]
    snap: list[str] = []
    for iface in sorted(ifaces, key=lambda x: x.name):
        snap.append(f"{iface.name}:{','.join(iface.ipv4_addresses)}")
    return tuple(snap)


def get_all_broadcast_targets(include_loopback: bool = False) -> list[str]:
    targets = {"255.255.255.255"}
    for iface in list_active_interfaces(include_loopback=include_loopback):
        for bc in iface.broadcast_addresses:
            targets.add(bc)
    if include_loopback:
        targets.add("127.0.0.1")
    return sorted(targets)


def get_storage_stats(path: str | None = None) -> tuple[int, int]:
    """Return (free_bytes, total_bytes) for the given directory or user home."""
    try:
        usage = psutil.disk_usage(path or ".")
        return int(usage.free), int(usage.total)
    except Exception:
        return 0, 0


def classify_ipv4_endpoint(iface_name: str, ip_str: str) -> str:
    """Classify an interface IPv4 address as Overlay VPN, Local LAN, or Public IP."""
    lower_name = iface_name.lower()
    try:
        ip_obj = ipaddress.IPv4Address(ip_str)
    except ValueError:
        return "Network"
    cgnat = ipaddress.IPv4Network("100.64.0.0/10")
    if (
        ip_obj in cgnat
        or any(tok in lower_name for tok in ("tailscale", "zerotier", "wireguard", "wg", "tun", "tap", "vpn", "zt"))
    ):
        return f"Overlay VPN ({iface_name})"
    if ip_obj.is_private:
        return f"Local LAN ({iface_name})"
    if ip_obj.is_global:
        return f"Public IP ({iface_name})"
    return f"Network ({iface_name})"


def list_reachable_endpoints(tcp_port: int) -> list[tuple[str, str]]:
    """Return (label, 'ip:port') pairs ordered with Overlay VPN first, then LAN, then Public."""
    entries: list[tuple[int, str, str]] = []
    for iface in list_active_interfaces(include_loopback=False):
        for ip in iface.ipv4_addresses:
            label = classify_ipv4_endpoint(iface.name, ip)
            rank = 0 if label.startswith("Overlay VPN") else (1 if label.startswith("Local LAN") else 2)
            entries.append((rank, label, f"{ip}:{tcp_port}"))
    entries.sort(key=lambda t: (t[0], t[1]))
    return [(label, ep) for _, label, ep in entries]


def get_network_io_bytes() -> tuple[int, int]:
    """Return total (bytes_sent, bytes_recv) across network interfaces for live MB/s telemetry."""
    try:
        import psutil

        c = psutil.net_io_counters()
        if c is not None:
            return int(c.bytes_sent), int(c.bytes_recv)
    except Exception:
        pass
    return 0, 0


def get_wifi_status_summary() -> str:
    """Return live Wi-Fi SSID, standard (Wi-Fi 7/6/5/4), band (GHz), and link speed in Mbps."""
    import re
    import subprocess
    import sys

    if sys.platform == "win32":
        try:
            out = subprocess.check_output(
                ["netsh", "wlan", "show", "interfaces"],
                text=True,
                stderr=subprocess.DEVNULL,
                timeout=1.5,
                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
            )
            if re.search(r"State\s*:\s*connected", out, re.IGNORECASE):
                ssid_m = re.search(r"^\s*SSID\s*:\s*(.+)$", out, re.IGNORECASE | re.MULTILINE)
                radio_m = re.search(r"Radio type\s*:\s*(.+)", out, re.IGNORECASE)
                band_m = re.search(r"^\s*Band\s*:\s*(.+)$", out, re.IGNORECASE | re.MULTILINE)
                rx_m = re.search(r"Receive rate \(Mbps\)\s*:\s*([\d.]+)", out, re.IGNORECASE)
                tx_m = re.search(r"Transmit rate \(Mbps\)\s*:\s*([\d.]+)", out, re.IGNORECASE)
                ch_m = re.search(r"Channel\s*:\s*(\d+)", out, re.IGNORECASE)
                ssid = ssid_m.group(1).strip() if ssid_m else ""
                radio = radio_m.group(1).strip().lower() if radio_m else ""
                if "802.11be" in radio:
                    std = "Wi-Fi 7"
                elif "802.11ax" in radio:
                    std = "Wi-Fi 6"
                elif "802.11ac" in radio:
                    std = "Wi-Fi 5"
                elif "802.11n" in radio:
                    std = "Wi-Fi 4"
                else:
                    std = "Wi-Fi"
                rates = [float(m.group(1)) for m in (rx_m, tx_m) if m]
                speed_txt = f"{int(max(rates))} Mbps" if rates else ""
                band_raw = band_m.group(1).strip().lower() if band_m else ""
                ch = int(ch_m.group(1)) if ch_m else 0
                if "6 ghz" in band_raw or "6ghz" in band_raw:
                    band = "6 GHz"
                elif "5 ghz" in band_raw or "5ghz" in band_raw or ch >= 36:
                    band = "5 GHz"
                elif "2.4" in band_raw or ch > 0:
                    band = "2.4 GHz"
                else:
                    band = ""
                return " • ".join(p for p in (ssid, std, band, speed_txt) if p)
        except Exception:
            pass

    ifaces = list_active_interfaces(include_loopback=False)
    ranked = sorted(ifaces, key=lambda i: i.speed_mbps, reverse=True)
    if ranked:
        top = ranked[0]
        if top.speed_mbps > 0:
            return f"{top.name} • {top.speed_mbps} Mbps"
        return top.name
    return "Local LAN"
