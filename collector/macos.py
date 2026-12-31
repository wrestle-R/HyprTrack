"""macOS foreground activity and process traffic, without a privileged helper."""
import csv
import os
import plistlib
import subprocess
import sys
import tempfile
import time
from collections import defaultdict
from pathlib import Path

LABEL = "com.hyprtrack.desktop.recorder"


def login(action):
    """Only manage our user's own job. No edits to other login items."""
    dest = Path.home() / "Library/LaunchAgents" / (LABEL + ".plist")
    domain = f"gui/{os.getuid()}"
    service = domain + "/" + LABEL
    executable = Path(sys.executable).resolve()
    spec = {"Label": LABEL, "ProgramArguments": [str(executable)], "RunAtLoad": True,
            "ProcessType": "Background", "KeepAlive": {"SuccessfulExit": False},
            "LimitLoadToSessionType": "Aqua", "ThrottleInterval": 15, "Umask": 0o077}

    def ctl(*args):
        return subprocess.run(["/bin/launchctl", *args], timeout=12,
                              stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode == 0

    loaded = ctl("print", service)
    if dest.is_symlink():
        raise OSError("Refusing to change a linked login item.")
    current = plistlib.loads(dest.read_bytes()) if dest.exists() else None
    if current is not None and current.get("Label") != LABEL:
        raise OSError("The login file belongs to another application.")
    if action == "status":
        return "enabled" if current == spec and loaded else "repair" if current or loaded else "disabled"
    if action == "disable":
        if loaded and not ctl("bootout", service):
            raise OSError("Could not stop the login item.")
        dest.unlink(missing_ok=True)
        return "disabled"
    if (not getattr(sys, "frozen", False) or ".app/Contents/" not in str(executable)
            or "/AppTranslocation/" in str(executable) or str(executable).startswith("/Volumes/")):
        raise OSError("Move HyprTrack Desktop.app into Applications and reopen it first.")
    if loaded and current == spec:
        return "enabled"
    if loaded and not ctl("bootout", service):
        raise OSError("Could not stop the previous login item.")
    dest.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=dest.parent, delete=False) as file:
        plistlib.dump(spec, file)
    os.replace(file.name, dest)
    if not ctl("bootstrap", domain, str(dest)) or not ctl("print", service):
        raise OSError("Check System Settings > General > Login Items & Extensions, then retry.")
    return "enabled"


def read_focus():
    import AppKit
    import ApplicationServices as AX
    import Quartz
    import objc
    with objc.autorelease_pool():
        # Drain Workspace notifications before asking for the frontmost process.
        AppKit.NSRunLoop.currentRunLoop().runUntilDate_(AppKit.NSDate.dateWithTimeIntervalSinceNow_(0.005))
        session = Quartz.CGSessionCopyCurrentDictionary()
        if (not session or session.get("CGSSessionScreenIsLocked")
                or not session.get("kCGSessionOnConsoleKey", True) or not Quartz.CGDisplayIsActive(Quartz.CGMainDisplayID())):
            return None
        app = AppKit.NSWorkspace.sharedWorkspace().frontmostApplication()
        if not app or app.bundleIdentifier() in ("com.apple.loginwindow", "com.apple.ScreenSaver.Engine"):
            return None
        pid = app.processIdentifier()
        label = str(app.localizedName() or app.bundleIdentifier() or "Unknown")
        title = ""
        # Never prompt or request Screen Recording. Titles are optional.
        if AX.AXIsProcessTrusted():
            element = AX.AXUIElementCreateApplication(pid)
            AX.AXUIElementSetMessagingTimeout(element, 0.2)
            err, win = AX.AXUIElementCopyAttributeValue(element, AX.kAXFocusedWindowAttribute, None)
            if not err and win:
                err, text = AX.AXUIElementCopyAttributeValue(win, AX.kAXTitleAttribute, None)
                if not err and isinstance(text, str):
                    title = str(text[:16384])
        return str(pid), label, title


def listen(tracker, stop, checkpoint_interval, clock):
    previous = time.time()
    deadline = time.monotonic() + checkpoint_interval
    while not stop.is_set():
        window = read_focus()
        now = time.time()
        if now - previous > 5 or now < previous:
            # Do not attribute sleep, fast user switching or a stalled sampling loop.
            tracker.interrupt()
        previous = now
        if window:
            tracker.observe(window[1:], clock.now(), address=window[0])
        else:
            tracker.pause(clock.now())
        if time.monotonic() >= deadline:
            tracker.checkpoint(clock.now())
            deadline = time.monotonic() + checkpoint_interval
        stop.wait(1)


def counters(output):
    rows = csv.reader(output.splitlines())
    headers = [s.strip() for s in next(rows, [])]
    rx = headers.index("bytes_in")
    tx = headers.index("bytes_out")
    result = {}
    for row in rows:
        if len(row) <= max(rx, tx):
            continue
        # nettop -P emits process.pid in the unnamed column before the counters.
        process, _, pid = row[rx-1].strip().rpartition(".")
        if not pid.isdecimal() or not process:
            continue
        result[process[:200], pid] = int(row[rx]), int(row[tx])
    if not result:
        raise ValueError("No process counters")
    return result


def traffic(previous, current):
    pending = defaultdict(lambda: [0, 0])
    for key, (rx, tx) in current.items():
        if key not in previous:
            continue
        before_rx, before_tx = previous[key]
        name = key[0]
        counts = pending[name.casefold()[:200], name, "app"]
        counts[0] += max(0, rx - before_rx)
        counts[1] += max(0, tx - before_tx)
    return pending


def capture(db_path, stop, maintenance):
    from hyprtrack_network import write_samples
    previous = None
    started = 0
    while not stop.is_set():
        maintenance()
        try:
            result = subprocess.run(["/usr/bin/nettop", "-n", "-P", "-x", "-L", "1", "-J",
                                     "bytes_in,bytes_out"], timeout=4, stdout=subprocess.PIPE,
                                    stderr=subprocess.DEVNULL, check=True, text=True, errors="replace")
            current = counters(result.stdout)
        except (OSError, ValueError, subprocess.SubprocessError) as exc:
            raise OSError("macOS process counters unavailable. Screen time can still record.") from exc
        ended = int(time.time())
        if previous is not None and 0 < ended - started <= 15:
            write_samples(db_path, traffic(previous, current), started, ended, timeout=1)
        started, previous = ended, current
        stop.wait(5)
