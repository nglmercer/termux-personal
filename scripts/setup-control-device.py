#!/usr/bin/env python3
"""Install termux-control and check developer access on an authorized ADB device."""

import argparse
import base64
import json
from pathlib import Path
import subprocess
import sys
import time


ROOT = Path(__file__).resolve().parents[1]
CONTROL = ROOT / "tools/termux-control"
REQUIRED = {
    "file.mkdir", "file.stat", "file.read", "file.delete", "file.transfer.begin",
    "file.transfer.write", "file.transfer.commit", "file.transfer.abort",
    "workspace.list", "workspace.get", "workspace.create", "workspace.remove", "workspace.tasks", "workspace.task.run",
    "job.get", "job.start", "job.output.read", "job.cancel",
}


def install(adapter, package):
    payload = base64.encodebytes(package.read_bytes()).decode("ascii")
    script = (
        'set -eu\n'
        'package=$(mktemp "$TMPDIR/termux-control.XXXXXXXX.deb")\n'
        'trap \'rm -f -- "$package"\' EXIT\n'
        'base64 -d >"$package" <<\'TERMUX_CONTROL_DEB\'\n'
        f'{payload}TERMUX_CONTROL_DEB\n'
        'if [ "$(dpkg-deb -f "$package" Package)" != termux-control ]; then\n'
        '    echo "Expected a termux-control package" >&2\n'
        '    exit 1\n'
        'fi\n'
        'dpkg -i "$package"\n'
    )
    subprocess.run(adapter + ["exec"], input=script, text=True, check=True, timeout=60)


def check_access(adapter):
    result = subprocess.run(adapter + ["ipc", "capabilities"], capture_output=True, text=True, timeout=12)
    if result.returncode:
        return None
    return REQUIRED - set(json.loads(result.stdout)["result"]["methods"])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("package", type=Path, nargs="?", help="local termux-control .deb to install")
    parser.add_argument("-s", "--serial", help="ADB device serial")
    parser.add_argument("--headless", action="store_true", help="check existing consent without opening Termux")
    parser.add_argument("--wait", type=int, default=60, metavar="SECONDS", help="time to wait for approval (default 60)")
    args = parser.parse_args()
    if args.wait < 0:
        parser.error("--wait must be nonnegative")

    selector = ["-s", args.serial] if args.serial else []
    probe = subprocess.run([str(CONTROL / "mobile"), *selector, "info"],
                           cwd=ROOT, stdout=subprocess.PIPE, text=True, check=True, timeout=25)
    device = json.loads(probe.stdout)
    if device["path"] != "run-as":
        print(f"ADB control needs run-as on a debuggable Termux build; detected {device['path']}. "
              "For local access, install the package inside Termux and open Local control.", file=sys.stderr)
        return 1

    serial = device["serial"]
    adapter = [sys.executable, str(CONTROL / "python/termux-adb"), "-s", serial]
    if args.package:
        install(adapter, args.package)
    installed = subprocess.run(adapter + ["exec", 'test -x "$PREFIX/bin/termux-control"'], timeout=12)
    if installed.returncode:
        print("The packaged client is missing. Pass the path to a termux-control .deb.", file=sys.stderr)
        return 1

    missing = check_access(adapter)
    if (missing is None or missing) and not args.headless:
        launch = subprocess.run(
            ["adb", "-s", serial, "shell", "am", "start", "-W", "-n", "com.termux/.app.TermuxActivity",
             "--ez", "com.termux.app.SHOW_LOCAL_CONTROL", "true"],
            capture_output=True, text=True, timeout=15,
        )
        if launch.returncode:
            print("Open Local control from Termux's terminal menu.", file=sys.stderr)
        print("On the phone, review Run commands, Files and Workspaces and tap Allow. "
              "If Local control is already on, use More options to adjust and apply permissions.", file=sys.stderr)
    deadline = time.monotonic() + args.wait
    while (missing is None or missing) and time.monotonic() < deadline:
        time.sleep(min(1, max(0, deadline - time.monotonic())))
        missing = check_access(adapter)

    if missing is None:
        message = "Local control is unavailable."
        if not args.headless:
            message += " Enable it in Termux, then rerun this check."
        print(message, file=sys.stderr)
        return 2
    if missing:
        print("Missing permissions for: " + ", ".join(sorted(missing)), file=sys.stderr)
        return 2
    print(f"Ready on {device['model']} ({serial}): workspaces, file edits, managed jobs, logs and cancellation.")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (OSError, ValueError, KeyError, subprocess.SubprocessError) as exc:
        sys.exit(f"Termux control setup failed: {exc}")
