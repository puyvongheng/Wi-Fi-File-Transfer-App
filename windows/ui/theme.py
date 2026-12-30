"""Telegram Desktop inspired Dark, Light, and System QSS theme palettes."""

from __future__ import annotations

from dataclasses import dataclass

from PySide6.QtGui import QGuiApplication


@dataclass(frozen=True)
class ThemePalette:
    name: str
    window_bg: str
    sidebar_bg: str
    chat_bg: str
    panel_bg: str
    surface_alt: str
    hover_bg: str
    selected_bg: str
    border: str
    text_primary: str
    text_secondary: str
    text_muted: str
    accent: str
    accent_hover: str
    accent_soft: str
    bubble_out: str
    bubble_in: str
    online: str
    warning: str
    danger: str
    input_bg: str


DARK_PALETTE = ThemePalette(
    name="dark",
    window_bg="#0A0F1A",
    sidebar_bg="#101827",
    chat_bg="#0A0F1A",
    panel_bg="#101827",
    surface_alt="#162236",
    hover_bg="#1D2B44",
    selected_bg="#1E3554",
    border="#23324D",
    text_primary="#F1F5F9",
    text_secondary="#94A8C4",
    text_muted="#6E829E",
    accent="#38BDF8",
    accent_hover="#60A5FA",
    accent_soft="#17324F",
    bubble_out="#2563EB",
    bubble_in="#162236",
    online="#34D399",
    warning="#F59E0B",
    danger="#FB7185",
    input_bg="#131D30",
)

LIGHT_PALETTE = ThemePalette(
    name="light",
    window_bg="#F2F4F7",
    sidebar_bg="#FFFFFF",
    chat_bg="#E8EFF5",
    panel_bg="#FFFFFF",
    surface_alt="#F4F6F9",
    hover_bg="#F1F4F8",
    selected_bg="#40A7E3",
    border="#E2E8F0",
    text_primary="#111827",
    text_secondary="#4B5563",
    text_muted="#6B7280",
    accent="#2481CC",
    accent_hover="#1D6FB0",
    accent_soft="#DCEEFB",
    bubble_out="#EFFDDE",
    bubble_in="#FFFFFF",
    online="#22C55E",
    warning="#D97706",
    danger="#DC2626",
    input_bg="#F3F5F7",
)


def resolve_palette(mode: str) -> ThemePalette:
    if mode == "light":
        return LIGHT_PALETTE
    if mode == "system":
        hints = QGuiApplication.styleHints()
        try:
            from PySide6.QtCore import Qt

            if hints.colorScheme() == Qt.ColorScheme.Light:
                return LIGHT_PALETTE
        except Exception:
            pass
    return DARK_PALETTE


def build_stylesheet(p: ThemePalette) -> str:
    return f"""
    QWidget {{
        font-family: "Segoe UI", "Inter", system-ui, sans-serif;
        font-size: 13px;
        color: {p.text_primary};
    }}
    QMainWindow, QDialog {{
        background-color: {p.window_bg};
    }}
    #Sidebar {{
        background-color: {p.sidebar_bg};
        border-right: 1px solid {p.border};
    }}
    #ChatPane {{
        background-color: {p.chat_bg};
    }}
    #InfoPanel {{
        background-color: {p.panel_bg};
        border-left: 1px solid {p.border};
    }}
    #HeaderBar {{
        background-color: {p.sidebar_bg};
        border-bottom: 1px solid {p.border};
    }}
    #ComposerBar {{
        background-color: {p.sidebar_bg};
        border-top: 1px solid {p.border};
    }}
    QLineEdit, QTextEdit, QComboBox, QSpinBox {{
        background-color: {p.input_bg};
        border: 1px solid {p.border};
        border-radius: 12px;
        padding: 8px 14px;
        color: {p.text_primary};
        selection-background-color: {p.accent};
    }}
    QLineEdit:focus, QTextEdit:focus, QComboBox:focus, QSpinBox:focus {{
        border: 1.5px solid {p.accent};
    }}
    QPushButton {{
        background-color: {p.surface_alt};
        border: 1px solid {p.border};
        border-radius: 11px;
        padding: 7px 14px;
        color: {p.text_primary};
        font-weight: 600;
    }}
    QPushButton:hover {{
        background-color: {p.hover_bg};
        border-color: {p.accent};
    }}
    QPushButton:pressed {{
        background-color: {p.selected_bg};
    }}
    QPushButton#PrimaryButton {{
        background-color: {p.accent};
        border: none;
        color: #FFFFFF;
        font-weight: 600;
    }}
    QPushButton#PrimaryButton:hover {{
        background-color: {p.accent_hover};
    }}
    QPushButton#DangerButton {{
        background-color: {p.danger};
        border: none;
        color: #FFFFFF;
        font-weight: 600;
    }}
    QPushButton#NavButton {{
        background-color: transparent;
        border: none;
        border-radius: 10px;
        text-align: left;
        padding: 9px 12px;
        color: {p.text_secondary};
    }}
    QPushButton#NavButton:hover {{
        background-color: {p.hover_bg};
        color: {p.text_primary};
    }}
    QPushButton#NavButton[active="true"] {{
        background-color: {p.selected_bg};
        color: #FFFFFF;
        font-weight: 600;
    }}
    QListWidget {{
        background-color: transparent;
        border: none;
        outline: none;
    }}
    QListWidget::item {{
        border-radius: 10px;
        padding: 4px;
        margin: 1px 4px;
    }}
    QListWidget::item:hover {{
        background-color: {p.hover_bg};
    }}
    QListWidget::item:selected {{
        background-color: {p.selected_bg};
    }}
    QProgressBar {{
        background-color: {p.input_bg};
        border: none;
        border-radius: 4px;
        height: 7px;
        text-align: center;
    }}
    QProgressBar::chunk {{
        background-color: {p.accent};
        border-radius: 4px;
    }}
    QScrollArea {{
        border: none;
        background-color: transparent;
    }}
    QScrollBar:vertical {{
        background: transparent;
        width: 7px;
        margin: 2px;
    }}
    QScrollBar::handle:vertical {{
        background: {p.border};
        border-radius: 3px;
        min-height: 24px;
    }}
    QScrollBar::add-line:vertical, QScrollBar::sub-line:vertical {{
        height: 0px;
    }}
    QFrame#Card {{
        background-color: {p.surface_alt};
        border: 1px solid {p.border};
        border-radius: 12px;
    }}
    QFrame#TransferCard {{
        background-color: {p.surface_alt};
        border: 1px solid {p.border};
        border-radius: 14px;
    }}
    QFrame#CallPill {{
        background-color: {p.surface_alt};
        border: 1px solid {p.border};
        border-radius: 12px;
    }}
    QFrame#BubbleOut {{
        background-color: {p.bubble_out};
        border-radius: 14px;
    }}
    QFrame#BubbleIn {{
        background-color: {p.bubble_in};
        border: 1px solid {p.border};
        border-radius: 14px;
    }}
    QLabel#Muted {{
        color: {p.text_muted};
        font-size: 11px;
    }}
    QLabel#Secondary {{
        color: {p.text_secondary};
        font-size: 12px;
    }}
    QLabel#Title {{
        font-size: 18px;
        font-weight: 700;
    }}
    QLabel#SectionTitle {{
        font-size: 13px;
        font-weight: 600;
        color: {p.text_secondary};
    }}
    """
