"""Helpers and tests for single-file, 100-file, nested-folder, and duplicate-filename transfers."""

from __future__ import annotations

import asyncio
import hashlib
import os
from pathlib import Path

import pytest

from windows.database.models import Device, now_ms
from windows.database.repository import DatabaseRepository
from windows.network.security import load_or_create_identity
from windows.network.server import KoyShareServer
from windows.transfer.manager import TransferManager
from windows.transfer.scanner import compute_file_sha256


class PeerFixture:
    def __init__(self, root: Path, device_id: str, name: str, auto_accept: bool = True) -> None:
        self.root = root
        self.dl_dir = root / "downloads"
        self.dl_dir.mkdir(parents=True, exist_ok=True)
        self.identity = load_or_create_identity(root / "identity", device_id, name)
        self.repo = DatabaseRepository(root / "peer.db")
        self.device_id = device_id
        self.name = name
        self.port = 0
        self.auto_accept = auto_accept
        self.approval_decision: tuple[bool, bool, bool] = (True, False, False)

        async def _approve(offer: dict, sender: Device) -> tuple[bool, bool, bool]:
            return self.approval_decision

        self.manager = TransferManager(
            local_device_id=device_id,
            device_name=name,
            device_type="desktop",
            os_name="windows",
            os_version="11",
            identity=self.identity,
            repo=self.repo,
            download_dir_provider=lambda: self.dl_dir,
            tcp_port_provider=lambda: self.port,
            auto_accept_trusted=True,
            ask_before_receiving=not auto_accept,
            on_approval_needed=_approve,
        )
        self.server = KoyShareServer(
            identity=self.identity,
            on_connection=self.manager.handle_incoming_connection,
            host="127.0.0.1",
            port=0,
        )

    async def start(self) -> None:
        self.port = await self.server.start()

    async def stop(self) -> None:
        await self.server.stop()
        self.repo.close()

    def as_device(self) -> Device:
        return Device(
            id=self.device_id,
            device_name=self.name,
            device_type="desktop",
            operating_system="windows",
            os_version="11",
            network_address="127.0.0.1",
            port=self.port,
            public_identity=self.identity.fingerprint,
            last_seen=now_ms(),
            connection_status="online",
        )


@pytest.mark.asyncio
async def test_single_file_and_sha256_integrity(tmp_path: Path) -> None:
    sender = PeerFixture(tmp_path / "sender", "snd-001", "SenderPC")
    receiver = PeerFixture(tmp_path / "receiver", "rcv-001", "ReceiverPC")
    await sender.start()
    await receiver.start()
    try:
        src = tmp_path / "sample.bin"
        src.write_bytes(os.urandom(3 * 1024 * 1024 + 137))
        expected_sha = compute_file_sha256(src)

        result = await sender.manager.send_paths(receiver.as_device(), [src])
        assert result.status == "completed"
        assert result.progress == 100.0
        assert result.transferred_bytes == src.stat().st_size

        dst = receiver.dl_dir / "sample.bin"
        assert dst.exists()
        assert compute_file_sha256(dst) == expected_sha
    finally:
        await sender.stop()
        await receiver.stop()


@pytest.mark.asyncio
async def test_100_files_transfer_and_checksums(tmp_path: Path) -> None:
    sender = PeerFixture(tmp_path / "sender", "snd-100", "Sender100")
    receiver = PeerFixture(tmp_path / "receiver", "rcv-100", "Receiver100")
    await sender.start()
    await receiver.start()
    try:
        batch_dir = tmp_path / "batch100"
        batch_dir.mkdir()
        files: list[Path] = []
        expected: dict[str, str] = {}
        for i in range(100):
            f = batch_dir / f"asset_{i:03d}.dat"
            f.write_bytes(os.urandom(16 * 1024 + i))
            files.append(f)
            expected[f.name] = compute_file_sha256(f)

        result = await sender.manager.send_paths(receiver.as_device(), files)
        assert result.status == "completed"
        assert result.item_count == 100

        for name, sha in expected.items():
            dst = receiver.dl_dir / name
            assert dst.exists(), f"Missing {name}"
            assert compute_file_sha256(dst) == sha
    finally:
        await sender.stop()
        await receiver.stop()


@pytest.mark.asyncio
async def test_nested_folder_and_duplicate_filenames(tmp_path: Path) -> None:
    sender = PeerFixture(tmp_path / "sender", "snd-fld", "SenderFld")
    receiver = PeerFixture(tmp_path / "receiver", "rcv-fld", "ReceiverFld")
    await sender.start()
    await receiver.start()
    try:
        project = tmp_path / "DesignPack"
        (project / "assets" / "icons").mkdir(parents=True)
        (project / "docs").mkdir(parents=True)
        f1 = project / "readme.txt"
        f2 = project / "assets" / "icons" / "logo.png"
        f3 = project / "docs" / "spec.pdf"
        f1.write_text("hello koy share", encoding="utf-8")
        f2.write_bytes(b"\x89PNG\r\n\x1a\n" + os.urandom(4096))
        f3.write_bytes(b"%PDF-1.7\n" + os.urandom(8192))

        res = await sender.manager.send_paths(receiver.as_device(), [project])
        assert res.status == "completed"
        assert res.is_folder is True
        assert (receiver.dl_dir / "DesignPack" / "readme.txt").read_text(encoding="utf-8") == "hello koy share"
        assert compute_file_sha256(receiver.dl_dir / "DesignPack" / "assets" / "icons" / "logo.png") == compute_file_sha256(f2)
        assert compute_file_sha256(receiver.dl_dir / "DesignPack" / "docs" / "spec.pdf") == compute_file_sha256(f3)

        # Duplicate filename test: sending readme.txt twice must NEVER overwrite
        single = tmp_path / "dup.txt"
        single.write_text("version-1", encoding="utf-8")
        r1 = await sender.manager.send_paths(receiver.as_device(), [single])
        assert r1.status == "completed"
        single.write_text("version-2", encoding="utf-8")
        r2 = await sender.manager.send_paths(receiver.as_device(), [single])
        assert r2.status == "completed"

        assert (receiver.dl_dir / "dup.txt").read_text(encoding="utf-8") == "version-1"
        assert (receiver.dl_dir / "dup (1).txt").read_text(encoding="utf-8") == "version-2"
    finally:
        await sender.stop()
        await receiver.stop()


@pytest.mark.asyncio
async def test_trust_decline_and_blocked_device(tmp_path: Path) -> None:
    sender = PeerFixture(tmp_path / "sender", "snd-sec", "UntrustedLaptop")
    receiver = PeerFixture(tmp_path / "receiver", "rcv-sec", "GuardPC", auto_accept=False)
    await sender.start()
    await receiver.start()
    try:
        src = tmp_path / "note.txt"
        src.write_text("approval test", encoding="utf-8")

        # Decline
        receiver.approval_decision = (False, False, False)
        r_decl = await sender.manager.send_paths(receiver.as_device(), [src])
        assert r_decl.status == "rejected"
        assert not (receiver.dl_dir / "note.txt").exists()

        # Block
        receiver.approval_decision = (False, False, True)
        r_blk = await sender.manager.send_paths(receiver.as_device(), [src])
        assert r_blk.status == "rejected"
        assert receiver.repo.get_device("snd-sec").trust_status == "blocked"

        # Subsequent connection from blocked device must fail at HELLO
        r_after = await sender.manager.send_paths(receiver.as_device(), [src])
        assert r_after.status == "failed"
    finally:
        await sender.stop()
        await receiver.stop()


@pytest.mark.asyncio
async def test_text_messaging_roundtrip(tmp_path: Path) -> None:
    a = PeerFixture(tmp_path / "a", "txt-a", "PC-A")
    b = PeerFixture(tmp_path / "b", "txt-b", "PC-B")
    await a.start()
    await b.start()
    try:
        msg = await a.manager.send_text_message(b.as_device(), "Hey, sending the design pack now!")
        assert msg.body == "Hey, sending the design pack now!"
        await asyncio.sleep(0.1)
        received = b.repo.list_messages("txt-a")
        assert len(received) == 1
        assert received[0].body == "Hey, sending the design pack now!"
    finally:
        await a.stop()
        await b.stop()


@pytest.mark.asyncio
async def test_offline_pending_message_auto_delivers_and_marks_seen(tmp_path: Path) -> None:
    from windows.database.models import Device

    a = PeerFixture(tmp_path / "a", "pend-a", "PC-A")
    b = PeerFixture(tmp_path / "b", "pend-b", "Phone-B")
    await a.start()
    try:
        # B is offline (no server started, unreachable port)
        offline_b = Device(
            id="pend-b",
            device_name="Phone-B",
            device_type="phone",
            operating_system="android",
            network_address="127.0.0.1",
            port=1,
            connection_status="offline",
        )
        msg = await a.manager.send_text_message(offline_b, "Call me when online")
        assert msg.status == "pending"
        saved_a = a.repo.get_message(msg.id)
        assert saved_a is not None and saved_a.status == "pending"

        # Now B comes online on a real port
        await b.start()
        delivered_count = await a.manager.flush_pending_messages(b.as_device())
        assert delivered_count == 1
        await asyncio.sleep(0.1)

        # A sees delivered; B received the message
        assert a.repo.get_message(msg.id).status == "delivered"
        received = b.repo.list_messages("pend-a")
        assert len(received) == 1 and received[0].body == "Call me when online"

        # B opens the chat and marks it seen -> A receives MESSAGE_RECEIPT("seen")
        seen_count = await b.manager.mark_chat_seen(a.as_device())
        assert seen_count == 1
        await asyncio.sleep(0.15)
        assert a.repo.get_message(msg.id).status == "seen"

        # Typing indicator & Delete for everyone over TLS 1.3
        typing_events: list[tuple[str, bool]] = []
        deleted_events: list[tuple[str, str]] = []
        orig_on_event = b.manager.on_event

        def _capture(ev: str, payload: object) -> None:
            if ev == "peer_typing" and isinstance(payload, tuple):
                typing_events.append(payload)
            elif ev == "message_deleted" and isinstance(payload, tuple):
                deleted_events.append(payload)
            if orig_on_event:
                orig_on_event(ev, payload)

        b.manager.on_event = _capture
        await a.manager.send_typing_indicator(b.as_device(), True)
        await a.manager.send_message_delete(b.as_device(), [msg.id])
        await asyncio.sleep(0.15)
        assert ("pend-a", True) in typing_events
        assert ("pend-a", msg.id) in deleted_events
        assert b.repo.list_messages("pend-a") == []
    finally:
        await a.stop()
        await b.stop()


@pytest.mark.asyncio
async def test_skip_duplicates_sync_and_offline_group_replay(tmp_path: Path) -> None:
    from windows.database.models import DeviceGroup, GroupMessage

    a = PeerFixture(tmp_path / "a", "sync-a", "PC-A")
    b = PeerFixture(tmp_path / "b", "sync-b", "Vivo-B")
    await a.start()
    try:
        # Create group + old group message while Vivo-B is OFFLINE
        grp = DeviceGroup(id="grp-offline-1", name="Team Sync", member_ids=["sync-b"])
        a.repo.create_or_update_group(grp)
        a.repo.add_group_message(GroupMessage(id="gmsg-old-1", group_id=grp.id, body="Old group hello", sent_count=0))

        # Vivo-B comes online -> flush_pending_messages auto-syncs group & old group SMS!
        await b.start()
        assert a.manager.needs_peer_sync("sync-b") is True
        await a.manager.flush_pending_messages(b.as_device())
        await asyncio.sleep(0.15)
        b_grp = b.repo.get_group("grp-offline-1")
        assert b_grp is not None and b_grp.name == "Team Sync"
        b_gmsgs = b.repo.list_group_messages("grp-offline-1")
        assert len(b_gmsgs) == 1 and "Old group hello" in b_gmsgs[0].body

        # Smart sync without duplicates (skip_duplicates=True)
        vid = tmp_path / "downloaded_clip.mp4"
        vid.write_bytes(b"VIDEO_BYTES_1234567890")
        tr1 = await a.manager.send_paths(b.as_device(), [vid], skip_duplicates=True)
        tr2 = await a.manager.send_paths(b.as_device(), [vid], skip_duplicates=True)
        assert tr1.status == "completed" and tr2.status == "completed"
        files_in_dl = sorted(p.name for p in b.dl_dir.iterdir() if p.is_file())
        assert files_in_dl == ["downloaded_clip.mp4"]
    finally:
        await a.stop()
        await b.stop()


@pytest.mark.asyncio
async def test_transfer_with_sha256_disabled_fast_mode(tmp_path: Path) -> None:
    a = PeerFixture(tmp_path / "a", "fast-a", "Sender-Fast")
    b = PeerFixture(tmp_path / "b", "fast-b", "Receiver-Default")
    a.manager.verify_sha256 = False
    await a.start()
    await b.start()
    try:
        payload = os.urandom(3 * 1024 * 1024 + 137)
        src = tmp_path / "fast_movie.bin"
        src.write_bytes(payload)

        tr = await a.manager.send_paths(b.as_device(), [src])
        assert tr.status == "completed"
        out = b.dl_dir / "fast_movie.bin"
        assert out.exists() and out.read_bytes() == payload
        items = a.repo.list_transfer_items(tr.transfer_id)
        assert len(items) == 1 and items[0].checksum == ""
    finally:
        await a.stop()
        await b.stop()
