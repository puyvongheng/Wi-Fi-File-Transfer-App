"""Local storage and validation for self & peer profile avatars (256x256 JPEG, <= 128 KiB)."""

from __future__ import annotations

import base64
import logging
import re
from pathlib import Path

logger = logging.getLogger("koyshare.avatars")

MAX_AVATAR_BYTES = 128 * 1024  # 128 KiB max on the wire
MAX_COVER_BYTES = 256 * 1024  # 256 KiB max on the wire
AVATAR_SIZE_PX = 256
COVER_SIZE_PX = (960, 540)
JPEG_MAGIC = b"\xff\xd8\xff"
PNG_MAGIC = b"\x89PNG"
PROFILE_BACKUP_FILENAME = "koy_profile_backup_v1.json"


def _safe_id(device_id: str) -> str:
    return re.sub(r"[^a-zA-Z0-9_-]", "_", device_id)[:64] or "peer"


class AvatarStore:
    """Stores resized JPEG profile avatars, cover banners, bios, and portable profile backups."""

    def __init__(self, avatars_dir: Path) -> None:
        self.avatars_dir = Path(avatars_dir)
        self.avatars_dir.mkdir(parents=True, exist_ok=True)
        self.self_path = self.avatars_dir / "self.jpg"
        self.self_cover_path = self.avatars_dir / "self_cover.jpg"

    def get_self_avatar_path(self) -> Path | None:
        return self.self_path if self.self_path.is_file() else None

    def get_self_cover_path(self) -> Path | None:
        return self.self_cover_path if self.self_cover_path.is_file() else None

    def get_self_avatar_b64(self) -> str:
        if not self.self_path.is_file():
            return ""
        try:
            raw = self.self_path.read_bytes()
            if 0 < len(raw) <= MAX_AVATAR_BYTES:
                return base64.b64encode(raw).decode("ascii")
        except OSError:
            pass
        return ""

    def get_self_cover_b64(self) -> str:
        if not self.self_cover_path.is_file():
            return ""
        try:
            raw = self.self_cover_path.read_bytes()
            if 0 < len(raw) <= MAX_COVER_BYTES:
                return base64.b64encode(raw).decode("ascii")
        except OSError:
            pass
        return ""

    def save_self_avatar_from_file(self, src_path: Path) -> bytes:
        from io import BytesIO
        from PIL import Image, ImageOps

        with Image.open(src_path) as img:
            img = ImageOps.exif_transpose(img).convert("RGB")
            w, h = img.size
            side = min(w, h)
            left = (w - side) // 2
            top = (h - side) // 2
            cropped = img.crop((left, top, left + side, top + side))
            resized = cropped.resize((AVATAR_SIZE_PX, AVATAR_SIZE_PX), Image.Resampling.LANCZOS)

            quality = 82
            raw = b""
            while quality >= 40:
                buf = BytesIO()
                resized.save(buf, format="JPEG", quality=quality, optimize=True)
                raw = buf.getvalue()
                if len(raw) <= MAX_AVATAR_BYTES:
                    break
                quality -= 10
            if not raw or len(raw) > MAX_AVATAR_BYTES:
                raise ValueError("Avatar image could not be compressed under 128 KiB")

        tmp = self.self_path.with_suffix(".tmp")
        tmp.write_bytes(raw)
        tmp.replace(self.self_path)
        return raw

    def save_self_cover_from_file(self, src_path: Path) -> bytes:
        from io import BytesIO
        from PIL import Image, ImageOps

        with Image.open(src_path) as img:
            img = ImageOps.exif_transpose(img).convert("RGB")
            w, h = img.size
            target_ratio = COVER_SIZE_PX[0] / COVER_SIZE_PX[1]
            src_ratio = w / max(1, h)
            if src_ratio > target_ratio:
                crop_w = int(h * target_ratio)
                crop_h = h
            else:
                crop_w = w
                crop_h = int(w / target_ratio)
            left = max(0, (w - crop_w) // 2)
            top = max(0, (h - crop_h) // 2)
            cropped = img.crop((left, top, left + crop_w, top + crop_h))
            resized = cropped.resize(COVER_SIZE_PX, Image.Resampling.LANCZOS)

            quality = 80
            raw = b""
            while quality >= 35:
                buf = BytesIO()
                resized.save(buf, format="JPEG", quality=quality, optimize=True)
                raw = buf.getvalue()
                if len(raw) <= MAX_COVER_BYTES:
                    break
                quality -= 10
            if not raw or len(raw) > MAX_COVER_BYTES:
                raise ValueError("Cover image could not be compressed under 256 KiB")

        tmp = self.self_cover_path.with_suffix(".tmp")
        tmp.write_bytes(raw)
        tmp.replace(self.self_cover_path)
        return raw

    def clear_self_avatar(self) -> None:
        self.self_path.unlink(missing_ok=True)

    def clear_self_cover(self) -> None:
        self.self_cover_path.unlink(missing_ok=True)

    def get_peer_avatar_path(self, device_id: str) -> Path | None:
        p = self.avatars_dir / f"{_safe_id(device_id)}.jpg"
        return p if p.is_file() else None

    def get_peer_cover_path(self, device_id: str) -> Path | None:
        p = self.avatars_dir / f"{_safe_id(device_id)}_cover.jpg"
        return p if p.is_file() else None

    def get_peer_bio(self, device_id: str) -> str:
        p = self.avatars_dir / f"{_safe_id(device_id)}.bio"
        try:
            return p.read_text(encoding="utf-8").strip() if p.is_file() else ""
        except OSError:
            return ""

    def save_peer_bio(self, device_id: str, bio: str) -> bool:
        p = self.avatars_dir / f"{_safe_id(device_id)}.bio"
        clean = (bio or "").strip()[:160]
        if not clean:
            if p.exists():
                p.unlink(missing_ok=True)
                return True
            return False
        try:
            prev = p.read_text(encoding="utf-8") if p.is_file() else ""
            if prev != clean:
                p.write_text(clean, encoding="utf-8")
                return True
        except OSError:
            pass
        return False

    def _save_b64_image(self, target: Path, b64_str: str, max_bytes: int, label: str) -> bool:
        clean = (b64_str or "").strip()
        if not clean:
            if target.exists():
                target.unlink(missing_ok=True)
                return True
            return False
        try:
            raw = base64.b64decode(clean, validate=True)
        except Exception:
            logger.warning("Invalid base64 %s", label)
            return False
        if not raw or len(raw) > max_bytes:
            logger.warning("Rejected oversized/empty %s (%d bytes)", label, len(raw))
            return False
        if not (raw.startswith(JPEG_MAGIC) or raw.startswith(PNG_MAGIC)):
            logger.warning("Rejected %s with invalid image header", label)
            return False
        tmp = target.with_suffix(".tmp")
        tmp.write_bytes(raw)
        tmp.replace(target)
        return True

    def save_peer_avatar_b64(self, device_id: str, avatar_b64: str) -> bool:
        return self._save_b64_image(
            self.avatars_dir / f"{_safe_id(device_id)}.jpg",
            avatar_b64,
            MAX_AVATAR_BYTES,
            f"avatar from {device_id}",
        )

    def save_peer_cover_b64(self, device_id: str, cover_b64: str) -> bool:
        return self._save_b64_image(
            self.avatars_dir / f"{_safe_id(device_id)}_cover.jpg",
            cover_b64,
            MAX_COVER_BYTES,
            f"cover from {device_id}",
        )

    def backup_self_profile(self, backup_dir: Path, nickname: str, bio: str) -> None:
        """Mirror profile (nickname, bio, avatar, cover) to Downloads/KOY SHARE/Profile so reinstalls keep it."""
        import json
        import time

        try:
            target_dir = Path(backup_dir) / "Profile"
            target_dir.mkdir(parents=True, exist_ok=True)
            payload = {
                "v": 1,
                "device_name": (nickname or "").strip()[:48],
                "bio": (bio or "").strip()[:160],
                "avatar_b64": self.get_self_avatar_b64(),
                "cover_b64": self.get_self_cover_b64(),
                "updated_at_ms": int(time.time() * 1000),
            }
            out = target_dir / PROFILE_BACKUP_FILENAME
            tmp = out.with_suffix(".tmp")
            tmp.write_text(json.dumps(payload, ensure_ascii=False), encoding="utf-8")
            tmp.replace(out)
        except Exception as exc:
            logger.debug("Profile backup skipped: %s", exc)

    def restore_self_profile_if_missing(self, backup_dir: Path, config) -> bool:
        """Restore nickname, bio, avatar, and cover from portable backup if local profile is empty."""
        import json

        if self.self_path.is_file() or self.self_cover_path.is_file() or (getattr(config, "user_bio", "") or "").strip():
            return False
        backup_file = Path(backup_dir) / "Profile" / PROFILE_BACKUP_FILENAME
        if not backup_file.is_file():
            return False
        try:
            obj = json.loads(backup_file.read_text(encoding="utf-8"))
            restored = False
            name = str(obj.get("device_name") or "").strip()
            bio = str(obj.get("bio") or "").strip()
            av = str(obj.get("avatar_b64") or "").strip()
            cv = str(obj.get("cover_b64") or "").strip()
            if name:
                config.device_name = name[:48]
                restored = True
            if bio:
                config.user_bio = bio[:160]
                restored = True
            if av and self._save_b64_image(self.self_path, av, MAX_AVATAR_BYTES, "backup avatar"):
                restored = True
            if cv and self._save_b64_image(self.self_cover_path, cv, MAX_COVER_BYTES, "backup cover"):
                restored = True
            if restored:
                config.save()
            return restored
        except Exception:
            return False
