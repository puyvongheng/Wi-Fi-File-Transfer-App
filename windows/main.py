"""Entry point for KOY SHARE Windows Desktop application."""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

# Ensure monorepo root is importable when launched as a script or via PyInstaller
_HERE = Path(__file__).resolve()
_ROOT = _HERE.parent.parent
if str(_ROOT) not in sys.path:
    sys.path.insert(0, str(_ROOT))

from PySide6.QtWidgets import QApplication

from windows.app.config import APP_VERSION, AppConfig
from windows.app.controller import KoyShareController
from windows.app.logging_setup import configure_logging
from windows.ui.main_window import MainWindow


def run_self_test() -> int:
    """Verify bundled runtime imports and cryptographic identity creation (for EXE smoke tests)."""
    import cryptography
    import psutil
    import zeroconf
    import PySide6.QtMultimedia  # noqa: F401
    from windows.network.security import load_or_create_identity
    import tempfile

    with tempfile.TemporaryDirectory() as tmp:
        ident = load_or_create_identity(Path(tmp), "selftest-id", "SelfTest")
        assert len(ident.fingerprint) == 64
    print(
        f"KOY SHARE {APP_VERSION} self-test OK "
        f"(cryptography={cryptography.__version__}, zeroconf={zeroconf.__version__}, psutil={psutil.__version__})"
    )
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description="KOY SHARE Local File Sharing")
    parser.add_argument("--version", action="store_true", help="Print version and exit")
    parser.add_argument("--self-test", action="store_true", help="Run runtime dependency self-test and exit")
    parser.add_argument("--data-dir", type=str, default=None, help="Override data directory")
    parser.add_argument("paths", nargs="*", help="Optional files or folders to share immediately")
    args = parser.parse_args()

    if args.version:
        print(f"KOY SHARE {APP_VERSION}")
        return 0
    if args.self_test:
        return run_self_test()

    config = AppConfig.load(Path(args.data_dir) if args.data_dir else None)
    configure_logging(config.log_dir)

    app = QApplication(sys.argv)
    app.setApplicationName("KOY SHARE")
    app.setApplicationVersion(APP_VERSION)
    app.setOrganizationName("KOY SHARE")

    controller = KoyShareController(config, start_network=True)
    window = MainWindow(controller)
    window.show()

    shared_paths = [str(Path(p).resolve()) for p in args.paths if Path(p).exists()]
    if shared_paths:
        from PySide6.QtCore import QTimer
        from windows.ui.widgets.multi_device_dialog import MultiDeviceSendDialog

        def _prompt_send() -> None:
            dlg = MultiDeviceSendDialog(controller.list_devices(), window)
            if dlg.exec() == MultiDeviceSendDialog.DialogCode.Accepted and dlg.selected_device_ids:
                controller.send_paths_to_selected(dlg.selected_device_ids, shared_paths)

        QTimer.singleShot(800, _prompt_send)

    return app.exec()


if __name__ == "__main__":
    raise SystemExit(main())
