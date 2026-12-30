"""Tests for persistent DeviceGroups CRUD, schema v2 migration, file fan-out, and group text broadcasts."""

from __future__ import annotations

import asyncio
import os
import sqlite3
from pathlib import Path

import pytest

from tests.transfer.test_single_and_multi_file import PeerFixture
from windows.database.models import DeviceGroup
from windows.database.repository import DatabaseRepository
from windows.transfer.scanner import compute_file_sha256


def test_schema_v2_upgrades_v1_database_without_data_loss(tmp_path: Path) -> None:
    db_path = tmp_path / "legacy_v1.db"
    conn = sqlite3.connect(str(db_path))
    conn.executescript(
        """
        CREATE TABLE devices (
            id TEXT PRIMARY KEY,
            device_name TEXT NOT NULL,
            device_type TEXT NOT NULL DEFAULT 'unknown',
            operating_system TEXT NOT NULL DEFAULT 'unknown',
            os_version TEXT NOT NULL DEFAULT '',
            network_address TEXT NOT NULL DEFAULT '',
            port INTEGER NOT NULL DEFAULT 47890,
            quic_port INTEGER NOT NULL DEFAULT 0,
            public_identity TEXT NOT NULL DEFAULT '',
            last_seen INTEGER NOT NULL DEFAULT 0,
            connection_status TEXT NOT NULL DEFAULT 'offline',
            trust_status TEXT NOT NULL DEFAULT 'unknown',
            storage_free_bytes INTEGER NOT NULL DEFAULT 0,
            storage_total_bytes INTEGER NOT NULL DEFAULT 0,
            capabilities TEXT NOT NULL DEFAULT '',
            active_transfer_status TEXT NOT NULL DEFAULT '',
            discovery_source TEXT NOT NULL DEFAULT ''
        );
        INSERT INTO devices (id, device_name, trust_status) VALUES ('keep-me', 'MyPhone', 'trusted');
        """
    )
    conn.commit()
    conn.close()

    repo = DatabaseRepository(db_path)
    try:
        dev = repo.get_device("keep-me")
        assert dev is not None
        assert dev.device_name == "MyPhone"
        assert dev.trust_status == "trusted"

        grp = DeviceGroup(id="grp-001", name="My Phones", member_ids=["keep-me", "other"])
        repo.create_or_update_group(grp)
        loaded = repo.get_group("grp-001")
        assert loaded is not None
        assert loaded.name == "My Phones"
        assert loaded.member_ids == ["keep-me", "other"]

        repo.delete_group("grp-001")
        assert repo.get_group("grp-001") is None
    finally:
        repo.close()


@pytest.mark.asyncio
async def test_saved_group_sends_file_and_text_to_online_members(tmp_path: Path) -> None:
    sender = PeerFixture(tmp_path / "sender", "grp-snd", "MainPC")
    p1 = PeerFixture(tmp_path / "p1", "grp-p1", "Phone-A")
    p2 = PeerFixture(tmp_path / "p2", "grp-p2", "Phone-B")
    await asyncio.gather(sender.start(), p1.start(), p2.start())
    try:
        grp = DeviceGroup(id="saved-group-1", name="Office Team", member_ids=["grp-p1", "grp-p2", "offline-p3"])
        sender.repo.create_or_update_group(grp)

        src = tmp_path / "deck.bin"
        src.write_bytes(os.urandom(2 * 1024 * 1024))
        expected_sha = compute_file_sha256(src)

        results = await sender.manager.send_to_multiple(
            [p1.as_device(), p2.as_device()],
            [src],
            group_id=grp.id,
        )
        assert len(results) == 2
        assert all(r.status == "completed" and r.group_id == grp.id for r in results)
        assert compute_file_sha256(p1.dl_dir / "deck.bin") == expected_sha
        assert compute_file_sha256(p2.dl_dir / "deck.bin") == expected_sha

        g_trs = sender.repo.list_transfers_by_group(grp.id)
        assert len(g_trs) == 2

        gmsg = await sender.manager.send_text_to_multiple(
            [p1.as_device(), p2.as_device()],
            "Sent new deck to everyone!",
            group_id=grp.id,
        )
        assert gmsg.sent_count == 2
        await asyncio.sleep(0.15)

        # Receivers automatically have the shared group, incoming group message, and group transfer
        p1_grp = p1.repo.get_group(grp.id)
        p2_grp = p2.repo.get_group(grp.id)
        assert p1_grp is not None and p1_grp.name == "Office Team"
        assert "grp-snd" in p1_grp.member_ids and "grp-p2" in p1_grp.member_ids
        assert p2_grp is not None and p2_grp.name == "Office Team"
        assert "grp-snd" in p2_grp.member_ids and "grp-p1" in p2_grp.member_ids

        assert any(m.sent_count == -1 and "Sent new deck to everyone!" in m.body for m in p1.repo.list_group_messages(grp.id))
        assert any(m.sent_count == -1 and "Sent new deck to everyone!" in m.body for m in p2.repo.list_group_messages(grp.id))
        assert len(p1.repo.list_transfers_by_group(grp.id)) == 1
        assert len(p2.repo.list_transfers_by_group(grp.id)) == 1
        assert len(sender.repo.list_group_messages(grp.id)) == 1

        # Explicit GROUP_SYNC upsert (even before any message/file) and delete
        new_grp = DeviceGroup(id="synced-only-grp", name="Design Crew", member_ids=["grp-p1", "grp-p2"])
        synced = await sender.manager.sync_group_to_peers([p1.as_device(), p2.as_device()], new_grp, action="upsert")
        assert synced == 2
        await asyncio.sleep(0.1)
        assert p1.repo.get_group(new_grp.id) is not None
        assert p1.repo.get_group(new_grp.id).name == "Design Crew"  # type: ignore[union-attr]
        assert p2.repo.get_group(new_grp.id) is not None

        deleted = await sender.manager.sync_group_to_peers([p1.as_device(), p2.as_device()], new_grp, action="delete")
        assert deleted == 2
        await asyncio.sleep(0.1)
        assert p1.repo.get_group(new_grp.id) is None
        assert p2.repo.get_group(new_grp.id) is None
    finally:
        await asyncio.gather(sender.stop(), p1.stop(), p2.stop())


def test_right_click_crud_rename_edit_and_delete(tmp_path: Path) -> None:
    from windows.database.models import Conversation, Device, GroupMessage, Message, Transfer

    repo = DatabaseRepository(tmp_path / "crud.db")
    try:
        d1 = Device(id="dev-1", device_name="Old Phone", operating_system="android")
        d2 = Device(id="dev-2", device_name="Tablet", operating_system="android")
        repo.upsert_device(d1)
        repo.upsert_device(d2)
        grp = DeviceGroup(id="g-crud", name="Team", member_ids=["dev-1", "dev-2"])
        repo.create_or_update_group(grp)

        # Rename device
        repo.rename_device("dev-1", "My HONOR")
        assert repo.get_device("dev-1").device_name == "My HONOR"  # type: ignore[union-attr]

        # Edit & delete 1-to-1 message
        conv = repo.get_or_create_conversation("dev-1")
        repo.add_message(Message(id="m1", conversation_id=conv.id, device_id="dev-1", direction="outgoing", message_type="text", body="hi"))
        repo.update_message_body("m1", "hello edited")
        assert repo.list_messages("dev-1")[0].body == "hello edited"
        repo.delete_message("m1")
        assert repo.list_messages("dev-1") == []

        # Edit & delete group message
        repo.add_group_message(GroupMessage(id="gm1", group_id="g-crud", body="old", sent_count=2))
        repo.update_group_message_body("gm1", "new group msg")
        assert repo.list_group_messages("g-crud")[0].body == "new group msg"
        repo.delete_group_message("gm1")
        assert repo.list_group_messages("g-crud") == []

        # Delete transfer removes transfer + linked chat message
        repo.upsert_transfer(Transfer(transfer_id="tr-del", file_name="x.bin", file_size=10, direction="outgoing", status="completed", source_device="me", destination_device="dev-1"))
        repo.add_message(Message(id="trmsg:tr-del", conversation_id=conv.id, device_id="dev-1", direction="outgoing", message_type="transfer", body="x.bin", transfer_id="tr-del"))
        repo.delete_transfer("tr-del")
        assert repo.get_transfer("tr-del") is None
        assert repo.list_messages("dev-1") == []

        # Delete device cleans it out of saved groups too
        repo.delete_devices(["dev-1"])
        assert repo.get_device("dev-1") is None
        assert repo.get_group("g-crud").member_ids == ["dev-2"]  # type: ignore[union-attr]
    finally:
        repo.close()
