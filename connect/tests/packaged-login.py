"""Exercise the native login command of a freshly built Connect companion."""

import os
import plistlib
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

# Windows writes the runner's real per-user Run value. Never run this on a
# self-hosted worker or reuse a pre-existing entry. macOS uses a private HOME.
if not (
    __debug__
    and os.getenv("GITHUB_ACTIONS") == "true"
    and os.getenv("RUNNER_KIND") == "github-hosted"
    and sys.platform in ("win32", "darwin")
):
    raise SystemExit("Requires a disposable Windows or macOS Actions runner")


def windows_command(exe):
    import winreg

    try:
        with winreg.OpenKey(
            winreg.HKEY_CURRENT_USER, r"Software\Microsoft\Windows\CurrentVersion\Run"
        ) as key:
            value, kind = winreg.QueryValueEx(key, "HyprTrack Connect")
    except FileNotFoundError:
        return None
    if kind != winreg.REG_SZ or value != f'"{exe}" serve':
        raise RuntimeError("Unexpected Connect startup entry")
    # Let CreateProcess parse the exact quoted command stored by the app.
    return value


def mac_command(home, exe):
    path = home / "Library/LaunchAgents/com.hyprtrack.connect.plist"
    if not path.exists():
        return None
    subprocess.run(["/usr/bin/plutil", "-lint", path], check=True)
    item = plistlib.loads(path.read_bytes())
    assert item["Label"] == "com.hyprtrack.connect"
    assert item["RunAtLoad"] is True
    assert item["ProgramArguments"] == [str(exe), "serve"]
    return item["ProgramArguments"]


with tempfile.TemporaryDirectory() as tmp:
    home = Path(tmp).resolve()
    windows = sys.platform == "win32"
    if windows:
        source = Path("dist/windows-amd64/hyprtrack-connect.exe")
        config = home / "HyprTrackConnect"
    else:
        (source,) = Path("dist").glob("darwin-*/hyprtrack-connect")
        config = home / "Library/Application Support/HyprTrackConnect"
    exe = home / "Tools & apps" / source.name
    exe.parent.mkdir()
    shutil.copy2(source, exe)
    env = dict(os.environ, HOME=str(home), LOCALAPPDATA=str(home))

    def read_entry():
        return windows_command(exe) if windows else mac_command(home, exe)

    def run(command):
        subprocess.run(
            command, env=env, check=True, timeout=15, stdin=subprocess.DEVNULL
        )

    if read_entry() is not None:
        raise RuntimeError("Refusing to replace a startup entry")
    run([exe, "serve"])
    assert config.is_dir()
    try:
        for _ in range(2):
            run([exe, "enable-login"])
            command = read_entry()
            assert command is not None
            run(command)
            # No pairing exists. Login must exit without a listener or identity.
            assert not (config / "port").exists()
            assert not (config / "devices.enc").exists()
    finally:
        # Only remove the exact entry created by this fixture.
        if read_entry() is not None:
            run([exe, "disable-login"])
    assert read_entry() is None
    run([exe, "disable-login"])
    assert read_entry() is None
    print("Native startup entry, repeated enable/disable and unpaired login passed.")
