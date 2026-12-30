"""Full-duplex KSP/1.0 CallSession and CallManager over TLS 1.3 with optional AES-256-GCM UDP media & adaptive quality."""

from __future__ import annotations

import asyncio
import base64
import logging
import os
import time
import uuid
from typing import Awaitable, Callable

from windows.call.adaptive import AdaptiveMediaController, CallTelemetry, VideoProfile
from windows.call.udp_media import UdpMediaChannel
from windows.database.models import Device, now_ms
from windows.network.protocol import (
    DEFAULT_AUDIO_CHANNELS,
    DEFAULT_AUDIO_RATE_HZ,
    FrameType,
    decode_media_audio,
    decode_media_video,
    encode_media_audio,
    encode_media_video,
)
from windows.network.transport import TcpTlsConnection

logger = logging.getLogger("koyshare.call")

CallApprovalCallback = Callable[[str, Device, str], Awaitable[bool]]
# (call_id, sender, mode) -> accepted
CallEventCallback = Callable[[str, object], None]


class CallSession:
    """Manages one active full-duplex call with TLS control/fallback, optional UDP media, and adaptive video."""

    def __init__(
        self,
        call_id: str,
        peer: Device,
        mode: str,
        conn: TcpTlsConnection,
        on_event: CallEventCallback,
        network_mode: str = "local",
        quality_mode: str = "auto",
        udp_channel: UdpMediaChannel | None = None,
    ) -> None:
        self.call_id = call_id
        self.peer = peer
        self.mode = mode  # "audio" | "video" | "screen"
        self.conn = conn
        self.on_event = on_event
        self.network_mode = "online" if network_mode == "online" else "local"
        self.adaptive = AdaptiveMediaController(network_mode=self.network_mode, quality_mode=quality_mode)
        self.udp_channel = udp_channel

        self.mic_muted = False
        self.video_source = "camera" if mode == "video" else ("screen" if mode == "screen" else "none")
        self._closed = False
        self._loop: asyncio.AbstractEventLoop | None = None
        self._audio_out: asyncio.Queue[bytes] = asyncio.Queue(maxsize=12)
        self._video_out: asyncio.Queue[tuple[int, int, int, bytes]] = asyncio.Queue(maxsize=3)
        self._queue_drops = 0
        self._tls_rtt_ms = 0.0
        self._sender_task: asyncio.Task | None = None
        self._recv_task: asyncio.Task | None = None
        self._probe_task: asyncio.Task | None = None

    @property
    def current_profile(self) -> VideoProfile:
        return self.adaptive.current_profile

    def set_quality_mode(self, mode: str) -> None:
        profile = self.adaptive.set_quality_mode(mode)
        self.on_event("call_profile", (self.call_id, profile))
        self._emit_telemetry()

    def enqueue_audio(self, pcm_bytes: bytes) -> None:
        if self._closed or self.mic_muted or not self._loop:
            return

        def _put() -> None:
            if self.udp_channel is not None and self.udp_channel.is_active:
                self.udp_channel.send_audio(pcm_bytes)
                return
            if self._audio_out.full():
                try:
                    self._audio_out.get_nowait()
                except asyncio.QueueEmpty:
                    pass
            try:
                self._audio_out.put_nowait(pcm_bytes)
            except asyncio.QueueFull:
                pass

        self._loop.call_soon_threadsafe(_put)

    def enqueue_video(self, source: int, width: int, height: int, jpeg_bytes: bytes) -> None:
        if self._closed or not self._loop or not self.adaptive.current_profile.video_enabled:
            return

        def _put() -> None:
            if self.udp_channel is not None and self.udp_channel.is_active:
                self.udp_channel.send_video(source, width, height, jpeg_bytes)
                return
            if self._video_out.full():
                try:
                    self._video_out.get_nowait()
                    self._queue_drops += 1
                except asyncio.QueueEmpty:
                    pass
            try:
                self._video_out.put_nowait((source, width, height, jpeg_bytes))
            except asyncio.QueueFull:
                self._queue_drops += 1

        self._loop.call_soon_threadsafe(_put)

    async def send_state(self, mic_muted: bool, video_source: str) -> None:
        self.mic_muted = mic_muted
        self.video_source = video_source
        if not self._closed:
            try:
                await self.conn.send_json(
                    FrameType.CALL_STATE,
                    {
                        "call_id": self.call_id,
                        "mic_muted": mic_muted,
                        "video_source": video_source,
                    },
                )
            except Exception:
                pass

    def _emit_telemetry(self) -> None:
        udp_active = False
        udp_rtt = 0.0
        loss_pct = 0.0
        if self.udp_channel is not None:
            udp_active, udp_rtt, loss_pct = self.udp_channel.get_stats()
        prof = self.adaptive.current_profile
        transport = "UDP" if udp_active else "TLS"
        rtt_ms = udp_rtt if (udp_active and udp_rtt > 0) else self._tls_rtt_ms
        tel = CallTelemetry(
            transport=transport,
            profile_name=prof.name,
            width=prof.cam_w,
            height=prof.cam_h,
            fps=prof.cam_fps,
            rtt_ms=rtt_ms,
            loss_pct=loss_pct,
            network_mode=self.network_mode,
            video_enabled=prof.video_enabled,
        )
        self.on_event("call_telemetry", (self.call_id, tel, prof))

    async def run(self) -> None:
        self._loop = asyncio.get_running_loop()
        if self.udp_channel is not None:
            self.udp_channel.on_audio = lambda pcm: self.on_event("call_audio", (self.call_id, pcm))
            self.udp_channel.on_video = lambda src, w, h, jpeg: self.on_event(
                "call_video", (self.call_id, src, w, h, jpeg)
            )
            # Fire immediate probe so UDP promotes quickly
            self.udp_channel.send_probe()

        self.on_event("call_connected", (self.call_id, self.peer, self.mode))
        self.on_event("call_profile", (self.call_id, self.adaptive.current_profile))
        self._emit_telemetry()

        self._sender_task = asyncio.create_task(self._send_loop(), name=f"call-tx-{self.call_id[:6]}")
        self._recv_task = asyncio.create_task(self._recv_loop(), name=f"call-rx-{self.call_id[:6]}")
        self._probe_task = asyncio.create_task(self._probe_and_adapt_loop(), name=f"call-ad-{self.call_id[:6]}")
        try:
            done, pending = await asyncio.wait(
                [self._sender_task, self._recv_task],
                return_when=asyncio.FIRST_COMPLETED,
            )
            if self._probe_task is not None:
                self._probe_task.cancel()
            for t in pending:
                t.cancel()
            await asyncio.gather(*pending, self._probe_task, return_exceptions=True)
            for t in done:
                _ = t.exception() if not t.cancelled() else None
        finally:
            await self.end("ended")

    async def _probe_and_adapt_loop(self) -> None:
        tick = 0
        while not self._closed and not self.conn.is_closed:
            await asyncio.sleep(1.0)
            tick += 1
            if self.udp_channel is not None:
                self.udp_channel.send_probe()
            if tick % 2 == 0:
                # TLS ping for fallback RTT measurement
                try:
                    await self.conn.send_json(
                        FrameType.PING,
                        {"ts_mono_ms": int(time.monotonic() * 1000)},
                    )
                except Exception:
                    pass
                udp_active, udp_rtt, loss_pct = (
                    self.udp_channel.get_stats() if self.udp_channel is not None else (False, 0.0, 0.0)
                )
                rtt = udp_rtt if (udp_active and udp_rtt > 0) else self._tls_rtt_ms
                drops = self._queue_drops
                self._queue_drops = 0
                prev_prof = self.adaptive.current_profile
                next_prof = self.adaptive.update_metrics(rtt_ms=rtt, loss_pct=loss_pct, queue_drops=drops)
                if next_prof != prev_prof:
                    self.on_event("call_profile", (self.call_id, next_prof))
                self._emit_telemetry()

    async def _send_loop(self) -> None:
        while not self._closed and not self.conn.is_closed:
            sent_any = False
            try:
                pcm = self._audio_out.get_nowait()
                await self.conn.send_raw(FrameType.MEDIA_AUDIO, encode_media_audio(now_ms(), pcm))
                sent_any = True
            except asyncio.QueueEmpty:
                pass
            try:
                src, w, h, jpeg = self._video_out.get_nowait()
                await self.conn.send_raw(FrameType.MEDIA_VIDEO, encode_media_video(now_ms(), src, w, h, jpeg))
                sent_any = True
            except asyncio.QueueEmpty:
                pass
            if not sent_any:
                await asyncio.sleep(0.01)

    async def _recv_loop(self) -> None:
        while not self._closed and not self.conn.is_closed:
            frame = await self.conn.recv_frame()
            ft = frame.frame_type
            if ft == FrameType.MEDIA_AUDIO:
                _, pcm = decode_media_audio(frame.payload)
                self.on_event("call_audio", (self.call_id, pcm))
            elif ft == FrameType.MEDIA_VIDEO:
                _, src, w, h, jpeg = decode_media_video(frame.payload)
                self.on_event("call_video", (self.call_id, src, w, h, jpeg))
            elif ft == FrameType.CALL_STATE:
                obj = frame.json()
                self.on_event(
                    "call_state",
                    (self.call_id, bool(obj.get("mic_muted", False)), str(obj.get("video_source", "none"))),
                )
            elif ft in (FrameType.CALL_END, FrameType.CALL_REJECT):
                reason = frame.json().get("reason", "Call ended")
                self.on_event("call_ended", (self.call_id, reason))
                self._closed = True
                return
            elif ft == FrameType.PING:
                await self.conn.send_json(FrameType.PONG, frame.json())
            elif ft == FrameType.PONG:
                try:
                    sent_ms = int(frame.json().get("ts_mono_ms", 0))
                    now_mono_ms = int(time.monotonic() * 1000)
                    if sent_ms > 0 and now_mono_ms >= sent_ms:
                        sample = float(now_mono_ms - sent_ms)
                        self._tls_rtt_ms = sample if self._tls_rtt_ms <= 0 else (0.3 * sample + 0.7 * self._tls_rtt_ms)
                except Exception:
                    pass

    async def end(self, reason: str = "Ended by user") -> None:
        if self._closed:
            return
        self._closed = True
        if self.udp_channel is not None:
            self.udp_channel.close()
            self.udp_channel = None
        try:
            if not self.conn.is_closed:
                await self.conn.send_json(
                    FrameType.CALL_END,
                    {"call_id": self.call_id, "reason": reason},
                )
        except Exception:
            pass
        await self.conn.close()
        self.on_event("call_ended", (self.call_id, reason))


class CallManager:
    """Coordinates outgoing and incoming KSP/1.0 real-time calls with optional UDP media negotiation."""

    def __init__(
        self,
        connect_and_hello: Callable[[Device], Awaitable[TcpTlsConnection]],
        on_approval_needed: CallApprovalCallback | None = None,
        on_event: CallEventCallback | None = None,
        network_mode_provider: Callable[[], str] = lambda: "local",
        quality_mode_provider: Callable[[], str] = lambda: "auto",
        prefer_udp_provider: Callable[[], bool] = lambda: True,
        udp_port_provider: Callable[[], int] = lambda: 47892,
    ) -> None:
        self.connect_and_hello = connect_and_hello
        self.on_approval_needed = on_approval_needed
        self.on_event = on_event or (lambda *_: None)
        self.network_mode_provider = network_mode_provider
        self.quality_mode_provider = quality_mode_provider
        self.prefer_udp_provider = prefer_udp_provider
        self.udp_port_provider = udp_port_provider
        self.active_session: CallSession | None = None

    async def _maybe_start_udp(self, key: bytes) -> UdpMediaChannel | None:
        if not self.prefer_udp_provider():
            return None
        try:
            ch = UdpMediaChannel(key=key, local_port=int(self.udp_port_provider() or 47892))
            await ch.start()
            return ch
        except Exception as exc:
            logger.warning("Could not bind UDP media socket (%s); falling back to TLS.", exc)
            return None

    async def start_call(self, peer: Device, mode: str = "audio") -> CallSession | None:
        if self.active_session is not None:
            await self.active_session.end("Replaced by new call")
        call_id = str(uuid.uuid4())
        conn = await self.connect_and_hello(peer)
        udp_ch: UdpMediaChannel | None = None
        try:
            net_mode = self.network_mode_provider()
            q_mode = self.quality_mode_provider()
            udp_key = os.urandom(32)
            udp_ch = await self._maybe_start_udp(udp_key)
            invite_payload: dict = {
                "call_id": call_id,
                "mode": mode,
                "audio_rate": DEFAULT_AUDIO_RATE_HZ,
                "audio_channels": DEFAULT_AUDIO_CHANNELS,
                "network_mode": net_mode,
                "quality_profile": q_mode,
            }
            if udp_ch is not None and udp_ch.bound_port > 0:
                invite_payload["udp_port"] = udp_ch.bound_port
                invite_payload["udp_key_b64"] = base64.b64encode(udp_key).decode("ascii")

            await conn.send_json(FrameType.CALL_INVITE, invite_payload)
            resp = await asyncio.wait_for(conn.recv_frame(), timeout=45.0)
            if resp.frame_type == FrameType.CALL_REJECT:
                reason = resp.json().get("reason", "Declined")
                if udp_ch is not None:
                    udp_ch.close()
                self.on_event("call_ended", (call_id, reason))
                await conn.close()
                return None
            if resp.frame_type != FrameType.CALL_ACCEPT:
                if udp_ch is not None:
                    udp_ch.close()
                self.on_event("call_ended", (call_id, f"Unexpected response: {resp.frame_type.name}"))
                await conn.close()
                return None

            acc = resp.json()
            peer_udp_port = int(acc.get("udp_port") or 0)
            if udp_ch is not None and peer_udp_port > 0:
                udp_ch.set_peer(peer.network_address, peer_udp_port)
            elif udp_ch is not None:
                udp_ch.close()
                udp_ch = None

            session = CallSession(
                call_id,
                peer,
                mode,
                conn,
                self.on_event,
                network_mode=net_mode,
                quality_mode=q_mode,
                udp_channel=udp_ch,
            )
            self.active_session = session
            try:
                await session.run()
            finally:
                if self.active_session is session:
                    self.active_session = None
            return session
        except Exception as exc:
            if udp_ch is not None:
                udp_ch.close()
            self.on_event("call_ended", (call_id, str(exc)))
            await conn.close()
            return None

    async def handle_incoming_call(
        self, conn: TcpTlsConnection, sender: Device, invite: dict
    ) -> None:
        call_id = str(invite.get("call_id") or uuid.uuid4())
        mode = str(invite.get("mode") or "audio")
        if self.active_session is not None:
            await conn.send_json(FrameType.CALL_REJECT, {"call_id": call_id, "reason": "Busy"})
            return

        accepted = True
        if self.on_approval_needed is not None:
            accepted = await self.on_approval_needed(call_id, sender, mode)
        if not accepted:
            await conn.send_json(FrameType.CALL_REJECT, {"call_id": call_id, "reason": "Declined"})
            return

        net_mode = "online" if invite.get("network_mode") == "online" else self.network_mode_provider()
        q_mode = self.quality_mode_provider()
        udp_ch: UdpMediaChannel | None = None
        caller_udp_port = int(invite.get("udp_port") or 0)
        caller_key_b64 = str(invite.get("udp_key_b64") or "")
        if caller_udp_port > 0 and caller_key_b64 and self.prefer_udp_provider():
            try:
                key_bytes = base64.b64decode(caller_key_b64)
                if len(key_bytes) == 32:
                    udp_ch = await self._maybe_start_udp(key_bytes)
                    if udp_ch is not None:
                        udp_ch.set_peer(sender.network_address, caller_udp_port)
            except Exception as exc:
                logger.warning("Invalid caller UDP key (%s); using TLS media.", exc)
                udp_ch = None

        acc_payload: dict = {
            "call_id": call_id,
            "mode": mode,
            "audio_rate": DEFAULT_AUDIO_RATE_HZ,
            "audio_channels": DEFAULT_AUDIO_CHANNELS,
            "network_mode": net_mode,
        }
        if udp_ch is not None and udp_ch.bound_port > 0:
            acc_payload["udp_port"] = udp_ch.bound_port

        await conn.send_json(FrameType.CALL_ACCEPT, acc_payload)
        session = CallSession(
            call_id,
            sender,
            mode,
            conn,
            self.on_event,
            network_mode=net_mode,
            quality_mode=q_mode,
            udp_channel=udp_ch,
        )
        self.active_session = session
        try:
            await session.run()
        finally:
            if self.active_session is session:
                self.active_session = None
