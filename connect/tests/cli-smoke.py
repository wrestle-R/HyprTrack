"""Exercise a built Linux companion in a disposable XDG session."""
import ctypes
import os
from pathlib import Path
import signal
import subprocess
import sys
import tempfile

binary = Path(sys.argv[1]).resolve(strict=True)
# Adopt only this test's detached child so cleanup doesn't need process searches.
if ctypes.CDLL(None).prctl(36, 1, 0, 0, 0) != 0:  # PR_SET_CHILD_SUBREAPER
    raise RuntimeError("Cannot isolate descendant processes")
children = Path(f"/proc/self/task/{os.getpid()}/children")

with tempfile.TemporaryDirectory() as home:
    root = Path(home)
    env = {"HOME": home, "XDG_CONFIG_HOME": home, "PATH": home, "LANG": "C"}
    opener = root / "xdg-open"
    opener.write_text("""#!/bin/sh
case "$1" in
  http://127.0.0.1:*/#*) exit 0 ;;
  *) exit 1 ;;
esac
""")
    opener.chmod(0o700)

    def run(action, *, check=True):
        return subprocess.run([binary, action], env=env, check=check, timeout=10,
                              stdin=subprocess.DEVNULL, capture_output=True)

    try:
        run("serve")
        assert not children.read_text().strip()
        run("open")
        daemons = children.read_text().split()
        assert len(daemons) == 1
        port = root / "HyprTrackConnect" / "port"
        bound = int(port.read_text())
        assert 0 < bound <= 65535
        run("open")
        assert children.read_text().split() == daemons and int(port.read_text()) == bound
        assert not (root / "HyprTrackConnect" / "devices.enc").exists()
        assert not (root / "autostart").exists()
        for action in ["enable-login", "enable-login", "disable-login", "disable-login"]:
            run(action)
            assert (root / "autostart/hyprtrack-connect.desktop").exists() == (action == "enable-login")
        opener.write_text("#!/bin/sh\nexit 1\n")
        assert run("open", check=False).returncode != 0
    finally:
        for child in children.read_text().split():
            os.kill(int(child), signal.SIGTERM)
            os.waitpid(int(child), 0)
    assert not port.exists()
    print("Disabled login, cold launch, reuse, login toggle, opener failure and shutdown passed.")
