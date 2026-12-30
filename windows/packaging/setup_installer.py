"""Standalone Windows GUI Setup Wizard (KOY-SHARE-Setup.exe).

Extracts the bundled KOY-SHARE-Portable.exe into the user-selected install directory,
creates Desktop & Start Menu shortcuts, writes Uninstall.bat, and registers with
Windows Add/Remove Programs (HKCU).
"""

from __future__ import annotations

import argparse
import os
import shutil
import subprocess
import sys
from pathlib import Path

from PySide6.QtCore import Qt
from PySide6.QtWidgets import (
    QApplication,
    QCheckBox,
    QFileDialog,
    QHBoxLayout,
    QLabel,
    QLineEdit,
    QMessageBox,
    QProgressBar,
    QPushButton,
    QVBoxLayout,
    QWidget,
)

APP_NAME = "KOY SHARE"
APP_VERSION = "1.0.0"
UNINSTALL_REG_KEY = r"Software\Microsoft\Windows\CurrentVersion\Uninstall\KoyShare"


def resource_path(rel: str) -> Path:
    base = Path(getattr(sys, "_MEIPASS", Path(__file__).resolve().parent))
    return base / rel


def default_install_dir() -> Path:
    local_app = os.environ.get("LOCALAPPDATA") or str(Path.home() / "AppData" / "Local")
    return Path(local_app) / "Programs" / "KOY SHARE"


def create_shortcut(target_exe: Path, shortcut_path: Path, working_dir: Path) -> None:
    shortcut_path.parent.mkdir(parents=True, exist_ok=True)
    ps_cmd = (
        f"$s = (New-Object -COM WScript.Shell).CreateShortcut('{shortcut_path}'); "
        f"$s.TargetPath = '{target_exe}'; "
        f"$s.WorkingDirectory = '{working_dir}'; "
        f"$s.Description = 'KOY SHARE Local File Sharing'; "
        f"$s.Save()"
    )
    subprocess.run(["powershell", "-NoProfile", "-Command", ps_cmd], check=False, creationflags=0x08000000)


def register_uninstaller(install_dir: Path, target_exe: Path, uninstall_bat: Path) -> None:
    if sys.platform != "win32":
        return
    import winreg

    with winreg.CreateKey(winreg.HKEY_CURRENT_USER, UNINSTALL_REG_KEY) as key:
        winreg.SetValueEx(key, "DisplayName", 0, winreg.REG_SZ, APP_NAME)
        winreg.SetValueEx(key, "DisplayVersion", 0, winreg.REG_SZ, APP_VERSION)
        winreg.SetValueEx(key, "Publisher", 0, winreg.REG_SZ, "KOY SHARE")
        winreg.SetValueEx(key, "InstallLocation", 0, winreg.REG_SZ, str(install_dir))
        winreg.SetValueEx(key, "DisplayIcon", 0, winreg.REG_SZ, str(target_exe))
        winreg.SetValueEx(key, "UninstallString", 0, winreg.REG_SZ, f'"{uninstall_bat}"')
        winreg.SetValueEx(key, "NoModify", 0, winreg.REG_DWORD, 1)
        winreg.SetValueEx(key, "NoRepair", 0, winreg.REG_DWORD, 1)


def write_uninstaller(install_dir: Path, desktop_lnk: Path, start_menu_lnk: Path) -> Path:
    uninst = install_dir / "Uninstall.bat"
    uninst.write_text(
        "@echo off\n"
        f'del /f /q "{desktop_lnk}" 2>nul\n'
        f'del /f /q "{start_menu_lnk}" 2>nul\n'
        f'reg delete "HKCU\\{UNINSTALL_REG_KEY}" /f 2>nul\n'
        f'rmdir /s /q "{install_dir}"\n',
        encoding="utf-8",
    )
    return uninst


class SetupWizard(QWidget):
    def __init__(self) -> None:
        super().__init__()
        self.setWindowTitle(f"{APP_NAME} v{APP_VERSION} Setup")
        self.setFixedSize(500, 320)
        self.setStyleSheet(
            """
            QWidget { background: #17212B; color: #F5F5F5; font-family: "Segoe UI", sans-serif; font-size: 13px; }
            QLineEdit { background: #242F3D; border: 1px solid #303E4F; border-radius: 8px; padding: 7px 10px; }
            QPushButton { background: #242F3D; border: 1px solid #303E4F; border-radius: 8px; padding: 8px 16px; }
            QPushButton#Primary { background: #3390EC; border: none; color: #FFF; font-weight: 700; }
            QProgressBar { background: #242F3D; border: none; border-radius: 4px; height: 8px; }
            QProgressBar::chunk { background: #3390EC; border-radius: 4px; }
            """
        )

        root = QVBoxLayout(self)
        root.setContentsMargins(24, 22, 24, 20)
        root.setSpacing(12)

        title = QLabel(f"Install {APP_NAME} v{APP_VERSION}")
        title.setStyleSheet("font-size: 20px; font-weight: 700;")
        sub = QLabel("High-speed offline local-network messaging & file sharing for Windows.")
        sub.setStyleSheet("color: #A8B5C4;")
        root.addWidget(title)
        root.addWidget(sub)

        dir_lbl = QLabel("Installation folder:")
        root.addWidget(dir_lbl)
        row = QHBoxLayout()
        self._dir_edit = QLineEdit(str(default_install_dir()))
        btn_browse = QPushButton("Browse...")
        btn_browse.clicked.connect(self._browse)
        row.addWidget(self._dir_edit, 1)
        row.addWidget(btn_browse)
        root.addLayout(row)

        self._chk_desktop = QCheckBox("Create Desktop shortcut")
        self._chk_desktop.setChecked(True)
        self._chk_startmenu = QCheckBox("Create Start Menu shortcut")
        self._chk_startmenu.setChecked(True)
        self._chk_launch = QCheckBox(f"Launch {APP_NAME} after installation")
        self._chk_launch.setChecked(True)
        root.addWidget(self._chk_desktop)
        root.addWidget(self._chk_startmenu)
        root.addWidget(self._chk_launch)

        self._progress = QProgressBar()
        self._progress.setVisible(False)
        root.addWidget(self._progress)

        btns = QHBoxLayout()
        btn_cancel = QPushButton("Cancel")
        btn_cancel.clicked.connect(self.close)
        self._btn_install = QPushButton("Install")
        self._btn_install.setObjectName("Primary")
        self._btn_install.clicked.connect(self._install)
        btns.addStretch()
        btns.addWidget(btn_cancel)
        btns.addWidget(self._btn_install)
        root.addLayout(btns)

    def _browse(self) -> None:
        chosen = QFileDialog.getExistingDirectory(self, "Choose Install Folder", self._dir_edit.text())
        if chosen:
            self._dir_edit.setText(chosen)

    def _install(self) -> None:
        bundled_exe = resource_path("payload/KOY-SHARE-Portable.exe")
        if not bundled_exe.exists():
            QMessageBox.critical(self, "Setup Error", f"Bundled payload missing: {bundled_exe}")
            return

        install_dir = Path(self._dir_edit.text().strip())
        install_dir.mkdir(parents=True, exist_ok=True)
        target_exe = install_dir / "KOY-SHARE.exe"

        self._progress.setVisible(True)
        self._progress.setValue(20)
        QApplication.processEvents()

        try:
            shutil.copy2(bundled_exe, target_exe)
            self._progress.setValue(65)
            QApplication.processEvents()

            desktop_lnk = Path.home() / "Desktop" / f"{APP_NAME}.lnk"
            start_menu_lnk = (
                Path(os.environ.get("APPDATA", str(Path.home())))
                / "Microsoft"
                / "Windows"
                / "Start Menu"
                / "Programs"
                / f"{APP_NAME}.lnk"
            )
            if self._chk_desktop.isChecked():
                create_shortcut(target_exe, desktop_lnk, install_dir)
            if self._chk_startmenu.isChecked():
                create_shortcut(target_exe, start_menu_lnk, install_dir)

            # Register right-click "Send to -> KOY SHARE" in Windows Explorer
            sendto_lnk = (
                Path(os.environ.get("APPDATA", str(Path.home())))
                / "Microsoft"
                / "Windows"
                / "SendTo"
                / f"{APP_NAME}.lnk"
            )
            create_shortcut(target_exe, sendto_lnk, install_dir)

            uninst = write_uninstaller(install_dir, desktop_lnk, start_menu_lnk)
            register_uninstaller(install_dir, target_exe, uninst)
            self._progress.setValue(100)
            QApplication.processEvents()

            if self._chk_launch.isChecked():
                if sys.platform == "win32":
                    # Launch via explorer.exe so the app starts at normal non-elevated integrity
                    subprocess.Popen(["explorer.exe", str(target_exe)])
                else:
                    subprocess.Popen([str(target_exe)], cwd=str(install_dir))

            QMessageBox.information(self, "Installation Complete", f"{APP_NAME} was installed to:\n{install_dir}")
            self.close()
        except Exception as exc:
            QMessageBox.critical(self, "Installation Failed", str(exc))


def main() -> int:
    parser = argparse.ArgumentParser(description=f"{APP_NAME} Windows Installer")
    parser.add_argument("--version", action="store_true")
    args = parser.parse_args()
    if args.version:
        print(f"{APP_NAME} Setup {APP_VERSION}")
        return 0

    app = QApplication(sys.argv)
    wizard = SetupWizard()
    wizard.show()
    return app.exec()


if __name__ == "__main__":
    raise SystemExit(main())
