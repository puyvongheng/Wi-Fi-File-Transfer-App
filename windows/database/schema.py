"""SQLite DDL schema and versioned migrations."""

from __future__ import annotations

import sqlite3

SCHEMA_VERSION = 3

TABLES_SQL = """
CREATE TABLE IF NOT EXISTS schema_meta (
    key TEXT PRIMARY KEY,
    value TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS devices (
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

CREATE TABLE IF NOT EXISTS conversations (
    id TEXT PRIMARY KEY,
    device_id TEXT NOT NULL UNIQUE,
    last_activity INTEGER NOT NULL DEFAULT 0,
    unread_count INTEGER NOT NULL DEFAULT 0,
    FOREIGN KEY (device_id) REFERENCES devices(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS messages (
    id TEXT PRIMARY KEY,
    conversation_id TEXT NOT NULL,
    device_id TEXT NOT NULL,
    direction TEXT NOT NULL,
    message_type TEXT NOT NULL,
    body TEXT NOT NULL DEFAULT '',
    transfer_id TEXT NOT NULL DEFAULT '',
    status TEXT NOT NULL DEFAULT 'delivered',
    created_at INTEGER NOT NULL DEFAULT 0,
    FOREIGN KEY (conversation_id) REFERENCES conversations(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_messages_conv_time
    ON messages(conversation_id, created_at ASC);
CREATE INDEX IF NOT EXISTS idx_messages_device_time
    ON messages(device_id, created_at DESC);

CREATE TABLE IF NOT EXISTS transfers (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    transfer_id TEXT NOT NULL UNIQUE,
    file_name TEXT NOT NULL,
    file_size INTEGER NOT NULL DEFAULT 0,
    transferred_bytes INTEGER NOT NULL DEFAULT 0,
    progress REAL NOT NULL DEFAULT 0.0,
    speed REAL NOT NULL DEFAULT 0.0,
    eta_seconds REAL NOT NULL DEFAULT 0.0,
    direction TEXT NOT NULL,
    status TEXT NOT NULL,
    source_device TEXT NOT NULL DEFAULT '',
    destination_device TEXT NOT NULL DEFAULT '',
    group_id TEXT NOT NULL DEFAULT '',
    is_folder INTEGER NOT NULL DEFAULT 0,
    item_count INTEGER NOT NULL DEFAULT 1,
    local_root_path TEXT NOT NULL DEFAULT '',
    error_message TEXT NOT NULL DEFAULT '',
    created_at INTEGER NOT NULL DEFAULT 0,
    completed_at INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_transfers_status ON transfers(status);
CREATE INDEX IF NOT EXISTS idx_transfers_group ON transfers(group_id);
CREATE INDEX IF NOT EXISTS idx_transfers_created ON transfers(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_transfers_src_time ON transfers(source_device, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_transfers_dst_time ON transfers(destination_device, created_at DESC);

CREATE TABLE IF NOT EXISTS transfer_items (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    transfer_id TEXT NOT NULL,
    item_index INTEGER NOT NULL,
    relative_path TEXT NOT NULL,
    file_size INTEGER NOT NULL DEFAULT 0,
    transferred_bytes INTEGER NOT NULL DEFAULT 0,
    checksum TEXT NOT NULL DEFAULT '',
    status TEXT NOT NULL DEFAULT 'pending',
    local_path TEXT NOT NULL DEFAULT '',
    mtime_ms INTEGER NOT NULL DEFAULT 0,
    mime_type TEXT NOT NULL DEFAULT 'application/octet-stream',
    UNIQUE(transfer_id, item_index),
    FOREIGN KEY (transfer_id) REFERENCES transfers(transfer_id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_transfer_items_tid ON transfer_items(transfer_id);

CREATE TABLE IF NOT EXISTS device_groups (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    member_ids_json TEXT NOT NULL DEFAULT '[]',
    created_at INTEGER NOT NULL DEFAULT 0,
    updated_at INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS group_messages (
    id TEXT PRIMARY KEY,
    group_id TEXT NOT NULL,
    body TEXT NOT NULL DEFAULT '',
    sent_count INTEGER NOT NULL DEFAULT 0,
    created_at INTEGER NOT NULL DEFAULT 0,
    FOREIGN KEY (group_id) REFERENCES device_groups(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_group_messages_gid_time
    ON group_messages(group_id, created_at ASC);
"""


def apply_migrations(conn: sqlite3.Connection) -> None:
    """Create tables and stamp schema version idempotently."""
    conn.execute("PRAGMA journal_mode=WAL;")
    conn.execute("PRAGMA synchronous=NORMAL;")
    conn.execute("PRAGMA temp_store=MEMORY;")
    conn.execute("PRAGMA cache_size=-16000;")
    try:
        conn.execute("PRAGMA mmap_size=67108864;")
    except sqlite3.DatabaseError:
        pass
    conn.execute("PRAGMA foreign_keys=ON;")
    conn.executescript(TABLES_SQL)
    cols = {r[1] for r in conn.execute("PRAGMA table_info(messages)").fetchall()}
    if "status" not in cols:
        conn.execute(
            "ALTER TABLE messages ADD COLUMN status TEXT NOT NULL DEFAULT 'delivered'"
        )
    conn.execute(
        "INSERT OR REPLACE INTO schema_meta(key, value) VALUES ('schema_version', ?)",
        (str(SCHEMA_VERSION),),
    )
    conn.commit()
