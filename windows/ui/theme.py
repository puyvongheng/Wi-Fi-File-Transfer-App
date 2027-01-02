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
    window_bg="#F4F7FB",
    sidebar_bg="#FFFFFF",
    chat_bg="#EFF4FA",
    panel_bg="#FFFFFF",
    surface_alt="#F1F5F9",
    hover_bg="#E8EFF7",
    selected_bg="#0284C7",
    border="#D8E2EE",
    text_primary="#0F172A",
    text_secondary="#475569",
    text_muted="#64748B",
    accent="#0284C7",
    accent_hover="#0369A1",
    accent_soft="#D6EEFF",
    bubble_out="#2563EB",
    bubble_in="#FFFFFF",
    online="#16A34A",
    warning="#D97706",
    danger="#DC2626",
    input_bg="#F1F5F9",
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
    is_dark = p.name == "dark"
    primary_grad = (
        "qlineargradient(x1:0,y1:0,x2:1,y2:0,stop:0 #2563EB,stop:1 #38BDF8)"
        if is_dark
        else "qlineargradient(x1:0,y1:0,x2:1,y2:0,stop:0 #0284C7,stop:1 #2563EB)"
    )
    transfer_out_bg = "#152A45" if is_dark else "#DBEAFE"
    transfer_out_border = "#2563EB" if is_dark else "#93C5FD"
    transfer_in_bg = "#131D30" if is_dark else "#FFFFFF"
    transfer_in_border = "#23324D" if is_dark else "#D8E2EE"
    divider_bg = "rgba(148, 163, 184, 0.18)" if is_dark else "#E2E8F0"
    divider_fg = "#94A3B8" if is_dark else "#475569"
    recipient_bg = "rgba(96, 165, 250, 0.18)" if is_dark else "rgba(37, 99, 235, 0.12)"
    recipient_fg = "#93C5FD" if is_dark else "#1D4ED8"
    file_badge_bg = "rgba(51, 144, 236, 0.25)" if is_dark else "rgba(2, 132, 199, 0.14)"
    file_badge_fg = "#93C5FD" if is_dark else "#0369A1"
    wifi_bg = "rgba(56, 189, 248, 0.12)" if is_dark else "rgba(2, 132, 199, 0.10)"
    wifi_fg = "#38BDF8" if is_dark else "#0369A1"
    wifi_border = "rgba(56, 189, 248, 0.30)" if is_dark else "rgba(2, 132, 199, 0.28)"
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
        border-radius: 18px;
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
        border-radius: 12px;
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
        background: {primary_grad};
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
        background-color: {p.accent_soft};
    }}
    #ChatPane QScrollArea, #ChatPane QScrollArea > QWidget > QWidget {{
        background-color: transparent;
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
        border-radius: 16px;
    }}
    QFrame#TransferCard {{
        background-color: {p.surface_alt};
        border: 1px solid {p.border};
        border-radius: 16px;
    }}
    QFrame#TransferCard[direction="outgoing"] {{
        background-color: {transfer_out_bg};
        border: 1px solid {transfer_out_border};
    }}
    QFrame#TransferCard[direction="incoming"] {{
        background-color: {transfer_in_bg};
        border: 1px solid {transfer_in_border};
    }}
    QFrame#TransferCard[mosaic="true"] {{
        background-color: transparent;
        border: none;
        border-radius: 0px;
        padding: 0px;
        margin: 0px;
    }}
    QLabel#DateDividerPill {{
        background-color: {divider_bg};
        color: {divider_fg};
        border-radius: 10px;
        padding: 3px 12px;
        font-size: 11px;
        font-weight: 600;
    }}
    QLabel#CallPillLabel {{
        color: {p.online};
        font-weight: 600;
        font-size: 12px;
    }}
    QLabel#RecipientBadge {{
        background-color: {recipient_bg};
        color: {recipient_fg};
        border-radius: 6px;
        padding: 2px 7px;
        font-size: 11px;
        font-weight: 700;
    }}
    QLabel#FileExtBadge {{
        background-color: {file_badge_bg};
        color: {file_badge_fg};
        border-radius: 10px;
        font-weight: 700;
        font-size: 11px;
    }}
    QLabel#WifiPill {{
        background-color: {wifi_bg};
        color: {wifi_fg};
        border: 1px solid {wifi_border};
        border-radius: 10px;
        padding: 5px 10px;
        font-size: 11px;
        font-weight: 700;
    }}
    QFrame#CallPill {{
        background-color: {p.surface_alt};
        border: 1px solid {p.border};
        border-radius: 14px;
    }}
    QFrame#BubbleOut {{
        background-color: {p.bubble_out};
        border-radius: 16px;
        border-bottom-right-radius: 4px;
    }}
    QFrame#BubbleOut QLabel {{
        color: #FFFFFF;
    }}
    QFrame#BubbleIn {{
        background-color: {p.bubble_in};
        border: 1px solid {p.border};
        border-radius: 16px;
        border-bottom-left-radius: 4px;
    }}
    QMenu {{
        background-color: {p.sidebar_bg};
        border: 1px solid {p.border};
        border-radius: 12px;
        padding: 6px;
        color: {p.text_primary};
    }}
    QMenu::item {{
        padding: 8px 16px;
        border-radius: 8px;
    }}
    QMenu::item:selected {{
        background-color: {p.hover_bg};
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
