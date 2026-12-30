"""Tests for AvatarStore, live TLS 1.3 PROFILE_SYNC, and stable device ordering + unread badges."""

from __future__ import annotations

import asyncio
from pathlib import Path

import pytest
from PIL import Image

from tests.transfer.test_single_and_multi_file import PeerFixture
from windows.app.avatar_store import MAX_AVATAR_BYTES, AvatarStore
from windows.database.models import Device, Message
from windows.database.repository import DatabaseRepository


def test_avatar_store_resizes_validates_and_clears(tmp_path: Path) -> None:
    store = AvatarStore(tmp_path / "avatars")
    src = tmp_path / "photo.png"
    Image.new("RGB", (640, 360), color=(40, 140, 230)).save(src)

    raw = store.save_self_avatar_from_file(src)
    assert 0 < len(raw) <= MAX_AVATAR_BYTES
    assert store.get_self_avatar_path() is not None
    b64 = store.get_self_avatar_b64()
    assert b64

    # Peer save succeeds for valid image, rejects bad header, clears on empty string
    assert store.save_peer_avatar_b64("peer-1", b64) is True
    assert store.get_peer_avatar_path("peer-1") is not None
    assert store.save_peer_avatar_b64("peer-bad", "bm90LWFuLWltYWdl") is False
    assert store.get_peer_avatar_path("peer-bad") is None
    assert store.save_peer_avatar_b64("peer-1", "") is True
    assert store.get_peer_avatar_path("peer-1") is None

    store.clear_self_avatar()
    assert store.get_self_avatar_path() is None


@pytest.mark.asyncio
async def test_profile_sync_updates_name_and_avatar_over_tls(tmp_path: Path) -> None:
    p1 = PeerFixture(tmp_path / "p1", "prof-1", "PC-One")
    p2 = PeerFixture(tmp_path / "p2", "prof-2", "PC-Two")
    p1.manager.avatar_store = AvatarStore(tmp_path / "p1" / "avatars")
    p2.manager.avatar_store = AvatarStore(tmp_path / "p2" / "avatars")

    src = tmp_path / "av.png"
    Image.new("RGB", (300, 300), color=(220, 70, 90)).save(src)
    p1.manager.avatar_store.save_self_avatar_from_file(src)

    await asyncio.gather(p1.start(), p2.start())
    try:
        p1.manager.device_name = "Studio Boss"
        sent = await p1.manager.sync_profile_to_peers([p2.as_device()])
        assert sent == 1
        await asyncio.sleep(0.1)

        peer_rec = p2.repo.get_device("prof-1")
        assert peer_rec is not None
        assert peer_rec.device_name == "Studio Boss"
        assert p2.manager.avatar_store.get_peer_avatar_path("prof-1") is not None

        # Clear avatar and sync again
        p1.manager.avatar_store.clear_self_avatar()
        sent2 = await p1.manager.sync_profile_to_peers([p2.as_device()])
        assert sent2 == 1
        await asyncio.sleep(0.1)
        assert p2.manager.avatar_store.get_peer_avatar_path("prof-1") is None
    finally:
        await asyncio.gather(p1.stop(), p2.stop())


def test_device_list_stays_stable_on_heartbeats_and_moves_only_on_new_message(tmp_path: Path) -> None:
    repo = DatabaseRepository(tmp_path / "order.db")
    try:
        a = Device(id="dev-a", device_name="Alpha", connection_status="online", last_seen=1000)
        b = Device(id="dev-b", device_name="Beta", connection_status="online", last_seen=1000)
        repo.upsert_device(a)
        repo.upsert_device(b)

        # Deterministic alphabetical tie-break when no messages exist
        assert [d.id for d in repo.list_devices()] == ["dev-a", "dev-b"]

        # Heartbeat bump on Beta must NOT reorder the list!
        b.last_seen = 9999999
        repo.upsert_device(b)
        assert [d.id for d in repo.list_devices()] == ["dev-a", "dev-b"]

        # Real message on Beta DOES move Beta to the top + tracks unread count!
        conv_b = repo.get_or_create_conversation("dev-b")
        repo.add_message(
            Message(
                id="m-b1",
                conversation_id=conv_b.id,
                device_id="dev-b",
                direction="incoming",
                message_type="text",
                body="New message!",
                created_at=2000,
            )
        )
        repo.increment_unread("dev-b")
        assert [d.id for d in repo.list_devices()] == ["dev-b", "dev-a"]

        summaries = repo.get_device_chat_summaries()
        assert summaries["dev-b"] == ("New message!", 2000, 1)

        repo.clear_unread("dev-b")
        assert repo.get_device_chat_summaries()["dev-b"][2] == 0
    finally:
        repo.close()


def test_upsert_device_merges_offline_duplicate_after_reinstall(tmp_path: Path) -> None:
    from windows.database.models import DeviceGroup, Transfer

    repo = DatabaseRepository(tmp_path / "dedup.db")
    try:
        old_dev = Device(
            id="old-uuid",
            device_name="HONOR LSA-AN00",
            device_type="phone",
            operating_system="android",
            network_address="192.168.1.50",
            port=47890,
            last_seen=1000,
            connection_status="offline",
            trust_status="unknown",
        )
        repo.upsert_device(old_dev, preserve_trust=False)
        conv_old = repo.get_or_create_conversation("old-uuid")
        repo.add_message(
            Message(
                id="m-old",
                conversation_id=conv_old.id,
                device_id="old-uuid",
                direction="incoming",
                message_type="text",
                body="Before reinstall",
                created_at=1000,
            )
        )
        repo.upsert_transfer(
            Transfer(
                transfer_id="tr-old",
                file_name="photo.jpg",
                file_size=1234,
                transferred_bytes=1234,
                progress=100.0,
                speed=0.0,
                eta_seconds=0.0,
                direction="incoming",
                status="completed",
                source_device="old-uuid",
                destination_device="me",
            )
        )
        repo.create_or_update_group(DeviceGroup(id="g1", name="Team", member_ids=["old-uuid"]))

        # Same name on a DIFFERENT IP must NOT be merged
        other_dev = Device(
            id="other-uuid",
            device_name="HONOR LSA-AN00",
            device_type="phone",
            operating_system="android",
            network_address="192.168.1.51",
            port=47890,
            last_seen=1500,
            connection_status="online",
        )
        repo.upsert_device(other_dev, preserve_trust=False)

        # Reinstalled device returns online on same IP with new UUID
        new_dev = Device(
            id="new-uuid",
            device_name="HONOR LSA-AN00",
            device_type="phone",
            operating_system="android",
            network_address="192.168.1.50",
            port=47890,
            last_seen=2000,
            connection_status="online",
        )
        repo.upsert_device(new_dev, preserve_trust=True)

        ids = sorted(d.id for d in repo.list_devices())
        assert ids == ["new-uuid", "other-uuid"]

        msgs = repo.list_messages("new-uuid")
        assert len(msgs) == 1 and msgs[0].body == "Before reinstall"

        tr = repo.get_transfer("tr-old")
        assert tr is not None and tr.source_device == "new-uuid"

        grp = repo.get_group("g1")
        assert grp is not None and grp.member_ids == ["new-uuid"]
    finally:
        repo.close()
