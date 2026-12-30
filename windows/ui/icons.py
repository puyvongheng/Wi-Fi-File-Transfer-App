"""Programmatic vector avatars, device badges, and app logo pixmaps."""

from __future__ import annotations

import hashlib
from pathlib import Path

from PySide6.QtCore import QRectF, Qt
from PySide6.QtGui import QColor, QFont, QLinearGradient, QPainter, QPainterPath, QPen, QPixmap

AVATAR_COLORS = [
    ("#3390EC", "#1C6EC2"),
    ("#7C5CE6", "#5638C2"),
    ("#2FB67C", "#1E8A5C"),
    ("#F28B30", "#D16815"),
    ("#E0537A", "#B93158"),
    ("#20A4B8", "#12788A"),
]


def create_app_logo_pixmap(size: int = 40) -> QPixmap:
    pm = QPixmap(size, size)
    pm.fill(Qt.GlobalColor.transparent)
    p = QPainter(pm)
    p.setRenderHint(QPainter.RenderHint.Antialiasing)

    grad = QLinearGradient(0, 0, size, size)
    grad.setColorAt(0.0, QColor("#38A3F1"))
    grad.setColorAt(1.0, QColor("#1E6CE0"))
    p.setBrush(grad)
    p.setPen(Qt.PenStyle.NoPen)
    p.drawRoundedRect(QRectF(0, 0, size, size), size * 0.28, size * 0.28)

    # Stylized opposing transfer arrows / lightning paper-plane emblem
    p.setPen(QPen(QColor("#FFFFFF"), max(2.0, size * 0.08), Qt.PenStyle.SolidLine, Qt.PenCapStyle.RoundCap, Qt.PenJoinStyle.RoundJoin))
    s = size
    path = QPainterPath()
    path.moveTo(s * 0.22, s * 0.50)
    path.lineTo(s * 0.78, s * 0.26)
    path.lineTo(s * 0.58, s * 0.78)
    path.lineTo(s * 0.45, s * 0.55)
    path.closeSubpath()
    p.setBrush(QColor("#FFFFFF"))
    p.setPen(Qt.PenStyle.NoPen)
    p.drawPath(path)
    p.end()
    return pm


_AVATAR_CACHE: dict[tuple, QPixmap] = {}


def create_device_avatar(
    name: str,
    device_type: str = "desktop",
    size: int = 42,
    online: bool = False,
    avatar_path: Path | None = None,
) -> QPixmap:
    av_mtime = 0
    av_str = ""
    if avatar_path is not None and avatar_path.is_file():
        av_str = str(avatar_path)
        try:
            av_mtime = avatar_path.stat().st_mtime_ns
        except OSError:
            av_mtime = 0
    cache_key = (name, device_type, size, online, av_str, av_mtime)
    cached = _AVATAR_CACHE.get(cache_key)
    if cached is not None:
        return cached

    pm = QPixmap(size, size)
    pm.fill(Qt.GlobalColor.transparent)
    p = QPainter(pm)
    p.setRenderHint(QPainter.RenderHint.Antialiasing)
    p.setRenderHint(QPainter.RenderHint.SmoothPixmapTransform)

    photo_drawn = False
    if avatar_path is not None and avatar_path.is_file():
        src = QPixmap(str(avatar_path))
        if not src.isNull():
            scaled = src.scaled(
                size,
                size,
                Qt.AspectRatioMode.KeepAspectRatioByExpanding,
                Qt.TransformationMode.SmoothTransformation,
            )
            sx = max(0, (scaled.width() - size) // 2)
            sy = max(0, (scaled.height() - size) // 2)
            clip = QPainterPath()
            clip.addEllipse(QRectF(1, 1, size - 2, size - 2))
            p.setClipPath(clip)
            p.drawPixmap(0, 0, scaled, sx, sy, size, size)
            p.setClipping(False)
            photo_drawn = True

    if not photo_drawn:
        digest = hashlib.md5(name.encode("utf-8", errors="ignore")).digest()[0]
        c1, c2 = AVATAR_COLORS[digest % len(AVATAR_COLORS)]
        grad = QLinearGradient(0, 0, size, size)
        grad.setColorAt(0.0, QColor(c1))
        grad.setColorAt(1.0, QColor(c2))
        p.setBrush(grad)
        p.setPen(Qt.PenStyle.NoPen)
        p.drawEllipse(QRectF(1, 1, size - 2, size - 2))

        initials = "".join(w[0].upper() for w in name.replace("-", " ").split()[:2]) or "K"
        font = QFont("Segoe UI", int(size * 0.36), QFont.Weight.Bold)
        p.setFont(font)
        p.setPen(QColor("#FFFFFF"))
        p.drawText(QRectF(0, 0, size, size), Qt.AlignmentFlag.AlignCenter, initials)

    if online:
        dot = max(9, int(size * 0.28))
        x = size - dot - 1
        y = size - dot - 1
        p.setBrush(QColor("#17212B"))
        p.drawEllipse(QRectF(x - 1.5, y - 1.5, dot + 3, dot + 3))
        p.setBrush(QColor("#4DCD5E"))
        p.drawEllipse(QRectF(x, y, dot, dot))

    p.end()
    if len(_AVATAR_CACHE) > 128:
        _AVATAR_CACHE.clear()
    _AVATAR_CACHE[cache_key] = pm
    return pm


def device_type_glyph(device_type: str) -> str:
    return {
        "desktop": "PC",
        "laptop": "LT",
        "phone": "PH",
        "tablet": "TB",
    }.get(device_type, "DV")
