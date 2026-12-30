"""Scans single files, multi-file selections, and nested folders preserving relative structure."""

from __future__ import annotations

import hashlib
import mimetypes
import os
from dataclasses import dataclass
from pathlib import Path

from windows.network.security import sanitize_relative_path


@dataclass(frozen=True)
class LocalTransferSource:
    index: int
    absolute_path: Path
    relative_path: str  # POSIX '/' normalized, validated
    size: int
    mtime_ms: int
    mime_type: str

    def to_offer_item(self) -> dict:
        return {
            "index": self.index,
            "relative_path": self.relative_path,
            "size": self.size,
            "mtime_ms": self.mtime_ms,
            "mime_type": self.mime_type,
        }


@dataclass(frozen=True)
class ScanResult:
    items: list[LocalTransferSource]
    total_size: int
    is_folder: bool
    folder_name: str
    display_name: str


def guess_mime_type(path: Path) -> str:
    mime, _ = mimetypes.guess_type(str(path))
    return mime or "application/octet-stream"


def scan_paths(paths: list[str | Path]) -> ScanResult:
    """Scan one or more files/folders into validated transfer items without zipping."""
    items: list[LocalTransferSource] = []
    total_size = 0
    resolved_inputs = [Path(p).resolve() for p in paths]
    if not resolved_inputs:
        raise ValueError("No files or folders selected.")

    is_single_folder = len(resolved_inputs) == 1 and resolved_inputs[0].is_dir()
    folder_name = resolved_inputs[0].name if is_single_folder else ""

    idx = 0
    for inp in resolved_inputs:
        if inp.is_file():
            st = inp.stat()
            rel = sanitize_relative_path(inp.name)
            items.append(
                LocalTransferSource(
                    index=idx,
                    absolute_path=inp,
                    relative_path=rel,
                    size=int(st.st_size),
                    mtime_ms=int(st.st_mtime * 1000),
                    mime_type=guess_mime_type(inp),
                )
            )
            total_size += int(st.st_size)
            idx += 1
        elif inp.is_dir():
            base_name = inp.name
            for root, dirs, files in os.walk(inp):
                dirs.sort()
                files.sort()
                root_path = Path(root)
                for fname in files:
                    fpath = root_path / fname
                    if not fpath.is_file():
                        continue
                    rel_inside = fpath.relative_to(inp).as_posix()
                    full_rel = sanitize_relative_path(f"{base_name}/{rel_inside}")
                    st = fpath.stat()
                    items.append(
                        LocalTransferSource(
                            index=idx,
                            absolute_path=fpath,
                            relative_path=full_rel,
                            size=int(st.st_size),
                            mtime_ms=int(st.st_mtime * 1000),
                            mime_type=guess_mime_type(fpath),
                        )
                    )
                    total_size += int(st.st_size)
                    idx += 1

    if not items:
        raise ValueError("Selected folder(s) contain no transferable files.")

    if is_single_folder:
        display_name = f"{folder_name} ({len(items)} files)"
    elif len(items) == 1:
        display_name = items[0].relative_path
    else:
        display_name = f"{len(items)} files"

    return ScanResult(
        items=items,
        total_size=total_size,
        is_folder=is_single_folder,
        folder_name=folder_name,
        display_name=display_name,
    )


def compute_file_sha256(path: Path, max_bytes: int | None = None, chunk_size: int = 1024 * 1024) -> str:
    """Stream SHA-256 of a file (or its first max_bytes prefix) using bounded memory."""
    h = hashlib.sha256()
    remaining = max_bytes
    with path.open("rb") as f:
        while True:
            if remaining is not None:
                if remaining <= 0:
                    break
                to_read = min(chunk_size, remaining)
            else:
                to_read = chunk_size
            data = f.read(to_read)
            if not data:
                break
            h.update(data)
            if remaining is not None:
                remaining -= len(data)
    return h.hexdigest().lower()
