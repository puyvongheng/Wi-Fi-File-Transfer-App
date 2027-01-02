"""Programmatic vector avatars, device badges, and app logo pixmaps."""

from __future__ import annotations

import hashlib
from pathlib import Path

from PySide6.QtCore import QPointF, QRectF, QSize, Qt
from PySide6.QtGui import (
    QColor,
    QFont,
    QIcon,
    QLinearGradient,
    QPainter,
    QPainterPath,
    QPen,
    QPixmap,
    QPolygonF,
)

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


_UI_ICON_CACHE: dict[tuple[str, str, int], QIcon] = {}


def create_ui_icon(name: str, color: str = "#E2E8F0", size: int = 20) -> QIcon:
    """Render a crisp, HiDPI vector QIcon for buttons and navigation items."""
    key = (name, color, size)
    cached = _UI_ICON_CACHE.get(key)
    if cached is not None:
        return cached

    scale = 2
    px = size * scale
    pm = QPixmap(px, px)
    pm.fill(Qt.GlobalColor.transparent)
    p = QPainter(pm)
    p.setRenderHint(QPainter.RenderHint.Antialiasing, True)

    fg = QColor(color)
    stroke_w = max(2.2, px * 0.088)
    pen = QPen(fg, stroke_w, Qt.PenStyle.SolidLine, Qt.PenCapStyle.RoundCap, Qt.PenJoinStyle.RoundJoin)
    p.setPen(pen)
    p.setBrush(Qt.BrushStyle.NoBrush)

    s = float(px)
    if name == "attach":
        # Paperclip (ដង្កៀប)
        path = QPainterPath()
        path.moveTo(s * 0.62, s * 0.28)
        path.lineTo(s * 0.34, s * 0.56)
        path.quadTo(s * 0.21, s * 0.69, s * 0.34, s * 0.81)
        path.quadTo(s * 0.46, s * 0.92, s * 0.59, s * 0.79)
        path.lineTo(s * 0.80, s * 0.57)
        path.quadTo(s * 0.91, s * 0.46, s * 0.80, s * 0.34)
        path.quadTo(s * 0.68, s * 0.22, s * 0.55, s * 0.34)
        path.lineTo(s * 0.31, s * 0.58)
        path.quadTo(s * 0.23, s * 0.66, s * 0.31, s * 0.74)
        p.drawPath(path)
    elif name == "paste":
        # Clipboard
        p.drawRoundedRect(QRectF(s * 0.24, s * 0.24, s * 0.52, s * 0.62), s * 0.08, s * 0.08)
        p.setBrush(fg)
        p.setPen(Qt.PenStyle.NoPen)
        p.drawRoundedRect(QRectF(s * 0.36, s * 0.14, s * 0.28, s * 0.16), s * 0.05, s * 0.05)
        p.setPen(pen)
        p.setBrush(Qt.BrushStyle.NoBrush)
        p.drawLine(QPointF(s * 0.36, s * 0.48), QPointF(s * 0.64, s * 0.48))
        p.drawLine(QPointF(s * 0.36, s * 0.64), QPointF(s * 0.58, s * 0.64))
    elif name == "mic":
        # Microphone
        p.drawRoundedRect(QRectF(s * 0.37, s * 0.16, s * 0.26, s * 0.42), s * 0.13, s * 0.13)
        arc_path = QPainterPath()
        arc_path.moveTo(s * 0.25, s * 0.46)
        arc_path.arcTo(QRectF(s * 0.25, s * 0.26, s * 0.50, s * 0.44), 180, 180)
        p.drawPath(arc_path)
        p.drawLine(QPointF(s * 0.50, s * 0.70), QPointF(s * 0.50, s * 0.86))
        p.drawLine(QPointF(s * 0.36, s * 0.86), QPointF(s * 0.64, s * 0.86))
    elif name == "stop":
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(fg)
        p.drawRoundedRect(QRectF(s * 0.27, s * 0.27, s * 0.46, s * 0.46), s * 0.10, s * 0.10)
    elif name == "send":
        # Filled paper plane
        plane = QPolygonF([
            QPointF(s * 0.16, s * 0.48),
            QPointF(s * 0.86, s * 0.18),
            QPointF(s * 0.66, s * 0.84),
            QPointF(s * 0.48, s * 0.58),
            QPointF(s * 0.76, s * 0.28),
            QPointF(s * 0.42, s * 0.54),
        ])
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(fg)
        p.drawPolygon(plane)
    elif name == "history":
        # Clock / Transfer History
        p.drawEllipse(QRectF(s * 0.18, s * 0.18, s * 0.64, s * 0.64))
        p.drawLine(QPointF(s * 0.50, s * 0.32), QPointF(s * 0.50, s * 0.52))
        p.drawLine(QPointF(s * 0.50, s * 0.52), QPointF(s * 0.66, s * 0.60))
    elif name == "notifications":
        # Bell
        bell = QPainterPath()
        bell.moveTo(s * 0.26, s * 0.68)
        bell.lineTo(s * 0.26, s * 0.46)
        bell.quadTo(s * 0.26, s * 0.20, s * 0.50, s * 0.20)
        bell.quadTo(s * 0.74, s * 0.20, s * 0.74, s * 0.46)
        bell.lineTo(s * 0.74, s * 0.68)
        bell.lineTo(s * 0.82, s * 0.74)
        bell.lineTo(s * 0.18, s * 0.74)
        bell.closeSubpath()
        p.drawPath(bell)
        p.drawArc(QRectF(s * 0.41, s * 0.71, s * 0.18, s * 0.16), 180 * 16, 180 * 16)
    elif name == "settings":
        # Gear
        import math

        cx, cy = s * 0.5, s * 0.5
        outer_r, inner_r = s * 0.36, s * 0.25
        gear = QPainterPath()
        steps = 16
        for i in range(steps):
            ang = (2 * math.pi * i) / steps - math.pi / 2
            r = outer_r if i % 2 == 0 else inner_r
            x = cx + math.cos(ang) * r
            y = cy + math.sin(ang) * r
            if i == 0:
                gear.moveTo(x, y)
            else:
                gear.lineTo(x, y)
        gear.closeSubpath()
        p.drawPath(gear)
        p.drawEllipse(QRectF(cx - s * 0.11, cy - s * 0.11, s * 0.22, s * 0.22))
    elif name == "devices":
        # Phone + Laptop outline
        p.drawRoundedRect(QRectF(s * 0.16, s * 0.26, s * 0.48, s * 0.38), s * 0.06, s * 0.06)
        p.drawLine(QPointF(s * 0.10, s * 0.70), QPointF(s * 0.58, s * 0.70))
        p.drawRoundedRect(QRectF(s * 0.62, s * 0.38, s * 0.24, s * 0.40), s * 0.05, s * 0.05)
    elif name == "multi_send":
        # Share / broadcast nodes
        p.drawLine(QPointF(s * 0.30, s * 0.50), QPointF(s * 0.68, s * 0.28))
        p.drawLine(QPointF(s * 0.30, s * 0.50), QPointF(s * 0.68, s * 0.72))
        p.setBrush(fg)
        for nx, ny in ((0.28, 0.50), (0.70, 0.26), (0.70, 0.74)):
            p.drawEllipse(QRectF(s * nx - s * 0.09, s * ny - s * 0.09, s * 0.18, s * 0.18))
    elif name == "add_ip":
        # Globe + small plus
        p.drawEllipse(QRectF(s * 0.18, s * 0.18, s * 0.64, s * 0.64))
        p.drawLine(QPointF(s * 0.18, s * 0.50), QPointF(s * 0.82, s * 0.50))
        p.drawEllipse(QRectF(s * 0.34, s * 0.18, s * 0.32, s * 0.64))
    elif name == "refresh":
        # Circular arrow
        arc = QPainterPath()
        arc.arcMoveTo(QRectF(s * 0.20, s * 0.20, s * 0.60, s * 0.60), 40)
        arc.arcTo(QRectF(s * 0.20, s * 0.20, s * 0.60, s * 0.60), 40, 290)
        p.drawPath(arc)
        head = QPainterPath()
        head.moveTo(s * 0.63, s * 0.18)
        head.lineTo(s * 0.80, s * 0.30)
        head.lineTo(s * 0.62, s * 0.38)
        p.drawPath(head)
    elif name == "back":
        p.drawLine(QPointF(s * 0.76, s * 0.50), QPointF(s * 0.24, s * 0.50))
        p.drawLine(QPointF(s * 0.46, s * 0.26), QPointF(s * 0.22, s * 0.50))
        p.drawLine(QPointF(s * 0.46, s * 0.74), QPointF(s * 0.22, s * 0.50))
    elif name == "down":
        p.drawLine(QPointF(s * 0.50, s * 0.22), QPointF(s * 0.50, s * 0.74))
        p.drawLine(QPointF(s * 0.26, s * 0.52), QPointF(s * 0.50, s * 0.76))
        p.drawLine(QPointF(s * 0.74, s * 0.52), QPointF(s * 0.50, s * 0.76))
    elif name == "more":
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(fg)
        for ny in (0.24, 0.50, 0.76):
            p.drawEllipse(QRectF(s * 0.50 - s * 0.08, s * ny - s * 0.08, s * 0.16, s * 0.16))
    elif name == "phone":
        p.drawRoundedRect(QRectF(s * 0.28, s * 0.14, s * 0.44, s * 0.72), s * 0.09, s * 0.09)
        p.drawLine(QPointF(s * 0.44, s * 0.74), QPointF(s * 0.56, s * 0.74))
    elif name == "desktop":
        p.drawRoundedRect(QRectF(s * 0.14, s * 0.18, s * 0.72, s * 0.48), s * 0.07, s * 0.07)
        p.drawLine(QPointF(s * 0.50, s * 0.66), QPointF(s * 0.50, s * 0.80))
        p.drawLine(QPointF(s * 0.34, s * 0.80), QPointF(s * 0.66, s * 0.80))

    p.end()
    pm.setDevicePixelRatio(float(scale))
    icon = QIcon(pm)
    if len(_UI_ICON_CACHE) > 256:
        _UI_ICON_CACHE.clear()
    _UI_ICON_CACHE[key] = icon
    return icon
