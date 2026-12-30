"""Isolated KWin Plasma lock/unlock integration test on a private session bus."""

import contextlib
import os
import sqlite3
import subprocess
import sys
import threading
import time
from pathlib import Path

from gi.repository import Gio, GLib

SCREENSAVER_NAME = "org.freedesktop.ScreenSaver"
SCREENSAVER_PATH = "/ScreenSaver"
SCREENSAVER_IFACE = "org.freedesktop.ScreenSaver"
SCREENSAVER_XML = """<node>
  <interface name="org.freedesktop.ScreenSaver">
    <method name="GetActive">
      <arg name="active" type="b" direction="out"/>
    </method>
    <signal name="ActiveChanged">
      <arg name="active" type="b"/>
    </signal>
  </interface>
</node>"""


class MockScreenSaver:
    def __init__(self, locked=False, delay_ms=0):
        self.delay_ms = delay_ms
        self._cond = threading.Condition()
        self.locked = locked
        self.hold_next = False
        self.held = []
        self.calls = []
        self._next_id = 0
        self.bus = Gio.DBusConnection.new_for_address_sync(
            os.environ["DBUS_SESSION_BUS_ADDRESS"],
            Gio.DBusConnectionFlags.AUTHENTICATION_CLIENT | Gio.DBusConnectionFlags.MESSAGE_BUS_CONNECTION,
            None, None,
        )
        reply = self.bus.call_sync(
            "org.freedesktop.DBus",
            "/org/freedesktop/DBus",
            "org.freedesktop.DBus",
            "RequestName",
            GLib.Variant("(su)", (SCREENSAVER_NAME, 4)),
            None,
            Gio.DBusCallFlags.NONE,
            2000,
            None,
        )
        if reply.unpack()[0] != 1:
            raise RuntimeError(f"Could not acquire {SCREENSAVER_NAME} on private bus")
        info = Gio.DBusNodeInfo.new_for_xml(SCREENSAVER_XML)
        self._registration = self.bus.register_object(
            SCREENSAVER_PATH,
            info.interfaces[0],
            self._handle_call,
            None,
            None,
        )
        self._loop = GLib.MainLoop()
        self._thread = threading.Thread(target=self._loop.run, daemon=True)
        self._thread.start()

    def _handle_call(self, _bus, _sender, _path, _iface, method, _params, call):
        if method != "GetActive":
            call.return_dbus_error(
                "org.freedesktop.DBus.Error.UnknownMethod",
                f"Unknown method: {method}",
            )
            return
        with self._cond:
            self._next_id += 1
            call_id = self._next_id
            state = self.locked
            self.calls.append((call_id, time.monotonic(), state))
            if self.hold_next:
                self.hold_next = False
                self.held.append((call_id, call))
                self._cond.notify_all()
                return
            self._cond.notify_all()
        def reply():
            call.return_value(GLib.Variant("(b)", (state,)))
            return GLib.SOURCE_REMOVE
        if self.delay_ms:
            GLib.timeout_add(self.delay_ms, reply)
        else:
            reply()

    def set_locked(self, value: bool, *, notify=True) -> None:
        state = bool(value)
        with self._cond:
            self.locked = state
            self._cond.notify_all()

        def emit():
            with contextlib.suppress(GLib.Error):
                self.bus.emit_signal(
                    None,
                    SCREENSAVER_PATH,
                    SCREENSAVER_IFACE,
                    "ActiveChanged",
                    GLib.Variant("(b)", (state,)),
                )
            return GLib.SOURCE_REMOVE

        if notify:
            GLib.idle_add(emit)

    def arm_hold_next(self) -> int:
        with self._cond:
            self.hold_next = True
            return self._next_id

    def wait_held(self, timeout: float = 10.0) -> int:
        deadline = time.monotonic() + timeout
        with self._cond:
            while not self.held:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    raise AssertionError("Timed out waiting for GetActive call to hold")
                self._cond.wait(remaining)
            return self.held[-1][0]

    def release_held(self, value: bool) -> int:
        state = bool(value)
        with self._cond:
            items = list(self.held)
            self.held.clear()

        def respond():
            for _call_id, call in items:
                call.return_value(GLib.Variant("(b)", (state,)))
            return GLib.SOURCE_REMOVE

        if items:
            GLib.idle_add(respond)
        return len(items)

    def last_call_id(self) -> int:
        with self._cond:
            return self._next_id

    def wait_call(self, predicate, timeout: float = 10.0):
        deadline = time.monotonic() + timeout
        with self._cond:
            while True:
                for entry in self.calls:
                    if predicate(entry):
                        return entry
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    raise AssertionError(
                        f"Timed out waiting for GetActive call (seen={len(self.calls)})"
                    )
                self._cond.wait(remaining)

    def close(self) -> None:
        self.release_held(True)
        with contextlib.suppress(Exception):
            self._loop.quit()
        self._thread.join(timeout=2)
        with contextlib.suppress(GLib.Error):
            self.bus.unregister_object(self._registration)
        self.release_name()
        self.bus.close_sync(None)

    def release_name(self):
        with contextlib.suppress(GLib.Error):
            self.bus.call_sync(
                "org.freedesktop.DBus",
                "/org/freedesktop/DBus",
                "org.freedesktop.DBus",
                "ReleaseName",
                GLib.Variant("(s)", (SCREENSAVER_NAME,)),
                None,
                Gio.DBusCallFlags.NONE,
                1000,
                None,
            )


def read_rows(db_path: Path):
    if not db_path.exists():
        return []
    try:
        with contextlib.closing(sqlite3.connect(db_path, timeout=1.0)) as conn:
            return conn.execute(
                "SELECT id, app_class, window_full, ended_at "
                "FROM activity_samples ORDER BY id"
            ).fetchall()
    except sqlite3.OperationalError:
        return []


def is_fixture_row(row) -> bool:
    return (
        "kdialog" in row[1].lower()
        and "HyprTrackFixture" in row[2]
    )


def wait_db(db_path: Path, predicate, description: str, timeout: float = 10.0):
    deadline = time.monotonic() + timeout
    last_rows = []
    while time.monotonic() < deadline:
        last_rows = read_rows(db_path)
        if predicate(last_rows):
            return last_rows
        time.sleep(0.1)
    raise AssertionError(f"Timed out waiting for {description}; rows={last_rows!r}")


def stop_process(proc: subprocess.Popen | None) -> None:
    if proc is None or proc.poll() is not None:
        return
    proc.terminate()
    try:
        proc.wait(timeout=4)
    except subprocess.TimeoutExpired:
        proc.kill()
        with contextlib.suppress(subprocess.TimeoutExpired):
            proc.wait(timeout=2)


def main() -> int:
    home = Path(os.environ["HOME"])
    collector_dir = home / "collector"
    db_path = home / "test.db"
    collector_log = home / "collector.log"
    kwin_log = home / "kwin.log"

    if not (collector_dir / "hyprtrack-monitor.py").is_file():
        raise RuntimeError(f"Missing copied collector in {collector_dir}")
    if (collector_dir / "hyprtrack_network.py").exists():
        raise RuntimeError("Network worker file must not be copied into temp dir")

    mock = MockScreenSaver()
    wm = None
    client = None
    collector = None
    log_file = None
    wm_log_file = None
    try:
        wm_log_file = kwin_log.open("w+", encoding="utf-8")
        wm = subprocess.Popen(
            ["kwin_wayland", "--virtual", "--no-lockscreen", "--socket", "test-display"],
            stdout=wm_log_file,
            stderr=subprocess.STDOUT,
        )
        socket_path = home / "test-display"
        for _ in range(100):
            if socket_path.exists():
                break
            if wm.poll() is not None:
                raise RuntimeError(f"kwin_wayland exited early with code {wm.returncode}")
            time.sleep(0.1)
        if not socket_path.exists():
            raise RuntimeError("Timed out waiting for KWin Wayland socket")

        env = os.environ.copy()
        env["WAYLAND_DISPLAY"] = "test-display"
        client = subprocess.Popen(
            ["kdialog", "--title", "HyprTrackFixture", "--msgbox", "Test"],
            env=env,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )

        log_file = collector_log.open("w+", encoding="utf-8")
        collector = subprocess.Popen(
            [
                sys.executable,
                "-B",
                str(collector_dir / "hyprtrack-monitor.py"),
                "--backend",
                "plasma",
                "--db",
                str(db_path),
            ],
            env=env,
            stdout=log_file,
            stderr=subprocess.STDOUT,
        )

        # Phase 1: unlocked startup records fixture window after GetActive -> false.
        mock.wait_call(lambda c: c[2] is False, timeout=10.0)
        rows_initial = wait_db(
            db_path,
            lambda rs: any(r[3] is None and is_fixture_row(r) for r in rs),
            "initial unlocked fixture row",
            timeout=10.0,
        )
        print(f"Phase 1 ok: initial rows={rows_initial!r}")

        # Phase 2: hold an unlocked GetActive call, flip to locked, let a newer
        # GetActive(true) clear focus, then release the stale false reply.
        mock.arm_hold_next()
        stale_call_id = mock.wait_held(timeout=10.0)
        # No signal here. The stale reply must be rejected by the script
        # itself, without relying on the collector's second lock guard.
        mock.set_locked(True, notify=False)
        lock_call = mock.wait_call(
            lambda c: c[0] > stale_call_id and c[2] is True,
            timeout=10.0,
        )
        rows_locked = wait_db(
            db_path,
            lambda rs: bool(rs) and all(r[3] is not None for r in rs),
            "all rows closed during lock",
            timeout=10.0,
        )
        count_locked = len(rows_locked)

        released = mock.release_held(False)
        assert released == 1, f"Expected 1 held call, released {released}"
        time.sleep(0.8)
        rows_after_stale = read_rows(db_path)
        assert len(rows_after_stale) == count_locked, (
            f"Stale reply created a row: before={rows_locked!r} after={rows_after_stale!r}"
        )
        assert all(r[3] is not None for r in rows_after_stale), (
            f"Stale reply reopened focus during lock: {rows_after_stale!r}"
        )

        # Confirm another heartbeat while locked still keeps focus empty.
        mock.wait_call(
            lambda c: c[0] > lock_call[0] and c[2] is True,
            timeout=6.0,
        )
        time.sleep(0.4)
        rows_still_locked = read_rows(db_path)
        assert len(rows_still_locked) == count_locked, (
            f"Row recorded while locked: {rows_still_locked!r}"
        )
        assert all(r[3] is not None for r in rows_still_locked), (
            f"Open row present while locked: {rows_still_locked!r}"
        )
        print(
            f"Phase 2 ok: stale call {stale_call_id} ignored, locked call {lock_call[0]}, "
            f"rows={rows_still_locked!r}"
        )

        # Phase 3: unlock resumes recording with a new open fixture row.
        unlock_after_id = mock.last_call_id()
        max_id_locked = max(r[0] for r in rows_still_locked)
        mock.set_locked(False)
        unlock_call = mock.wait_call(
            lambda c: c[0] > unlock_after_id and c[2] is False,
            timeout=6.0,
        )
        rows_unlocked = wait_db(
            db_path,
            lambda rs: any(r[0] > max_id_locked and r[3] is None and is_fixture_row(r) for r in rs),
            "new unlocked fixture row after unlock",
            timeout=6.0,
        )
        print(f"Phase 3 ok: unlock call {unlock_call[0]}, rows={rows_unlocked!r}")

        # A replacement lock service may start unlocked without emitting
        # ActiveChanged(false). A fresh, verified title should still arrive.
        mock.set_locked(True)
        wait_db(db_path, lambda rs: bool(rs) and all(r[3] for r in rs), "lock signal")
        mock.close()
        mock = MockScreenSaver(delay_ms=750)
        last_id = max(r[0] for r in rows_unlocked)
        wait_db(db_path, lambda rs: any(
            r[0] > last_id and r[3] is None and is_fixture_row(r) for r in rs
        ), "focus after service restart")
        mock.delay_ms = 0
        print("Phase 4 ok: resumed after slow ScreenSaver restart")

        # Deliver the old owner's unlocked reply while its replacement is
        # locked. No ActiveChanged signal is emitted across this transition.
        mock.arm_hold_next()
        mock.wait_held()
        previous = mock
        previous.release_name()
        mock = MockScreenSaver(locked=True)
        try:
            closed = wait_db(db_path, lambda rs: bool(rs) and all(r[3] for r in rs), "service loss")
            assert previous.release_held(False) == 1
            time.sleep(1)
            assert read_rows(db_path) == closed, "A stale reply reopened a locked session"
            mock.set_locked(False)
            wait_db(db_path, lambda rs: len(rs) > len(closed) and rs[-1][3] is None, "unlock")
        finally:
            previous.close()
        print("Phase 5 ok: ignored the previous owner's unlocked reply")

        log_text = collector_log.read_text(encoding="utf-8", errors="replace")
        assert "network module unavailable" in log_text, (
            f"Expected network worker to be skipped, got log:\n{log_text}"
        )
        print(f"PASS: total GetActive calls={mock.last_call_id()}")
        return 0
    except BaseException:
        if collector_log.exists():
            print("--- collector.log ---", file=sys.stderr)
            print(collector_log.read_text(encoding="utf-8", errors="replace"), file=sys.stderr)
        if kwin_log.exists():
            print("--- kwin.log (tail) ---", file=sys.stderr)
            lines = kwin_log.read_text(encoding="utf-8", errors="replace").splitlines()
            print("\n".join(lines[-40:]), file=sys.stderr)
        print(f"--- mock calls: {mock.calls!r}", file=sys.stderr)
        print(f"--- db rows: {read_rows(db_path)!r}", file=sys.stderr)
        raise
    finally:
        stop_process(collector)
        stop_process(client)
        stop_process(wm)
        if log_file is not None:
            log_file.close()
        if wm_log_file is not None:
            wm_log_file.close()
        mock.close()


if __name__ == "__main__":
    raise SystemExit(main())
