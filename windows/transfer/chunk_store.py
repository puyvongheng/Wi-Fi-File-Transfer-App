"""Shared ring-cached chunk reader for multi-device fan-out and safe duplicate filename resolver."""

from __future__ import annotations

import threading
from collections import OrderedDict
from pathlib import Path


def unique_destination_path(target: Path) -> Path:
    """Return a non-existing path by appending ' (1)', ' (2)', etc. before extension."""
    if not target.exists():
        return target
    parent = target.parent
    name = target.name
    if "." in name and not name.startswith("."):
        stem, ext = name.rsplit(".", 1)
        ext = f".{ext}"
    else:
        stem, ext = name, ""
    counter = 1
    while True:
        candidate = parent / f"{stem} ({counter}){ext}"
        if not candidate.exists():
            return candidate
        counter += 1


class SharedChunkReader:
    """Bounded LRU cache shared across simultaneous recipients of the same multi-device send.

    Prevents reading the same file chunk from disk N times when fanning out to N devices.
    """

    def __init__(self, max_cached_chunks: int = 16) -> None:
        self._max_cached = max(4, max_cached_chunks)
        self._cache: OrderedDict[tuple[str, int, int, int, int], bytes] = OrderedDict()
        self._lock = threading.Lock()
        self.disk_reads = 0
        self.cache_hits = 0

    def read_chunk(self, file_path: Path, offset: int, size: int) -> bytes:
        st = file_path.stat()
        key = (str(file_path), st.st_mtime_ns, st.st_size, offset, size)
        with self._lock:
            cached = self._cache.get(key)
            if cached is not None:
                self._cache.move_to_end(key)
                self.cache_hits += 1
                return cached

        with file_path.open("rb") as f:
            f.seek(offset)
            data = f.read(size)

        with self._lock:
            self._cache[key] = data
            self._cache.move_to_end(key)
            self.disk_reads += 1
            while len(self._cache) > self._max_cached:
                self._cache.popitem(last=False)
        return data

    def clear(self) -> None:
        with self._lock:
            self._cache.clear()
