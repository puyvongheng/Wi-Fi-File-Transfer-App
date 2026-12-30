"""mDNS / DNS-SD publisher and browser via zeroconf for _koyshare._tcp.local."""

from __future__ import annotations

import logging
import socket
import time
from typing import Callable

from zeroconf import IPVersion, ServiceBrowser, ServiceInfo, ServiceListener, ServiceStateChange, Zeroconf

from windows.database.models import Device, now_ms
from windows.discovery.interfaces import get_preferred_ipv4, list_active_interfaces
from windows.network.protocol import MDNS_SERVICE_TYPE

logger = logging.getLogger("koyshare.discovery.mdns")

PeerCallback = Callable[[Device], None]
PeerRemovedCallback = Callable[[str], None]


class MdnsDiscovery:
    """Publishes local KOY SHARE service and discovers peer instances via mDNS."""

    def __init__(
        self,
        local_device_id: str,
        on_device_found: PeerCallback,
        on_device_removed: PeerRemovedCallback,
        preferred_interface: str = "auto",
    ) -> None:
        self.local_device_id = local_device_id
        self.on_device_found = on_device_found
        self.on_device_removed = on_device_removed
        self.preferred_interface = preferred_interface
        self._zeroconf: Zeroconf | None = None
        self._service_info: ServiceInfo | None = None
        self._browser: ServiceBrowser | None = None
        self._service_name_to_id: dict[str, str] = {}

    def start(self, metadata: dict) -> None:
        self.stop()
        try:
            local_ip = get_preferred_ipv4(self.preferred_interface)
            self._zeroconf = Zeroconf(ip_version=IPVersion.V4Only)
            self._register_service(metadata, local_ip)
            listener = _KoyShareServiceListener(self)
            self._browser = ServiceBrowser(self._zeroconf, MDNS_SERVICE_TYPE, listener)
            logger.info("mDNS discovery active on %s (%s)", local_ip, MDNS_SERVICE_TYPE)
        except Exception as exc:
            logger.warning("mDNS discovery could not start (%s); UDP fallback will remain active.", exc)
            self.stop()

    def _register_service(self, metadata: dict, local_ip: str) -> None:
        assert self._zeroconf is not None
        short_id = self.local_device_id.replace("-", "")[:12]
        instance_name = f"KOY-{short_id}.{MDNS_SERVICE_TYPE}"
        caps = metadata.get("caps", ["tcp", "tls13", "resume", "folder", "multidevice"])
        txt_records = {
            "v": "1",
            "id": str(metadata["id"]),
            "name": str(metadata["name"]).encode("utf-8")[:60],
            "type": str(metadata.get("type", "desktop")),
            "os": str(metadata.get("os", "windows")),
            "osv": str(metadata.get("osv", "")),
            "fp": str(metadata.get("fp", ""))[:16],
            "caps": ",".join(caps) if isinstance(caps, list) else str(caps),
            "qport": str(metadata.get("qport", 0)),
        }
        all_ips: list[str] = [local_ip]
        for iface in list_active_interfaces(include_loopback=False):
            for ip in iface.ipv4_addresses:
                if ip not in all_ips:
                    all_ips.append(ip)
        addresses = [socket.inet_aton(ip) for ip in all_ips]
        self._service_info = ServiceInfo(
            type_=MDNS_SERVICE_TYPE,
            name=instance_name,
            addresses=addresses,
            port=int(metadata["port"]),
            properties=txt_records,
            server=f"koy-{short_id}.local.",
        )
        self._zeroconf.register_service(self._service_info, allow_name_change=True)

    def refresh(self, metadata: dict) -> None:
        self.start(metadata)

    def stop(self) -> None:
        if self._browser is not None:
            try:
                self._browser.cancel()
            except Exception:
                pass
            self._browser = None
        if self._zeroconf is not None:
            if self._service_info is not None:
                try:
                    self._zeroconf.unregister_service(self._service_info)
                except Exception:
                    pass
                self._service_info = None
            try:
                self._zeroconf.close()
            except Exception:
                pass
            self._zeroconf = None
        self._service_name_to_id.clear()

    def _handle_service_info(self, service_type: str, service_name: str) -> None:
        zc = self._zeroconf
        if zc is None:
            return
        try:
            info = zc.get_service_info(service_type, service_name, timeout=2000)
        except Exception:
            return
        if info is None:
            return

        props = {}
        for k, v in info.properties.items():
            key = k.decode("utf-8", errors="ignore") if isinstance(k, bytes) else str(k)
            val = v.decode("utf-8", errors="ignore") if isinstance(v, bytes) else str(v or "")
            props[key] = val

        dev_id = props.get("id", "")
        if not dev_id or dev_id == self.local_device_id:
            return

        addresses = info.parsed_scoped_addresses(IPVersion.V4Only)
        if not addresses:
            addresses = info.parsed_scoped_addresses(IPVersion.All)
        if not addresses:
            return

        self._service_name_to_id[service_name] = dev_id
        device = Device(
            id=dev_id,
            device_name=props.get("name") or f"Device-{dev_id[:6]}",
            device_type=props.get("type", "unknown"),
            operating_system=props.get("os", "unknown"),
            os_version=props.get("osv", ""),
            network_address=addresses[0],
            port=int(info.port or 47890),
            quic_port=int(props.get("qport", "0") or 0),
            public_identity=props.get("fp", ""),
            last_seen=now_ms(),
            connection_status="online",
            capabilities=props.get("caps", ""),
            discovery_source="mdns",
        )
        self.on_device_found(device)

    def _handle_service_removed(self, service_name: str) -> None:
        dev_id = self._service_name_to_id.pop(service_name, None)
        if dev_id and dev_id != self.local_device_id:
            self.on_device_removed(dev_id)


class _KoyShareServiceListener(ServiceListener):
    def __init__(self, parent: MdnsDiscovery) -> None:
        self.parent = parent

    def add_service(self, zc: Zeroconf, type_: str, name: str) -> None:
        self.parent._handle_service_info(type_, name)

    def update_service(self, zc: Zeroconf, type_: str, name: str) -> None:
        self.parent._handle_service_info(type_, name)

    def remove_service(self, zc: Zeroconf, type_: str, name: str) -> None:
        self.parent._handle_service_removed(name)
