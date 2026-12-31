#!/usr/bin/env python3

import contextlib
import json
import os
import re
import signal
import socket
import sqlite3
import subprocess
import sys
import time
from collections import namedtuple
from datetime import datetime, timedelta, timezone
from pathlib import Path
from threading import Event, Thread


if sys.platform == "win32":
    import msvcrt
    DEFAULT_DATABASE = Path(os.environ["LOCALAPPDATA"]) / "com.hyprtrack.desktop" / "hyprtrack.db"
else:
    import fcntl
    DEFAULT_DATABASE = (Path.home() / "Library/Application Support/com.hyprtrack.desktop/hyprtrack.db"
                        if sys.platform == "darwin" else Path(__file__).resolve().with_name("hyprtrack.db"))

CHECKPOINT_INTERVAL = 15
MAX_RECONNECT_DELAY = 5.0
SUSPEND_GAP_SECONDS = 5.0
HYPRCTL_TIMEOUT = 5
MAX_EVENT_LINE_BYTES = 2**20
IST = timezone(timedelta(hours=5, minutes=30), name="IST")
APP_LABELS = {
    "code": "VS Code",
    "code-oss": "VS Code",
    "com.microsoft.vscode": "VS Code",
    "vscode": "VS Code",
    "visual studio code": "VS Code",
    "kitty": "Terminal",
    "com.stremio.stremio": "Stremio",
    "tauri": "HyprTrack Desktop App",
    "hyprtrack-desktop": "HyprTrack Desktop App",
}
ZEN_SERVICES = {
    "chatgpt": "ChatGPT",
    "claude": "Claude",
    "github": "GitHub",
    "leetcode": "LeetCode",
    "vercel": "Vercel",
    "whatsapp": "WhatsApp",
    "x.com": "X",
    "youtube": "YouTube",
}
GITHUB_REPOSITORY_TITLE = re.compile(
    r"^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$"
)
PERSONAL_WEBSITE_TITLES = {
    "home | blogs",
    "running out of excuses",
    "russel daniel paul",
}
BROWSER_SUFFIXES = {
    "zen": (" — Zen Browser",),
    "brave": (" - Brave",),
    "brave-browser": (" - Brave",),
    "brave-origin": (" - Brave Origin",),
    "brave-origin-nightly": (" - Brave Origin",),
}
BROWSER_CLASSES = frozenset(BROWSER_SUFFIXES)


def database_busy(error: sqlite3.OperationalError) -> bool:
    code = getattr(error, "sqlite_errorcode", None)
    if code is not None:
        return (code & 0xFF) in (sqlite3.SQLITE_BUSY, sqlite3.SQLITE_LOCKED)
    # Python 3.10 exposes only SQLite's message.
    return str(error).partition(":")[0] in (
        "database is locked", "database table is locked", "database schema is locked"
    )


WindowInfo = namedtuple("WindowInfo", "address app_class title")
ActiveWindowResult = namedtuple("ActiveWindowResult", "status window", defaults=(None,))
TRACKED_EVENTS = (b"activewindowv2>>", b"windowtitlev2>>", b"openwindow>>", b"closewindow>>")


def normalize_address(address: str) -> str:
    normalized = address.strip().casefold()
    return normalized[2:] if normalized.startswith("0x") else normalized


def initialize_database(db_path: Path) -> None:
    db_path.parent.mkdir(parents=True, exist_ok=True)
    with contextlib.closing(sqlite3.connect(db_path)) as connection:
        connection.execute(
            """
            CREATE TABLE IF NOT EXISTS activity_samples (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                sampled_at TEXT NOT NULL,
                app_class TEXT NOT NULL,
                window_title TEXT NOT NULL,
                window_full TEXT NOT NULL,
                ended_at TEXT,
                last_seen_at TEXT,
                window_address TEXT
            )
            """
        )
        columns = {
            row[1]
            for row in connection.execute(
                "PRAGMA table_info(activity_samples)"
            )
        }
        if "window_full" not in columns:
            connection.execute(
                "ALTER TABLE activity_samples "
                "ADD COLUMN window_full TEXT NOT NULL DEFAULT ''"
            )
        if "ended_at" not in columns:
            connection.execute(
                "ALTER TABLE activity_samples ADD COLUMN ended_at TEXT"
            )
        if "last_seen_at" not in columns:
            connection.execute(
                "ALTER TABLE activity_samples ADD COLUMN last_seen_at TEXT"
            )
        if "window_address" not in columns:
            connection.execute(
                "ALTER TABLE activity_samples ADD COLUMN window_address TEXT"
            )
        # Compaction also runs on collector-only installs, before the desktop
        # has created its start-time index.
        connection.execute(
            "CREATE INDEX IF NOT EXISTS activity_samples_by_start ON activity_samples(sampled_at)"
        )
        # The sidebar needs intervals overlapping its week, including long
        # sessions that started earlier. Checkpoints only change last_seen_at.
        connection.execute(
            "CREATE INDEX IF NOT EXISTS activity_samples_by_end ON activity_samples(ended_at)"
        )
        connection.commit()


def window_snapshot(command: str) -> object:
    # The event listener knows the session socket. Standalone --once can
    # also run outside a session with a hyprctl wrapper on PATH.
    try:
        path = hyprland_event_socket_path().with_name(".socket.sock")
    except OSError:
        result = subprocess.run(
            ["hyprctl", command, "-j"], capture_output=True, text=True,
            check=True, timeout=HYPRCTL_TIMEOUT,
        )
        return json.loads(result.stdout)
    deadline = time.monotonic() + HYPRCTL_TIMEOUT
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as control:
        control.settimeout(HYPRCTL_TIMEOUT)
        control.connect(str(path))
        control.sendall(f"j/{command}".encode("ascii"))
        # Keep the same overall timeout as the CLI, even for split replies.
        reply = bytearray()
        while True:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise TimeoutError("Hyprland snapshot timed out")
            control.settimeout(remaining)
            chunk = control.recv(65536)
            if not chunk:
                return json.loads(reply)
            reply.extend(chunk)


def query_active_window() -> ActiveWindowResult:
    try:
        window = window_snapshot("activewindow")
    except OSError as error:
        print(f"HyprTrack: could not query active window: {error}", file=sys.stderr)
        return ActiveWindowResult("error")
    except subprocess.TimeoutExpired:
        print("HyprTrack: hyprctl timed out.", file=sys.stderr)
        return ActiveWindowResult("error")
    except subprocess.CalledProcessError as error:
        detail = (error.stderr or "").strip()
        message = f"HyprTrack: hyprctl failed with exit code {error.returncode}."
        if detail:
            message = f"{message} {detail}"
        print(message, file=sys.stderr)
        return ActiveWindowResult("error")
    except (json.JSONDecodeError, UnicodeDecodeError, TypeError):
        print("HyprTrack: invalid JSON for active window.", file=sys.stderr)
        return ActiveWindowResult("error")

    if not isinstance(window, dict):
        print("HyprTrack: invalid active window object.", file=sys.stderr)
        return ActiveWindowResult("error")

    app_class = window.get("class")
    window_title = window.get("title")
    address = window.get("address", "")
    if not app_class and not window_title:
        print("HyprTrack: no active window was reported.", file=sys.stderr)
        return ActiveWindowResult("none")
    if not isinstance(app_class, str) or not app_class.strip():
        print("HyprTrack: active window class was invalid.", file=sys.stderr)
        return ActiveWindowResult("error")
    if not isinstance(window_title, str):
        print("HyprTrack: active window title was invalid.", file=sys.stderr)
        return ActiveWindowResult("error")

    return ActiveWindowResult(
        "active",
        WindowInfo(
            normalize_address(address) if isinstance(address, str) else "",
            app_class,
            window_title,
        ),
    )


def get_active_window() -> tuple[str, str] | None:
    result = query_active_window()
    if result.status != "active" or result.window is None:
        return None
    return result.window.app_class, result.window.title


def query_clients() -> dict[str, WindowInfo]:
    try:
        clients = window_snapshot("clients")
    except (OSError, subprocess.SubprocessError) as error:
        print(f"HyprTrack: could not query clients: {error}", file=sys.stderr)
        return {}
    except (json.JSONDecodeError, UnicodeDecodeError, TypeError):
        print("HyprTrack: invalid clients JSON.", file=sys.stderr)
        return {}
    if not isinstance(clients, list):
        print("HyprTrack: invalid client list.", file=sys.stderr)
        return {}

    windows: dict[str, WindowInfo] = {}
    for client in clients:
        if not isinstance(client, dict):
            continue
        address = client.get("address")
        app_class = client.get("class")
        title = client.get("title")
        if (
            not isinstance(address, str)
            or not normalize_address(address)
            or not isinstance(app_class, str)
            or not app_class.strip()
            or not isinstance(title, str)
        ):
            continue
        normalized_address = normalize_address(address)
        windows[normalized_address] = WindowInfo(
            normalized_address,
            app_class,
            title,
        )
    return windows


def normalize_window_title(app_class: str, window_title: str) -> str:
    normalized_class = app_class.strip()
    class_key = normalized_class.casefold()
    if class_key not in BROWSER_SUFFIXES:
        return APP_LABELS.get(
            class_key,
            normalized_class,
        )

    title_without_browser = window_title.strip()
    for suffix in BROWSER_SUFFIXES[class_key]:
        if title_without_browser.endswith(suffix):
            title_without_browser = title_without_browser[: -len(suffix)].strip()
            break

    folded_title = title_without_browser.casefold()
    if folded_title in PERSONAL_WEBSITE_TITLES:
        return "Personal Websites"

    if (
        folded_title == "x"
        or folded_title.startswith("x ")
        or folded_title.endswith(" on x:")
        or " on x: " in folded_title
    ):
        return "X"

    for marker, label in ZEN_SERVICES.items():
        if marker in folded_title:
            return label

    if GITHUB_REPOSITORY_TITLE.fullmatch(title_without_browser):
        return "GitHub"

    repository_context = title_without_browser.rsplit(" · ", 1)
    if len(repository_context) == 2 and GITHUB_REPOSITORY_TITLE.fullmatch(repository_context[1]):
        return "GitHub"

    if " - " in title_without_browser:
        service = title_without_browser.rsplit(" - ", 1)[1].strip()
        if service:
            return service

    if (
        title_without_browser
        and not title_without_browser.startswith("(")
        and " - " not in title_without_browser
        and " | " not in title_without_browser
        and " · " not in title_without_browser
        and len(title_without_browser.split()) >= 3
    ):
        return "ChatGPT"

    return title_without_browser or "Zen"


def record_sample(db_path: Path, capture=None) -> bool:
    initialize_database(db_path)
    active_window = (capture or get_active_window)()
    if active_window is None:
        return False

    app_class, window_full = active_window
    window_title = normalize_window_title(app_class, window_full)
    sampled_at = datetime.now(IST).isoformat(timespec="seconds")

    with contextlib.closing(sqlite3.connect(db_path)) as connection:
        connection.execute(
            """
            INSERT INTO activity_samples (
                sampled_at,
                app_class,
                window_title,
                window_full
            )
            VALUES (?, ?, ?, ?)
            """,
            (sampled_at, app_class, window_title, window_full),
        )
        connection.commit()

    return True


def recover_interrupted_activity(db_path: Path) -> int:
    initialize_database(db_path)
    with contextlib.closing(sqlite3.connect(db_path)) as connection:
        cursor = connection.execute(
            """
            UPDATE activity_samples
            SET ended_at = last_seen_at
            WHERE ended_at IS NULL
              AND last_seen_at IS NOT NULL
            """
        )
        connection.commit()
        return cursor.rowcount


class ActivityTracker:
    def __init__(self, db_path: Path, *, cache_writes: bool = False):
        self.db_path = db_path
        self._cache_writes = cache_writes
        self._writer: sqlite3.Connection | None = None
        self._batch_active = False
        self._batch_connection: sqlite3.Connection | None = None
        self._batch_keep = False
        self._batch_snapshot: tuple[int | None, tuple[str, str, str] | None] | None = None
        self.current_id: int | None = None
        self.current_window: tuple[str, str, str] | None = None
        initialize_database(db_path)

    def _open_writer(self, *, cache: bool) -> sqlite3.Connection:
        connection = self._writer
        self._writer = None
        if connection is None:
            connection = sqlite3.connect(self.db_path)
            if cache and self._cache_writes:
                try:
                    connection.execute("PRAGMA cache_size=-128")
                except BaseException:
                    connection.close()
                    raise
        return connection

    def _rollback_and_close(self, connection: sqlite3.Connection) -> None:
        try:
            if connection.in_transaction:
                with contextlib.suppress(sqlite3.Error):
                    connection.rollback()
        finally:
            connection.close()

    def _finish_batch(self, *, commit: bool, keep: bool) -> None:
        connection = self._batch_connection
        snapshot = self._batch_snapshot
        should_keep = keep and self._batch_keep and self._cache_writes
        self._batch_connection = None
        self._batch_keep = False
        self._batch_snapshot = None
        if connection is None:
            return
        if not commit:
            self._rollback_and_close(connection)
            if snapshot is not None:
                self.current_id, self.current_window = snapshot
            return
        try:
            connection.commit()
        except BaseException:
            self._rollback_and_close(connection)
            if snapshot is not None:
                self.current_id, self.current_window = snapshot
            raise
        if should_keep:
            self._writer = connection
        else:
            connection.close()

    def flush_batch(self) -> None:
        """Commit any pending batched writes and release the DB handle."""
        if not self._batch_active:
            return
        try:
            self._finish_batch(commit=True, keep=False)
        finally:
            # Re-anchor rollback state for any later writes in the same batch().
            self._batch_snapshot = (self.current_id, self.current_window)

    @contextlib.contextmanager
    def batch(self):
        """Commit contiguous activity updates from one read as a single transaction."""
        if self._batch_active:
            raise RuntimeError("ActivityTracker batch is already active.")
        self._batch_active = True
        self._batch_connection = None
        self._batch_keep = False
        self._batch_snapshot = (self.current_id, self.current_window)
        try:
            yield self
            self._finish_batch(commit=True, keep=True)
        except BaseException:
            self._finish_batch(commit=False, keep=False)
            raise
        finally:
            self._batch_active = False
            self._batch_connection = None
            self._batch_keep = False
            self._batch_snapshot = None

    @contextlib.contextmanager
    def _transaction(self, *, keep: bool = False):
        if self._batch_active:
            if self._batch_connection is None:
                connection = self._open_writer(cache=True)
                try:
                    connection.execute("BEGIN IMMEDIATE")
                except BaseException:
                    self._rollback_and_close(connection)
                    raise
                self._batch_connection = connection
            self._batch_keep = keep
            yield self._batch_connection
            return
        # Cache prepared statements during a burst of window changes, never
        # an open transaction. Checkpoints, pauses and errors close the handle.
        connection = self._open_writer(cache=keep)
        try:
            with connection:
                yield connection
            if keep and self._cache_writes:
                self._writer = connection
        finally:
            if self._writer is None:
                self._rollback_and_close(connection)

    @property
    def current_app_class(self) -> str | None:
        return self.current_window[1] if self.current_window else None

    def observe(
        self,
        window: tuple[str, str],
        observed_at: str,
        *,
        address: str = "",
    ) -> str:
        app_class, window_full = window
        identity = (
            normalize_address(address),
            app_class,
            window_full,
        )
        if identity == self.current_window:
            return "unchanged"

        window_title = normalize_window_title(app_class, window_full)
        with self._transaction(keep=True) as connection:
            if self.current_id is not None:
                connection.execute(
                    """
                    UPDATE activity_samples
                    SET ended_at = ?, last_seen_at = ?
                    WHERE id = ? AND ended_at IS NULL
                    """,
                    (observed_at, observed_at, self.current_id),
                )
            cursor = connection.execute(
                """
                INSERT INTO activity_samples (
                    sampled_at,
                    app_class,
                    window_title,
                    window_full,
                    ended_at,
                    last_seen_at,
                    window_address
                )
                VALUES (?, ?, ?, ?, NULL, ?, ?)
                """,
                (
                    observed_at,
                    app_class,
                    window_title,
                    window_full,
                    observed_at,
                    identity[0] or None,
                ),
            )

        action = "changed" if self.current_id is not None else "started"
        self.current_id = cursor.lastrowid
        self.current_window = identity
        return action

    def checkpoint(self, observed_at: str) -> bool:
        if self._batch_active:
            raise RuntimeError("Cannot checkpoint during an active batch.")
        if self.current_id is None:
            return False
        with self._transaction() as connection:
            cursor = connection.execute(
                """
                UPDATE activity_samples
                SET last_seen_at = ?
                WHERE id = ? AND ended_at IS NULL
                """,
                (observed_at, self.current_id),
            )
            return cursor.rowcount == 1

    def pause(self, observed_at: str) -> bool:
        if self.current_id is None:
            return False
        with self._transaction() as connection:
            cursor = connection.execute(
                """
                UPDATE activity_samples
                SET ended_at = ?, last_seen_at = ?
                WHERE id = ? AND ended_at IS NULL
                """,
                (observed_at, observed_at, self.current_id),
            )
        self.current_id = None
        self.current_window = None
        return cursor.rowcount == 1

    def close(self, observed_at: str) -> bool:
        return self.pause(observed_at)

    def interrupt(self) -> bool:
        if self._batch_active:
            raise RuntimeError("Cannot interrupt during an active batch.")
        if self.current_id is None:
            return False
        with self._transaction() as connection:
            cursor = connection.execute(
                """
                UPDATE activity_samples
                SET ended_at = last_seen_at
                WHERE id = ?
                  AND ended_at IS NULL
                  AND last_seen_at IS NOT NULL
                """,
                (self.current_id,),
            )
        self.current_id = None
        self.current_window = None
        return cursor.rowcount == 1


def now_ist() -> str:
    return datetime.now(IST).isoformat(timespec="milliseconds")


class EventClock:
    def __init__(self):
        self.last: datetime | None = None

    def now(self) -> str:
        current = datetime.now(IST)
        if self.last is not None and current <= self.last:
            current = self.last + timedelta(milliseconds=1)
        self.last = current
        return current.isoformat(timespec="milliseconds")


class EventProcessor:
    def __init__(
        self,
        tracker: ActivityTracker,
        windows: dict[str, WindowInfo],
        recover_active=None,
    ):
        self.tracker = tracker
        self.windows = {
            normalize_address(address): window
            for address, window in windows.items()
        }
        self.active_address: str | None = None
        self.snapshot_pending = False
        self.recover_active = recover_active

    @property
    def needs_focus_snapshot(self) -> bool:
        return self.snapshot_pending or (
            self.active_address is not None and self.active_address not in self.windows
        )

    def _observe(self, window: WindowInfo, observed_at: str) -> str:
        self.windows[window.address] = window
        self.active_address = window.address
        return self.tracker.observe(
            (window.app_class, window.title),
            observed_at,
            address=window.address,
        )

    def bootstrap(
        self,
        active: ActiveWindowResult,
        observed_at: str,
    ) -> None:
        self.snapshot_pending = active.status == "error"
        if active.status == "none":
            self.active_address = None
            self.tracker.pause(observed_at)
        elif active.status == "active" and active.window is not None:
            self._observe(active.window, observed_at)

    def handle(self, event_line: str, observed_at: str) -> str | None:
        event_name, separator, data = event_line.partition(">>")
        if not separator:
            return None

        if event_name == "activewindowv2":
            self.snapshot_pending = False
            address = normalize_address(data)
            if not address:
                self.active_address = None
                self.tracker.pause(observed_at)
                return "paused"
            window = self.windows.get(address)
            if window is None and self.recover_active is not None:
                window = self.recover_active(address)
            if window is None:
                self.active_address = address
                self.tracker.pause(observed_at)
                return "paused"
            return self._observe(window, observed_at)

        if event_name == "windowtitlev2":
            address_text, title_separator, title = data.partition(",")
            if not title_separator:
                return None
            address = normalize_address(address_text)
            window = self.windows.get(address)
            if window is None:
                return None
            updated = WindowInfo(address, window.app_class, title)
            self.windows[address] = updated
            if (
                address == self.active_address
                and window.app_class.casefold() in BROWSER_CLASSES
            ):
                return self._observe(updated, observed_at)
            return None

        if event_name == "openwindow":
            parts = data.split(",", 3)
            if len(parts) != 4:
                return None
            address = normalize_address(parts[0])
            app_class = parts[2]
            if address and app_class:
                window = WindowInfo(address, app_class, parts[3])
                if address == self.active_address and address not in self.windows:
                    return self._observe(window, observed_at)
                self.windows[address] = window
            return None

        if event_name == "closewindow":
            address = normalize_address(data)
            self.windows.pop(address, None)
            if address == self.active_address:
                self.active_address = None
                self.tracker.pause(observed_at)
                return "paused"
        return None


@contextlib.contextmanager
def instance_lock(db_path: Path):
    lock_path = Path(f"{db_path}.lock")
    lock_path.parent.mkdir(parents=True, exist_ok=True)
    lock_file = lock_path.open("a+", encoding="utf-8")
    try:
        try:
            if sys.platform == "win32":
                lock_file.seek(0)
                msvcrt.locking(lock_file.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                fcntl.flock(lock_file.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
        except (BlockingIOError, PermissionError) as error:
            raise OSError(
                f"HyprTrack is already running for {db_path}."
            ) from error
        yield
    finally:
        if sys.platform != "win32":
            with contextlib.suppress(OSError):
                fcntl.flock(lock_file.fileno(), fcntl.LOCK_UN)
        lock_file.close()


def suspension_detected(
    *,
    previous_wall: float,
    current_wall: float,
    previous_monotonic: float,
    current_monotonic: float,
) -> bool:
    wall_elapsed = current_wall - previous_wall
    monotonic_elapsed = current_monotonic - previous_monotonic
    return wall_elapsed - monotonic_elapsed >= SUSPEND_GAP_SECONDS


def hyprland_event_socket_path() -> Path:
    runtime_dir = os.environ.get("XDG_RUNTIME_DIR")
    signature = os.environ.get("HYPRLAND_INSTANCE_SIGNATURE")
    if not runtime_dir or not signature:
        raise OSError("Hyprland session environment is unavailable.")
    return Path(runtime_dir) / "hypr" / signature / ".socket2.sock"


def session_locked() -> bool:
    # A locked compositor can still expose the previously focused client.
    # Use the control socket directly so a locked startup needs no poll process.
    path = hyprland_event_socket_path().with_name(".socket.sock")
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as control:
        control.settimeout(1.0)
        control.connect(str(path))
        control.sendall(b"j/locked")
        try:
            with control.makefile("rb") as reply:
                state = json.load(reply)
        except (json.JSONDecodeError, UnicodeDecodeError):
            # Older compositors return plain text for unsupported commands.
            return False
    return isinstance(state, dict) and state.get("locked") is True


def recover_active_window(address: str) -> WindowInfo | None:
    normalized_address = normalize_address(address)
    active = query_active_window()
    if (
        active.status == "active"
        and active.window is not None
        and active.window.address == normalized_address
    ):
        return active.window
    return query_clients().get(normalized_address)


class CollectorStop(Event):
    """Let shutdown interrupt an idle socket without a one-second polling timer."""

    reader: socket.socket | None = None

    def set(self):
        super().set()
        reader = self.reader
        if reader is not None:
            with contextlib.suppress(OSError):
                reader.shutdown(socket.SHUT_RD)


def listen_for_events(
    tracker: ActivityTracker,
    stop_event: CollectorStop,
    checkpoint_interval: int,
    clock: EventClock,
) -> None:
    event_socket = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    event_socket.settimeout(1.0)
    try:
        event_socket.connect(str(hyprland_event_socket_path()))
        stop_event.reader = event_socket
        if session_locked():
            # The network thread continues independently. Ignore stale focus
            # until unlock, then reconnect to take a fresh client snapshot.
            deadline = time.monotonic() + checkpoint_interval
            while not stop_event.is_set():
                event_socket.settimeout(max(0.01, deadline - time.monotonic()))
                try:
                    events = event_socket.recv(65536)
                except socket.timeout:
                    events = None
                if stop_event.is_set():
                    return
                if events == b"":
                    raise ConnectionError("Hyprland event socket disconnected.")
                if time.monotonic() >= deadline or (events and b"activewindowv2>>" in events):
                    if not session_locked():
                        return
                    deadline = time.monotonic() + checkpoint_interval
            return
        def recover_active(address: str) -> WindowInfo | None:
            # Never hold a SQLite write lock across blocking compositor IPC.
            tracker.flush_batch()
            return recover_active_window(address)

        processor = EventProcessor(
            tracker,
            query_clients(),
            recover_active=recover_active,
        )
        processor.bootstrap(query_active_window(), clock.now())
        buffer = b""
        next_checkpoint = time.monotonic() + checkpoint_interval
        previous_wall = time.time()
        previous_boot = time.clock_gettime(time.CLOCK_BOOTTIME)
        previous_monotonic = time.monotonic()

        while not stop_event.is_set():
            now = time.monotonic()
            timeout = max(0.01, next_checkpoint - now)
            event_socket.settimeout(timeout)

            try:
                payload = event_socket.recv(65536)
            except socket.timeout:
                payload = None

            current_wall = time.time()
            current_boot = time.clock_gettime(time.CLOCK_BOOTTIME)
            current_monotonic = time.monotonic()
            suspended = current_boot - previous_boot - (current_monotonic - previous_monotonic)
            if suspended >= SUSPEND_GAP_SECONDS or suspension_detected(
                previous_wall=previous_wall,
                current_wall=current_wall,
                previous_monotonic=previous_monotonic,
                current_monotonic=current_monotonic,
            ):
                # Reconnect before taking a new snapshot. Queued events from
                # before suspend must not override the current active window.
                tracker.interrupt()
                return
            previous_wall = current_wall
            previous_boot = current_boot
            previous_monotonic = current_monotonic

            if stop_event.is_set():
                return
            if payload == b"":
                raise ConnectionError("Hyprland event socket disconnected.")
            if payload:
                lines = (buffer + payload).split(b"\n")
                buffer = lines.pop()
                if len(buffer) > MAX_EVENT_LINE_BYTES:
                    raise OSError("Hyprland sent an oversized event.")
                with tracker.batch():
                    for line in lines:
                        if len(line) > MAX_EVENT_LINE_BYTES:
                            tracker.flush_batch()
                            raise OSError("Hyprland sent an oversized event.")
                        # Ignore workspace, layout and legacy duplicate events before
                        # decoding titles or advancing the activity clock.
                        if line.startswith(TRACKED_EVENTS):
                            processor.handle(line.decode("utf-8", errors="replace"), clock.now())

            now = time.monotonic()
            if now >= next_checkpoint:
                if processor.needs_focus_snapshot:
                    processor.bootstrap(query_active_window(), clock.now())
                tracker.checkpoint(clock.now())
                next_checkpoint = now + checkpoint_interval
    except OSError:
        tracker.interrupt()
        raise
    finally:
        stop_event.reader = None
        event_socket.close()


def _run(
    db_path: Path,
    checkpoint_interval: int = CHECKPOINT_INTERVAL,
    backend: str = "hyprland",
    windows_event=None,
) -> None:
    recover_interrupted_activity(db_path)
    tracker = ActivityTracker(db_path, cache_writes=True)
    clock = EventClock()
    stop_event = CollectorStop()
    previous_handlers: dict[int, object] = {}

    def request_stop(_signum, _frame) -> None:
        stop_event.set()

    for signum in (signal.SIGINT, signal.SIGTERM):
        previous_handlers[signum] = signal.getsignal(signum)
        signal.signal(signum, request_stop)

    network_worker = None
    try:
        from hyprtrack_network import run_network_worker

        def collect_network():
            # Linux niceness is per thread. Only the network worker and its
            # capture child yield priority when the desktop is busy.
            with contextlib.suppress(OSError):
                if sys.platform.startswith("linux"):
                    os.nice(4)
            run_network_worker(db_path, stop_event)

        network_worker = Thread(
            target=collect_network,
            name="hyprtrack-network", daemon=True,
        )
        network_worker.start()
    except (ImportError, SyntaxError):
        print("HyprTrack: network module unavailable; screen time is still recording.", file=sys.stderr)

    try:
        reconnect_delay = 0.25
        checkpoint_interrupted = False
        while not stop_event.is_set():
            try:
                if checkpoint_interrupted:
                    tracker.interrupt()
                    checkpoint_interrupted = False
                if backend == "windows":
                    import windows_recorder
                    windows_recorder.listen(tracker, stop_event, checkpoint_interval, clock, windows_event)
                elif backend == "macos":
                    import macos
                    macos.listen(tracker, stop_event, checkpoint_interval, clock)
                elif backend == "hyprland":
                    listen_for_events(tracker, stop_event, checkpoint_interval, clock)
                else:
                    from linux_focus import listen
                    listen(backend, tracker, stop_event, checkpoint_interval, clock)
                reconnect_delay = 0.25
            except (OSError, sqlite3.OperationalError) as error:
                if isinstance(error, sqlite3.OperationalError):
                    if not database_busy(error):
                        raise
                    checkpoint_interrupted = True
                    message = f"database is busy: {error}"
                else:
                    message = f"{backend} capture unavailable: {error}"
                if stop_event.is_set():
                    break
                print(f"HyprTrack: {message}", file=sys.stderr)
                stop_event.wait(reconnect_delay)
                reconnect_delay = min(
                    reconnect_delay * 2,
                    MAX_RECONNECT_DELAY,
                )
    finally:
        stop_event.set()
        try:
            if checkpoint_interrupted:
                tracker.interrupt()
            else:
                tracker.close(clock.now())
        finally:
            if network_worker is not None:
                network_worker.join(timeout=10)
            for signum, handler in previous_handlers.items():
                signal.signal(signum, handler)
        print("HyprTrack stopped.", file=sys.stderr)


def run(
    db_path: Path,
    checkpoint_interval: int = CHECKPOINT_INTERVAL,
    backend: str = "hyprland",
) -> None:
    with instance_lock(db_path):
        if backend == "windows":
            from windows_recorder import recorder_event
            with recorder_event() as event:
                _run(db_path, checkpoint_interval, backend, event)
        else:
            _run(db_path, checkpoint_interval, backend)


def parse_args():
    import argparse
    from linux_focus import BACKENDS

    parser = argparse.ArgumentParser(
        description="Record active desktop windows in the HyprTrack SQLite database."
    )
    parser.add_argument(
        "--db",
        type=Path,
        default=DEFAULT_DATABASE,
        help="SQLite database path (default: hyprtrack.db next to this script)",
    )
    parser.add_argument(
        "--once",
        action="store_true",
        help="Record one sample and exit.",
    )
    if sys.platform == "win32":
        parser.add_argument("--login", choices=("enable", "disable", "status", "stop", "resume", "traffic"))
        parser.set_defaults(backend="windows")
    elif sys.platform == "darwin":
        parser.add_argument("--login", choices=("enable", "disable", "status"))
        parser.set_defaults(backend="macos")
    else:
        parser.add_argument("--backend", choices=("auto", *BACKENDS), default="auto")
    parser.add_argument("--diagnose", action="store_true", help="Print backend and test focus without writing history or printing titles.")
    return parser.parse_args()


def main() -> int:
    # The long-running desktop collector starts without command-line options.
    args = parse_args() if len(sys.argv) > 1 else None
    try:
        if sys.platform == "win32":
            import windows_recorder
            if args and args.login:
                return windows_recorder.login(args.login)
            if args and (args.diagnose or args.once):
                focus = windows_recorder.read_focus()
                if args.diagnose:
                    return 0 if focus else 1
                return 0 if focus and record_sample(args.db, lambda: focus[1:]) else 1
            run(args.db if args else DEFAULT_DATABASE, backend="windows")
            return 0
        if sys.platform == "darwin":
            import macos
            if args and args.login:
                print(macos.login(args.login))
                return 0
            if args and (args.diagnose or args.once):
                value = macos.read_focus()
                if args.diagnose:
                    print("Backend: macos. Focus available." if value else "No focus. Check the desktop session.")
                    return 0 if value else 1
                return 0 if value and record_sample(args.db, lambda: value[1:]) else 1
            os.umask(0o077)
            run(args.db if args else DEFAULT_DATABASE, backend="macos")
            return 0
        if not args and os.environ.get("HYPRLAND_INSTANCE_SIGNATURE"):
            run(DEFAULT_DATABASE)
            return 0
        from linux_focus import detect, sample
        backend = args.backend if args else "auto"
        if backend == "auto":
            backend = detect(os.environ)
            if backend == "network" and args and args.once and not args.diagnose:
                # Preserve standalone scripts that supply a hyprctl wrapper.
                import shutil
                if shutil.which("hyprctl"):
                    backend = "hyprland"
        if (args and (args.diagnose or args.once) and backend == "hyprland"
                and os.environ.get("HYPRLAND_INSTANCE_SIGNATURE")
                and os.environ.get("XDG_RUNTIME_DIR") and session_locked()):
            print("Backend: hyprland. Session locked.", file=sys.stderr)
            return 1
        if args and args.diagnose:
            print(f"Backend: {backend}")
            if backend == "network":
                print("No graphical session detected. Only network monitoring is available.")
                return 1
            value = query_active_window().window if backend == "hyprland" else sample(backend)
            print("Focus available." if value else "No focus. Check lock state and desktop integration.")
            return 0 if value else 1
        if args and args.once:
            if backend == "hyprland":
                return 0 if record_sample(args.db) else 1
            if backend == "network":
                return 1
            value = sample(backend)
            return 0 if value and record_sample(args.db, lambda: value[1:]) else 1
        run(args.db if args else DEFAULT_DATABASE, backend=backend)
        return 0
    except (OSError, sqlite3.Error) as error:
        print(f"HyprTrack: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
