"""TLS 1.3 server accepting incoming KSP/1.0 peer connections on native SSLSockets."""

from __future__ import annotations

import asyncio
import logging
import socket
import ssl
import threading
from typing import Awaitable, Callable

from windows.network.security import DeviceIdentity
from windows.network.transport import TcpTlsConnection, _IO_EXECUTOR, tune_tcp_socket

logger = logging.getLogger("koyshare.server")

ConnectionHandler = Callable[[TcpTlsConnection], Awaitable[None]]


class KoyShareServer:
    """Accepts TLS 1.3 KSP/1.0 connections using native OpenSSL SSLSockets."""

    def __init__(
        self,
        identity: DeviceIdentity,
        on_connection: ConnectionHandler,
        host: str = "0.0.0.0",
        port: int = 47890,
    ) -> None:
        self.identity = identity
        self.on_connection = on_connection
        self.host = host
        self.requested_port = port
        self.bound_port: int = port
        self._listen_sock: socket.socket | None = None
        self._ssl_ctx: ssl.SSLContext | None = None
        self._loop: asyncio.AbstractEventLoop | None = None
        self._accept_thread: threading.Thread | None = None
        self._stopping = False
        self._active_tasks: set[asyncio.Task] = set()

    async def start(self) -> int:
        self._stopping = False
        self._loop = asyncio.get_running_loop()
        self._ssl_ctx = self.identity.build_server_ssl_context()

        srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        tune_tcp_socket(srv)
        try:
            srv.bind((self.host, self.requested_port))
        except OSError as exc:
            if self.requested_port != 0:
                logger.warning("Port %d busy (%s); falling back to ephemeral port.", self.requested_port, exc)
                srv.bind((self.host, 0))
            else:
                srv.close()
                raise
        srv.listen(128)
        self._listen_sock = srv
        self.bound_port = int(srv.getsockname()[1])

        self._accept_thread = threading.Thread(
            target=self._accept_loop,
            name=f"koy-accept-{self.bound_port}",
            daemon=True,
        )
        self._accept_thread.start()
        logger.info("KSP/1.0 TLS 1.3 server listening on %s:%d", self.host, self.bound_port)
        return self.bound_port

    def _accept_loop(self) -> None:
        srv = self._listen_sock
        loop = self._loop
        if srv is None or loop is None:
            return
        while not self._stopping:
            try:
                raw_sock, addr = srv.accept()
            except OSError:
                break
            if self._stopping:
                try:
                    raw_sock.close()
                except Exception:
                    pass
                break
            try:
                loop.call_soon_threadsafe(self._spawn_client, raw_sock, addr)
            except RuntimeError:
                try:
                    raw_sock.close()
                except Exception:
                    pass
                break

    def _spawn_client(self, raw_sock: socket.socket, addr: tuple) -> None:
        if self._stopping or self._loop is None:
            try:
                raw_sock.close()
            except Exception:
                pass
            return
        task = self._loop.create_task(self._handle_raw_client(raw_sock, addr))
        self._active_tasks.add(task)
        task.add_done_callback(self._active_tasks.discard)

    def _wrap_server_socket(self, raw_sock: socket.socket) -> ssl.SSLSocket:
        assert self._ssl_ctx is not None
        tune_tcp_socket(raw_sock)
        raw_sock.settimeout(15.0)
        ssl_sock = self._ssl_ctx.wrap_socket(raw_sock, server_side=True)
        ssl_sock.settimeout(None)
        return ssl_sock

    async def _handle_raw_client(self, raw_sock: socket.socket, addr: tuple) -> None:
        loop = asyncio.get_running_loop()
        try:
            ssl_sock = await loop.run_in_executor(_IO_EXECUTOR, self._wrap_server_socket, raw_sock)
        except Exception as exc:
            logger.debug("TLS handshake failed from %s: %s", addr, exc)
            try:
                raw_sock.close()
            except Exception:
                pass
            return

        conn = TcpTlsConnection(ssl_sock)
        logger.debug(
            "Accepted connection from %s:%d (%s %s)",
            conn.peer_host,
            conn.peer_port,
            conn.tls_version,
            conn.cipher_name,
        )
        try:
            await self.on_connection(conn)
        except asyncio.IncompleteReadError:
            logger.debug("Peer %s closed connection cleanly.", conn.peer_host)
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            logger.warning("Error handling peer %s: %s", conn.peer_host, exc)
        finally:
            await conn.close()

    async def stop(self) -> None:
        self._stopping = True
        if self._listen_sock is not None:
            try:
                self._listen_sock.close()
            except Exception:
                pass
            self._listen_sock = None
        if self._accept_thread is not None and self._accept_thread.is_alive():
            self._accept_thread.join(timeout=1.0)
            self._accept_thread = None
        for task in list(self._active_tasks):
            task.cancel()
        if self._active_tasks:
            await asyncio.gather(*self._active_tasks, return_exceptions=True)
        self._active_tasks.clear()
        logger.info("KSP/1.0 server stopped.")
