# -*- mode: python ; coding: utf-8 -*-
"""PyInstaller spec for KOY-SHARE-Portable.exe."""

from pathlib import Path
from PyInstaller.utils.hooks import collect_submodules

spec_dir = Path(SPECPATH).resolve()
repo_root = spec_dir.parent.parent
icon_file = spec_dir / "assets" / "koy_share.ico"

hidden = [
    *collect_submodules("windows"),
    *collect_submodules("zeroconf"),
    "cryptography.hazmat.backends.openssl",
    "cryptography.hazmat.primitives.asymmetric.ec",
    "PySide6.QtMultimedia",
    "PySide6.QtMultimediaWidgets",
    "psutil",
    "PIL.Image",
]

a = Analysis(
    [str(repo_root / "windows" / "main.py")],
    pathex=[str(repo_root)],
    binaries=[],
    datas=[
        (str(repo_root / "shared" / "protocol" / "constants.json"), "shared/protocol"),
    ],
    hiddenimports=hidden,
    hookspath=[],
    hooksconfig={},
    runtime_hooks=[],
    excludes=["torch", "tensorflow", "matplotlib", "scipy", "pandas", "numpy", "cv2", "tkinter"],
    noarchive=False,
)

pyz = PYZ(a.pure)

exe = EXE(
    pyz,
    a.scripts,
    a.binaries,
    a.datas,
    [],
    name="KOY-SHARE-Portable",
    debug=False,
    bootloader_ignore_signals=False,
    strip=False,
    upx=False,
    upx_exclude=[],
    runtime_tmpdir=None,
    console=False,
    disable_windowed_traceback=False,
    icon=str(icon_file) if icon_file.exists() else None,
)
