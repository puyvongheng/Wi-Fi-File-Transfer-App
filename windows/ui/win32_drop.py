"""Win32 WM_DROPFILES support so drag-and-drop works on Windows even when launched elevated (Admin)."""

from __future__ import annotations

import logging
import sys
from pathlib import Path

logger = logging.getLogger("koyshare.ui.win32_drop")

WM_DROPFILES = 0x0233
WM_COPYDATA = 0x004A
WM_COPYGLOBALDATA = 0x0049
MSGFLT_ALLOW = 1

if sys.platform == "win32":
    import ctypes
    from ctypes import wintypes

    class _MSG(ctypes.Structure):
        _fields_ = [
            ("hwnd", wintypes.HWND),
            ("message", wintypes.UINT),
            ("wParam", wintypes.WPARAM),
            ("lParam", wintypes.LPARAM),
            ("time", wintypes.DWORD),
            ("pt", wintypes.POINT),
        ]

    _user32 = ctypes.windll.user32
    _shell32 = ctypes.windll.shell32
    _ole32 = ctypes.windll.ole32

    _user32.ChangeWindowMessageFilterEx.argtypes = [
        wintypes.HWND,
        wintypes.UINT,
        wintypes.DWORD,
        ctypes.c_void_p,
    ]
    _user32.ChangeWindowMessageFilterEx.restype = wintypes.BOOL

    _ole32.RevokeDragDrop.argtypes = [wintypes.HWND]
    _ole32.RevokeDragDrop.restype = ctypes.HRESULT

    _shell32.DragAcceptFiles.argtypes = [wintypes.HWND, wintypes.BOOL]
    _shell32.DragAcceptFiles.restype = None

    _shell32.DragQueryFileW.argtypes = [
        wintypes.HANDLE,
        wintypes.UINT,
        wintypes.LPWSTR,
        wintypes.UINT,
    ]
    _shell32.DragQueryFileW.restype = wintypes.UINT

    _shell32.DragFinish.argtypes = [wintypes.HANDLE]
    _shell32.DragFinish.restype = None

    _user32.GetAsyncKeyState.argtypes = [ctypes.c_int]
    _user32.GetAsyncKeyState.restype = ctypes.c_short

    _user32.GetForegroundWindow.argtypes = []
    _user32.GetForegroundWindow.restype = wintypes.HWND

    _user32.WindowFromPoint.argtypes = [wintypes.POINT]
    _user32.WindowFromPoint.restype = wintypes.HWND

    _user32.GetAncestor.argtypes = [wintypes.HWND, wintypes.UINT]
    _user32.GetAncestor.restype = wintypes.HWND


VK_LBUTTON = 0x01
GA_ROOT = 2


def is_left_mouse_down() -> bool:
    """Return True while the primary mouse button is physically pressed on Windows."""
    if sys.platform != "win32":
        return False
    try:
        return bool(_user32.GetAsyncKeyState(VK_LBUTTON) & 0x8000)
    except Exception:
        return False


def is_our_window_foreground(hwnd: int) -> bool:
    if sys.platform != "win32" or hwnd <= 0:
        return False
    try:
        fg = int(_user32.GetForegroundWindow() or 0)
        return fg == int(hwnd)
    except Exception:
        return False


def is_point_over_window(hwnd: int, screen_x: int, screen_y: int) -> bool:
    """Return True if the screen point hits hwnd (or any of its children) and is not occluded."""
    if sys.platform != "win32" or hwnd <= 0:
        return False
    try:
        pt = wintypes.POINT(int(screen_x), int(screen_y))
        hit = _user32.WindowFromPoint(pt)
        if not hit:
            return False
        root = _user32.GetAncestor(hit, GA_ROOT)
        return int(root or hit) == int(hwnd)
    except Exception:
        return False


def is_windows_elevated() -> bool:
    """Return True when the current process is running elevated as Administrator on Windows."""
    if sys.platform != "win32":
        return False
    try:
        return bool(ctypes.windll.shell32.IsUserAnAdmin())
    except Exception:
        return False


def install_win32_drop_support(hwnd: int) -> bool:
    """Enable WM_DROPFILES delivery on our own window handle when elevated.

    Returns True when WM_DROPFILES fallback was activated (elevated process),
    or False when standard Qt OLE drag-and-drop remains active (non-elevated process).
    """
    if sys.platform != "win32" or hwnd <= 0:
        return False
    try:
        h = wintypes.HWND(int(hwnd))
        for msg_id in (WM_DROPFILES, WM_COPYDATA, WM_COPYGLOBALDATA):
            _user32.ChangeWindowMessageFilterEx(h, msg_id, MSGFLT_ALLOW, None)
        if is_windows_elevated():
            # Revoke Qt's OLE IDropTarget so Windows delivers WM_DROPFILES instead of
            # silently blocking OLE drag-and-drop from lower-integrity Explorer.
            try:
                _ole32.RevokeDragDrop(h)
            except Exception:
                pass
            _shell32.DragAcceptFiles(h, True)
            logger.info("Activated Win32 WM_DROPFILES drop support for elevated window.")
            return True
    except Exception as exc:
        logger.debug("Could not install Win32 drop support: %s", exc)
    return False


def parse_wm_dropfiles_message(message) -> list[str] | None:
    """Parse a Qt nativeEvent Win32 MSG pointer; returns file/folder paths for WM_DROPFILES or None."""
    if sys.platform != "win32" or message is None:
        return None
    try:
        msg_ptr = ctypes.cast(int(message), ctypes.POINTER(_MSG))
        msg = msg_ptr.contents
        if msg.message != WM_DROPFILES:
            return None

        hdrop = wintypes.HANDLE(msg.wParam)
        try:
            count = int(_shell32.DragQueryFileW(hdrop, 0xFFFFFFFF, None, 0))
            paths: list[str] = []
            seen: set[str] = set()
            for idx in range(count):
                length = int(_shell32.DragQueryFileW(hdrop, idx, None, 0))
                if length <= 0:
                    continue
                buf = ctypes.create_unicode_buffer(length + 1)
                copied = int(_shell32.DragQueryFileW(hdrop, idx, buf, length + 1))
                if copied <= 0:
                    continue
                raw_path = buf.value
                if not raw_path:
                    continue
                p = Path(raw_path)
                if not p.exists():
                    continue
                norm = str(p)
                if norm not in seen:
                    seen.add(norm)
                    paths.append(norm)
            return paths
        finally:
            _shell32.DragFinish(hdrop)
    except Exception as exc:
        logger.debug("Failed to parse WM_DROPFILES message: %s", exc)
        return None
