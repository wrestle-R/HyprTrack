#!/usr/bin/env python3
"""Local end-to-end integration fixture for the default Hyprland collector.
Runs collector/hyprtrack-monitor.py against temp Unix sockets, isolated env, and a stubbed network worker."""
from __future__ import annotations

import contextlib, fcntl, json, select, signal, socket, sqlite3, subprocess, sys, tempfile, threading, time
from datetime import datetime
from pathlib import Path

MONITOR = Path(__file__).resolve().parents[1] / "hyprtrack-monitor.py"
SIGNATURE, TIMEOUT, POLL = "mock-1", 5.0, 0.02

# Stub hyprtrack_network in children so capture helpers are never imported.
BOOTSTRAP = """import importlib.util, sys, types
from pathlib import Path
m, net = Path(sys.argv[1]).resolve(), types.ModuleType("hyprtrack_network")
net.run_network_worker = lambda _db, stop: stop.wait()
sys.modules["hyprtrack_network"] = net
sys.path.insert(0, str(m.parent))
spec = importlib.util.spec_from_file_location("hyprtrack_monitor", m)
mod = importlib.util.module_from_spec(spec)
spec.loader.exec_module(mod)
if sys.argv[2:3] == ["--default-db"]:
    mod.DEFAULT_DATABASE, sys.argv = Path(sys.argv[3]).resolve(), [str(m)]
else:
    sys.argv = [str(m), *sys.argv[2:]]
raise SystemExit(mod.main())
"""


class MockHyprland:
    """Minimal mock of Hyprland's .socket.sock and .socket2.sock."""

    def __init__(self, runtime_dir: Path) -> None:
        sdir = runtime_dir / "hypr" / SIGNATURE
        sdir.mkdir(parents=True)
        self.paths = (sdir / ".socket.sock", sdir / ".socket2.sock")
        self._lock, self._stop = threading.Lock(), threading.Event()
        self.clients, self.active, self.locked = {}, None, False
        self.commands, self.peers, self.event_count = [], [], 0
        self.ctl, self.evt = (socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) for _ in range(2))
        for sock, path in zip((self.ctl, self.evt), self.paths):
            sock.bind(str(path))
            sock.listen(16)
        self._thread = threading.Thread(target=self._serve, daemon=True)
        self._thread.start()

    def set_state(self, *, clients=None, active=None, locked=None, clear=False) -> None:
        norm = lambda a: a.strip().casefold().removeprefix("0x")
        with self._lock:
            if clients is not None:
                self.clients = {norm(c["address"]): dict(c) for c in clients}
            if active is not None:
                self.active = norm(active) if active else None
            if locked is not None:
                self.locked = locked
            if clear:
                self.commands.clear()

    def snapshot(self) -> tuple[int, list[str]]:
        with self._lock:
            return self.event_count, list(self.commands)

    def emit(self, line: str) -> None:
        self.emit_raw((line + "\n").encode("utf-8"))

    def emit_raw(self, payload: bytes) -> None:
        with self._lock:
            alive = []
            for peer in self.peers:
                try:
                    peer.sendall(payload)
                    alive.append(peer)
                except OSError:
                    with contextlib.suppress(OSError):
                        peer.close()
            self.peers = alive

    def _serve(self) -> None:
        while not self._stop.is_set():
            try:
                ready = select.select([self.ctl, self.evt], [], [], 0.05)[0]
            except (OSError, ValueError):
                break
            for sock in ready:
                with contextlib.suppress(OSError):
                    conn, _ = sock.accept()
                    conn.settimeout(0.5)
                    if sock is self.evt:
                        with self._lock:
                            self.peers.append(conn); self.event_count += 1
                    else:
                        with conn:
                            if cmd := conn.recv(4096).decode("utf-8", errors="replace").strip():
                                conn.sendall(self._reply(cmd))

    def _reply(self, cmd: str) -> bytes:
        with self._lock:
            self.commands.append(cmd)
            data = {"j/locked": {"locked": self.locked}, "j/clients": list(self.clients.values()),
                    "j/activewindow": self.clients.get(self.active or "", {})}.get(cmd)
        return json.dumps(data).encode() if data is not None else b"unknown"

    def close(self) -> None:
        self._stop.set()
        with self._lock:
            socks, self.peers = (*self.peers, self.ctl, self.evt), []
        for sock in socks:
            with contextlib.suppress(OSError):
                sock.shutdown(socket.SHUT_RDWR)
            with contextlib.suppress(OSError):
                sock.close()
        self._thread.join(timeout=2.0)
        for path in self.paths:
            path.unlink(missing_ok=True)


def isolated_env(root: Path, **extra: str) -> dict[str, str]:
    for sub in ("home/.config", "home/.local/share", "home/.cache", "run", "bin"):
        (root / sub).mkdir(parents=True, exist_ok=True)
    return {"HOME": str(root / "home"), "XDG_RUNTIME_DIR": str(root / "run"), "PATH": str(root / "bin"),
            "XDG_CONFIG_HOME": str(root / "home/.config"), "XDG_DATA_HOME": str(root / "home/.local/share"),
            "XDG_CACHE_HOME": str(root / "home/.cache"), "HYPRLAND_INSTANCE_SIGNATURE": SIGNATURE,
            "PYTHONDONTWRITEBYTECODE": "1", **extra}


def _cmd(args: list[str]) -> list[str]:
    return [sys.executable, "-B", "-c", BOOTSTRAP, str(MONITOR), *args]


def rows(db_path: Path) -> list[tuple]:
    if not db_path.exists():
        return []
    with contextlib.closing(sqlite3.connect(db_path)) as conn:
        try:
            return conn.execute("SELECT sampled_at, app_class, window_title, window_full, ended_at, last_seen_at FROM activity_samples ORDER BY id").fetchall()
        except sqlite3.OperationalError:
            return []


def wait_until(pred, desc: str, proc: subprocess.Popen[str]) -> None:
    deadline = time.monotonic() + TIMEOUT
    while time.monotonic() < deadline:
        if proc.poll() is not None:
            raise AssertionError(f"Collector exited ({proc.returncode}) for {desc}: {proc.communicate(timeout=2)!r}")
        if pred():
            return
        time.sleep(POLL)
    raise AssertionError(f"Timed out waiting for {desc}")


@contextlib.contextmanager
def child_proc(env: dict[str, str], args: list[str]):
    proc = subprocess.Popen(_cmd(args), env=env, cwd=env["HOME"], stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    try:
        yield proc
    finally:
        if proc.poll() is None:
            proc.kill()
            proc.communicate(timeout=2)


def stop_and_verify(proc: subprocess.Popen[str], db_path: Path, sig: int) -> None:
    proc.send_signal(sig)
    _, stderr = proc.communicate(timeout=10.0)
    assert proc.returncode == 0 and "HyprTrack stopped." in stderr, (proc.returncode, stderr)
    for sampled_at, _, _, _, ended_at, last_seen_at in rows(db_path):
        start = datetime.fromisoformat(sampled_at)
        assert start.utcoffset() and start.utcoffset().total_seconds() == 19800, sampled_at
        assert ended_at and last_seen_at and start <= datetime.fromisoformat(ended_at) == datetime.fromisoformat(last_seen_at)
    with Path(f"{db_path}.lock").open("a+", encoding="utf-8") as handle:
        fcntl.flock(handle.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
        fcntl.flock(handle.fileno(), fcntl.LOCK_UN)


def main() -> int:
    with tempfile.TemporaryDirectory(prefix="ht-") as tmp:
        root = Path(tmp)
        comp = MockHyprland(root / "run")
        try:
            env = isolated_env(root)
            competing = isolated_env(root, XDG_CURRENT_DESKTOP="ubuntu:GNOME", XDG_SESSION_TYPE="x11",
                                     SWAYSOCK=str(root / "run/sway.sock"), NIRI_SOCKET=str(root / "run/niri.sock"),
                                     WAYLAND_DISPLAY="wayland-mock", DISPLAY=":99")
            secret = "Synthetic-Private-Title-Do-Not-Print"
            comp.set_state(clients=[{"address": "0x111", "class": "kitty", "title": secret}], active="0x111")
            diag_db, once_db, events_db, lock_db = (root / f"{n}.db" for n in ("diag", "once", "events", "lock"))
            res = subprocess.run(_cmd(["--diagnose", "--db", str(diag_db)]), env=competing, cwd=competing["HOME"], capture_output=True, text=True, timeout=10)
            assert res.returncode == 0 and "Backend: hyprland" in res.stdout and "Focus available." in res.stdout
            assert secret not in res.stdout + res.stderr and not diag_db.exists()
            res = subprocess.run(_cmd(["--once", "--db", str(once_db)]), env=competing, cwd=competing["HOME"], capture_output=True, text=True, timeout=10)
            assert res.returncode == 0 and [r[1:4] for r in rows(once_db)] == [("kitty", "Terminal", secret)]

            # Active window events, split UTF-8 title update, pause, and SIGTERM.
            comp.set_state(clients=[{"address": "0x111", "class": "kitty", "title": "Initial Shell"},
                                    {"address": "0x222", "class": "zen", "title": "Old Doc — Zen Browser"}],
                           active="0x111", locked=False, clear=True)
            seen = comp.snapshot()[0]
            with child_proc(env, ["--db", str(events_db)]) as proc:
                wait_until(lambda: comp.snapshot()[0] > seen and len(rows(events_db)) == 1, "bootstrap", proc)
                comp.emit("activewindowv2>>0x222")
                wait_until(lambda: len(rows(events_db)) == 2, "zen switch", proc)
                raw = "windowtitlev2>>222,नमस्ते - Docs — Zen Browser\n".encode("utf-8")
                split = raw.index(b"\xe0\xa4\xa8") + 2
                comp.emit_raw(raw[:split]); time.sleep(0.03); comp.emit_raw(raw[split:])
                wait_until(lambda: len(rows(events_db)) == 3, "UTF-8 title", proc)
                comp.emit("activewindowv2>>")
                wait_until(lambda: rows(events_db)[2][4] is not None, "empty focus pause", proc)
                comp.emit("activewindowv2>>0x111")
                wait_until(lambda: len(rows(events_db)) == 4 and rows(events_db)[3][4] is None, "refocus", proc)
                stop_and_verify(proc, events_db, signal.SIGTERM)
            assert [r[1:4] for r in rows(events_db)] == [
                ("kitty", "Terminal", "Initial Shell"), ("zen", "Old Doc", "Old Doc — Zen Browser"),
                ("zen", "Docs", "नमस्ते - Docs — Zen Browser"), ("kitty", "Terminal", "Initial Shell")]

            # Locked startup under zero-arg default CLI waits for unlock, then SIGINT.
            comp.set_state(clients=[{"address": "0x111", "class": "kitty", "title": "After Unlock"}], active="0x111", locked=True, clear=True)
            seen = comp.snapshot()[0]
            with child_proc(env, ["--default-db", str(lock_db)]) as proc:
                wait_until(lambda: comp.snapshot()[0] > seen and "j/locked" in comp.snapshot()[1], "locked probe", proc)
                assert not {"j/clients", "j/activewindow"}.intersection(comp.snapshot()[1]) and not rows(lock_db)
                comp.set_state(locked=False)
                comp.emit("activewindowv2>>0x111")
                wait_until(lambda: len(rows(lock_db)) == 1, "post-unlock row", proc)
                stop_and_verify(proc, lock_db, signal.SIGINT)
            assert [r[1:4] for r in rows(lock_db)] == [("kitty", "Terminal", "After Unlock")]
        finally:
            comp.close()
    assert not root.exists(), f"Temp directory not cleaned up: {root}"
    print("PASS: Hyprland integration (auto-select, UTF-8 events, lock/unlock, SIGTERM/SIGINT, cleanup)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
