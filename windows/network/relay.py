"""Transparent end-to-end TLS 1.3 TCP Bridge Relay for KOY SHARE.

Allows a dual-homed device (e.g. a phone running USB Tethering + Wi-Fi Hotspot, or a PC on
Ethernet + Wi-Fi) to relay raw encrypted TLS 1.3 byte streams between two isolated subnets
(such as Computer on USB Tethering <-> HONOR on Wi-Fi Hotspot) without ever seeing plaintext.

Security:
- Strictly allowlisted: only relays to `target_device_id` currently online in DiscoveryManager.
- End-to-end TLS 1.3 + ECDSA P-256 mutual auth runs directly between the two endpoints.
"""

from __future__ import annotations

import asyncio
import logging
import socket
from typing import Callable

from windows.network.transport import tune_tcp_socket

logger = logging.getLogger("koyshare.network.relay")

DEFAULT_RELAY_PORT = 47893
RELAY_HEADER_PREFIX = "KOYRELAY "
RELAY_PIPE_CHUNK = 256 * 1024  # 256 KiB per splice read

TargetLookup = Callable[[str], tuple[str, int] | None]


class TcpBridgeRelayServer:
    """Lightweight asyncio TCP bridge relay listening on port 47893 (or ephemeral fallback)."""

    def __init__(
        self,
        target_lookup: TargetLookup,
        host: str = "0.0.0.0",
        port: int = DEFAULT_RELAY_PORT,
    ) -> None:
        self._target_lookup = target_lookup
        self.host = host
        self.preferred_port = port
        self.bound_port: int = 0
        self._server: asyncio.AbstractServer | None = None
        self._active_tasks: set[asyncio.Task] = set()

    async def start(self) -> int:
        if self._server is not None:
            return self.bound_port
        try:
            self._server = await asyncio.start_server(
                self._handle_client,
                host=self.host,
                port=self.preferred_port,
                reuse_address=True,
                backlog=64,
            )
        except OSError:
            self._server = await asyncio.start_server(
                self._handle_client,
                host=self.host,
                port=0,
                reuse_address=True,
                backlog=64,
            )
        socks = self._server.sockets or []
        self.bound_port = int(socks[0].getsockname()[1]) if socks else self.preferred_port
        logger.info("KOY Bridge Relay listening on %s:%d", self.host, self.bound_port)
        return self.bound_port

    async def stop(self) -> None:
        if self._server is not None:
            self._server.close()
            try:
                await self._server.wait_closed()
            except Exception:
                pass
            self._server = None
        for t in list(self._active_tasks):
            t.cancel()
        self._active_tasks.clear()

    async def _handle_client(
        self,
        client_reader: asyncio.StreamReader,
        client_writer: asyncio.StreamWriter,
    ) -> None:
        task = asyncio.current_task()
        if task is not None:
            self._active_tasks.add(task)
        target_writer: asyncio.StreamWriter | None = None
        try:
            client_sock = client_writer.get_extra_info("socket")
            if isinstance(client_sock, socket.socket):
                tune_tcp_socket(client_sock)

            raw_line = await asyncio.wait_for(client_reader.readline(), timeout=5.0)
            line = raw_line.decode("utf-8", errors="ignore").strip()
            if not line.startswith(RELAY_HEADER_PREFIX):
                client_writer.write(b"ERR bad_header\n")
                await client_writer.drain()
                return

            target_id = line[len(RELAY_HEADER_PREFIX):].strip()
            target = self._target_lookup(target_id) if target_id else None
            if target is None:
                client_writer.write(b"ERR unknown_peer\n")
                await client_writer.drain()
                return

            target_host, target_port = target
            try:
                target_reader, target_writer = await asyncio.wait_for(
                    asyncio.open_connection(target_host, target_port),
                    timeout=5.0,
                )
            except Exception as exc:
                client_writer.write(f"ERR unreachable:{exc}\n".encode("utf-8", errors="ignore"))
                await client_writer.drain()
                return

            target_sock = target_writer.get_extra_info("socket")
            if isinstance(target_sock, socket.socket):
                tune_tcp_socket(target_sock)

            client_writer.write(b"OK\n")
            await client_writer.drain()

            async def _pump(src: asyncio.StreamReader, dst: asyncio.StreamWriter) -> None:
                try:
                    while True:
                        chunk = await src.read(RELAY_PIPE_CHUNK)
                        if not chunk:
                            break
                        dst.write(chunk)
                        await dst.drain()
                except Exception:
                    pass
                finally:
                    try:
                        if dst.can_write_eof():
                            dst.write_eof()
                    except Exception:
                        pass

            t1 = asyncio.create_task(_pump(client_reader, target_writer))
            t2 = asyncio.create_task(_pump(target_reader, client_writer))
            await asyncio.gather(t1, t2, return_exceptions=True)
        except Exception as exc:
            logger.debug("Bridge relay session ended: %s", exc)
        finally:
            for w in (target_writer, client_writer):
                if w is not None:
                    try:
                        w.close()
                    except Exception:
                        pass
            if task is not None:
                self._active_tasks.discard(task)
