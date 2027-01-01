"""Process-level network accounting and transactional history maintenance.

The native NetHogs executable owns capture privileges. This module, the
Hyprland collector and the desktop always run unprivileged. No packet content,
connection addresses, command lines or browser titles are stored here.
"""

import calendar
import contextlib
import os
import re
import selectors
import signal
import socket
import sqlite3
import subprocess
import sys
import time
from collections import defaultdict
from datetime import datetime, timedelta, timezone
from decimal import Decimal, InvalidOperation
from functools import lru_cache
from pathlib import Path

IST_OFFSET_SECONDS = 19_800
IST = timezone(timedelta(seconds=IST_OFFSET_SECONDS))
SCHEMA_PATH = Path(__file__).with_name("network-schema.sql")
CAPTURE_PATH = Path("/usr/local/libexec/hyprtrack/nethogs")
FLUSH_SECONDS = 5
FLUSH_TIMEOUT = 0.25
COMPACTION_BATCH_SIZE = 5000
MAX_FRAME_PROCESSES = 65536
MAX_PID_LOOKUPS = 64
PROC_ROOT = Path("/proc")
MAX_SQLITE_INTEGER = 2**63 - 1


def connect(db_path, timeout=5):
    return sqlite3.connect(db_path, timeout=timeout)


def database_busy(error: sqlite3.OperationalError) -> bool:
    code = getattr(error, "sqlite_errorcode", None)
    if code is not None:
        return (code & 0xFF) in (sqlite3.SQLITE_BUSY, sqlite3.SQLITE_LOCKED)
    # Python 3.10 exposes only SQLite's message.
    return str(error).partition(":")[0] in (
        "database is locked", "database table is locked", "database schema is locked"
    )


def initialize(db_path):
    with contextlib.closing(connect(db_path)) as connection:
        connection.executescript(SCHEMA_PATH.read_text())


def set_status(db_path, state, detail, now=None, *, timeout=5):
    with contextlib.closing(connect(db_path, timeout=timeout)) as connection, connection:
        connection.execute(
            "INSERT OR REPLACE INTO network_status VALUES (1, ?, ?, ?)",
            (state, detail, int(time.time() if now is None else now)),
        )


def day_parts(start, end):
    """Yield IST day and elapsed seconds; split cross-midnight intervals."""
    cursor = datetime.fromtimestamp(start, IST)
    stop = datetime.fromtimestamp(end, IST)
    # Most intervals stay within one local day. Only split at midnight
    # when necessary, keeping the same microsecond rounding as before.
    if cursor < stop and cursor.date() == stop.date():
        yield cursor.date().isoformat(), (stop - cursor).total_seconds()
        return
    while cursor < stop:
        midnight = cursor.replace(hour=0, minute=0, second=0, microsecond=0) + timedelta(days=1)
        boundary = min(midnight, stop)
        yield cursor.date().isoformat(), (boundary - cursor).total_seconds()
        cursor = boundary


def record_coverage(connection, start, end):
    """Extend covered time within each IST day, leaving uncovered gaps intact."""
    while start < end:
        midnight = (start + IST_OFFSET_SECONDS) // 86_400 * 86_400 - IST_OFFSET_SECONDS
        boundary = min(end, midnight + 86_400)
        merged = connection.execute(
            "UPDATE network_coverage SET ended_at=MAX(ended_at, :end) "
            "WHERE started_at=(SELECT started_at FROM network_coverage "
            "WHERE started_at BETWEEN :midnight AND :start ORDER BY started_at DESC LIMIT 1) "
            "AND ended_at>=:start",
            {"midnight": midnight, "start": start, "end": boundary},
        )
        if not merged.rowcount:
            connection.execute("INSERT OR IGNORE INTO network_coverage VALUES (?, ?)", (start, boundary))
        start = boundary


class CaptureWriter:
    """Reuse prepared statements during a capture, never a transaction."""

    def __init__(self, path):
        self.path = path
        self.connection = None
        self.identity = None

    def get(self, timeout):
        current = os.stat(self.path)
        identity = current.st_dev, current.st_ino, timeout
        if self.connection is None or identity != self.identity:
            self.close()
            self.connection = connect(self.path, timeout=timeout)
            # Match the screen-time writer's page cache budget.
            self.connection.execute("PRAGMA cache_size=-128")
            self.identity = identity
        return self.connection

    def close(self):
        if self.connection is not None:
            self.connection.close()
            self.connection = None


def write_samples(db_path, pending, start, end, *, timeout, writer=None, detail=""):
    # Network bytes stay at their observation timestamp. Coverage represents
    # zero traffic independently, even when there are no byte samples.
    handle = (contextlib.nullcontext(writer.get(timeout)) if writer is not None
              else contextlib.closing(connect(db_path, timeout=timeout)))
    with handle as connection, connection:
        for (app_id, label, scope), (rx, tx) in pending.items():
            if rx or tx:
                connection.execute(
                    "INSERT INTO network_samples VALUES (?, ?, ?, ?, ?, ?) "
                    "ON CONFLICT(sampled_at, app_id, scope) DO UPDATE SET "
                    "rx_bytes=rx_bytes+excluded.rx_bytes, tx_bytes=tx_bytes+excluded.tx_bytes",
                    (end, app_id, label, scope, rx, tx),
                )
        record_coverage(connection, start, end)
        connection.execute("INSERT OR REPLACE INTO network_status VALUES (1, 'recording', ?, ?)", (detail, end))


def _delete_rows(connection, statement, ids):
    # Keep the exact selected IDs, including gaps at batch boundaries.
    for offset in range(0, len(ids), 500):
        part = ids[offset:offset + 500]
        placeholders = ",".join("?" * len(part))
        connection.execute(statement.format(placeholders), part)


def _activity_totals(rows):
    for day, app, duration in rows:
        if day is not None:
            yield day, app, duration
        else:
            # Split unusual intervals lazily, without expanding a multi-day
            # record into an unbounded list in the collector.
            for date, seconds in day_parts(*duration):
                yield date, app, seconds


def _merge_activity(connection, rows):
    # Start each sum with its stored value, then add in cursor order. Adding
    # a precomputed subtotal to the stored value would round differently.
    # Bound the cache even when an imported interval spans many years.
    pending = {}

    def flush():
        connection.executemany(
            "INSERT INTO activity_daily_summaries VALUES (?, ?, ?, ?) "
            "ON CONFLICT(day, app_class) DO UPDATE SET "
            "seconds=CASE WHEN excluded.interval_count=1 THEN seconds+excluded.seconds "
            "ELSE excluded.seconds END, interval_count=interval_count+excluded.interval_count",
            ((day, app, seconds, count) for (day, app), (seconds, count) in pending.items()),
        )
        pending.clear()

    for day, app, duration in _activity_totals(rows):
        key = (day, app)
        total = pending.get(key)
        if total is None:
            if len(pending) == 512:
                flush()
            pending[key] = [duration, 1]
        else:
            # Singletons use SQLite's usual addition without an extra read.
            if total[1] == 1:
                prior = connection.execute(
                    "SELECT seconds FROM activity_daily_summaries WHERE day=? AND app_class=?", key
                ).fetchone()
                if prior:
                    total[0] = prior[0] + total[0]
            total[0] += duration
            total[1] += 1
    if pending:
        flush()


def history_cutoff(now):
    year, month = divmod(now.year * 12 + now.month - 4, 12)
    day = min(now.day, calendar.monthrange(year, month + 1)[1])
    return now.replace(year=year, month=month + 1, day=day,
                       hour=0, minute=0, second=0, microsecond=0)


def compact_history(db_path, now=None, batch_size=COMPACTION_BATCH_SIZE):
    """Compact eligible rows in one transaction. Smart storage keeps three months of activity and 30 days of network detail.

    Existing activity detail crossing the cutoff stays until its whole closed
    interval is eligible. Malformed/open activity rows are never deleted.
    SQLite reuses freed pages; no blocking full VACUUM runs in the collector.
    """
    now = datetime.now(IST) if now is None else now.astimezone(IST)
    cutoff = history_cutoff(now)
    with contextlib.closing(connect(db_path)) as connection, connection:
        connection.execute("BEGIN IMMEDIATE")
        policy = connection.execute("SELECT mode FROM history_policy WHERE id=1").fetchone()
        if policy not in (("summarize",), ("delete",)):
            return 0
        summarize = policy == ("summarize",)
        network_cutoff = cutoff
        if summarize:
            network_cutoff = now.replace(hour=0, minute=0, second=0, microsecond=0) - timedelta(days=30)
        cutoff_ts = int(network_cutoff.timestamp())
        # Bound work per pass so normal collection and dashboard reads can proceed.
        # Stream the detail and keep only the keys needed for deletion. Finish
        # each cursor before mutating its source table in this transaction.
        network_ids = []
        rows = connection.execute(
            "SELECT rowid, sampled_at, app_id, app_name, scope, rx_bytes, tx_bytes "
            "FROM network_samples WHERE sampled_at < ? ORDER BY sampled_at LIMIT ?",
            (cutoff_ts, batch_size),
        )
        totals = defaultdict(lambda: [0, 0, ""])
        next_midnight = None
        for rowid, ts, app_id, name, scope, rx, tx in rows:
            network_ids.append(rowid)
            if not summarize:
                continue
            # Samples arrive in time order. IST has a fixed offset, so one
            # formatted date covers every integer timestamp until midnight.
            if next_midnight is None or ts >= next_midnight or not isinstance(ts, int):
                day = datetime.fromtimestamp(ts, IST).date().isoformat()
                next_midnight = ((ts + IST_OFFSET_SECONDS) // 86_400 + 1) * 86_400 - IST_OFFSET_SECONDS
            total = totals[day, app_id, scope]
            total[0] += rx
            total[1] += tx
            total[2] = name
        for (day, app_id, scope), (rx, tx, name) in totals.items():
            before = connection.execute(
                "SELECT rx_bytes, tx_bytes FROM network_daily_summaries "
                "WHERE day=? AND app_id=? AND scope=?", (day, app_id, scope)
            ).fetchone() or (0, 0)
            connection.execute(
                "INSERT INTO network_daily_summaries VALUES (?, ?, ?, ?, ?, ?) "
                "ON CONFLICT(day, app_id, scope) DO UPDATE SET "
                "rx_bytes=rx_bytes+excluded.rx_bytes, tx_bytes=tx_bytes+excluded.tx_bytes",
                (day, app_id, name, scope, rx, tx),
            )
            after = connection.execute(
                "SELECT rx_bytes, tx_bytes FROM network_daily_summaries "
                "WHERE day=? AND app_id=? AND scope=?", (day, app_id, scope)
            ).fetchone()
            if after != (before[0] + rx, before[1] + tx):
                raise sqlite3.IntegrityError("Network summary verification failed")
        _delete_rows(connection, "DELETE FROM network_samples WHERE rowid IN ({})", network_ids)
        archived = len(network_ids)
        del network_ids, totals

        coverage_ids = []
        # ended_at >= started_at, so use the primary key to skip retained days.
        coverage = connection.execute(
            "SELECT started_at, ended_at FROM network_coverage "
            "WHERE started_at<=? AND ended_at<=? LIMIT ?",
            (cutoff_ts, cutoff_ts, batch_size),
        )
        covered_seconds = defaultdict(int)
        midnight = None
        for start, end in coverage:
            coverage_ids.append(start)
            if not summarize:
                continue
            # Recorded coverage is integral and normally stays within an
            # IST day. Reuse its date for the rest of that day, retaining
            # day_parts for imported fractional or cross-day intervals.
            if isinstance(start, int) and isinstance(end, int) and start < end:
                if midnight is None or not midnight <= start < midnight + 86_400:
                    midnight = (start + IST_OFFSET_SECONDS) // 86_400 * 86_400 - IST_OFFSET_SECONDS
                    coverage_day = datetime.fromtimestamp(start, IST).date().isoformat()
                if end <= midnight + 86_400:
                    covered_seconds[coverage_day] += end - start
                    continue
            for day, seconds in day_parts(start, end):
                covered_seconds[day] += int(seconds)
        connection.executemany(
            "INSERT INTO network_daily_coverage VALUES (?, ?) ON CONFLICT(day) "
            "DO UPDATE SET observed_seconds=observed_seconds+excluded.observed_seconds",
            covered_seconds.items(),
        )
        _delete_rows(connection, "DELETE FROM network_coverage WHERE started_at IN ({})", coverage_ids)
        archived += len(coverage_ids)
        del coverage_ids

        table_exists = connection.execute(
            "SELECT 1 FROM sqlite_master WHERE name='activity_samples'"
        ).fetchone()
        activity_ids = []
        activity_rows = []
        last_day = None
        if table_exists:
            # Use the existing start index to skip retained days. Include a
            # margin for timezone offsets and still check the exact IST cutoff.
            upper_day = (cutoff + timedelta(days=1)).date().isoformat()
            candidates = connection.execute(
                "SELECT id, sampled_at, ended_at, app_class FROM activity_samples "
                "WHERE sampled_at < ? AND julianday(sampled_at)<julianday(?) "
                "AND (ended_at IS NOT NULL OR last_seen_at IS NULL) "
                "ORDER BY sampled_at, id", (upper_day, cutoff.replace(tzinfo=None).isoformat())
            )
            # Malformed and open rows cannot consume the deletion batch.
            previous_end_text = previous_end = None
            with contextlib.closing(candidates):
                for rowid, start_text, end_text, app in candidates:
                    if 0 <= batch_size <= len(activity_ids):
                        break
                    try:
                        if previous_end_text is not None and start_text == previous_end_text:
                            start = previous_end
                        else:
                            start = datetime.fromisoformat(start_text)
                            if start.tzinfo is None:
                                start = start.replace(tzinfo=IST)
                        end = datetime.fromisoformat(end_text) if end_text is not None else start + timedelta(minutes=1)
                        if end.tzinfo is None:
                            end = end.replace(tzinfo=IST)
                        previous_end_text, previous_end = end_text, end
                        if start >= cutoff or end > cutoff or end < start:
                            continue
                        if not summarize:
                            activity_ids.append(rowid)
                            continue
                        # Ordinary records already use IST. Within these years
                        # a float epoch round-trip preserves every microsecond.
                        day = start.date()
                        if (1970 <= start.year < 2100 and start.tzinfo == end.tzinfo == IST
                                and day == end.date()):
                            if start < end:
                                if day != last_day:
                                    last_day = day
                                    day_text = day.isoformat()
                                activity_rows.append((day_text, app, (end - start).total_seconds()))
                        else:
                            activity_rows.append((None, app, (start.timestamp(), end.timestamp())))
                        activity_ids.append(rowid)
                    except (ValueError, TypeError, OverflowError):
                        continue

            if activity_rows:
                _merge_activity(connection, activity_rows)
            _delete_rows(connection, "DELETE FROM activity_samples WHERE id IN ({})", activity_ids)
        connection.execute(
            "INSERT OR REPLACE INTO history_maintenance VALUES (1, ?, ?)",
            (cutoff.isoformat(), int(now.timestamp())),
        )
        connection.execute(
            "INSERT OR REPLACE INTO network_maintenance VALUES (1, ?, ?)",
            (network_cutoff.isoformat(), int(now.timestamp())),
        )
        removed = 0
        if not summarize:
            # This includes summaries created under a previous policy. Keep
            # each transaction bounded even after years of archived history.
            for table in ("activity_daily_summaries", "network_daily_summaries", "network_daily_coverage"):
                removed += connection.execute(
                    f"DELETE FROM {table} WHERE rowid IN "
                    f"(SELECT rowid FROM {table} WHERE day < ? LIMIT ?)",
                    (cutoff.date().isoformat(), batch_size),
                ).rowcount
        return archived + len(activity_ids) + removed


APP_ALIASES = {
    "zen": ("zen", "Zen"), "zen-bin": ("zen", "Zen"),
    "zen-browser": ("zen", "Zen"), "zenbrowser": ("zen", "Zen"),
    "firefox": ("firefox", "Firefox"), "firefox-bin": ("firefox", "Firefox"),
    "brave": ("brave", "Brave"), "brave-browser": ("brave", "Brave"),
    "brave-origin": ("brave", "Brave"), "brave-origin-nightly": ("brave", "Brave"),
    "chrome": ("chrome", "Chrome"), "google-chrome": ("chrome", "Chrome"),
    "chromium": ("chromium", "Chromium"),
    "code": ("code", "VS Code"), "code-oss": ("code", "VS Code"),
    "spotify": ("spotify", "Spotify"), "discord": ("discord", "Discord"),
    "stremio": ("stremio", "Stremio"),
}


UNATTRIBUTED = ("unattributed", "Unattributed", "unknown")
UNKNOWN_TRANSPORT = {
    "unknown tcp": ("unattributed:tcp", "TCP traffic", "unknown"),
    "unknown udp": ("unattributed:udp", "UDP traffic", "unknown"),
}
MISSING_NAMES = {"", ".", "..", "-", "?", "???", "unknown", "unknown process", "(unknown)", "[unknown]", "(null)"}
MOZILLA_HELPERS = {"plugin-container", "socket process", "web content"}


def app_identity(executable, uid, pid, *, verified_exe=False):
    # With no PID, NetHogs can emit a connection address instead of a
    # program. Only the two explicit aggregate markers have a useful label.
    executable = executable.strip()
    if pid <= 0:
        return UNKNOWN_TRANSPORT.get(executable.lower(), UNATTRIBUTED)
    executable = executable.rstrip("/").removesuffix(" (deleted)")
    label = os.path.basename(executable)
    name = label.lower()
    # NetHogs prints argv[0]. A rewritten process title may include arguments
    # or endpoints. Never turn those into labels or retain them in the cache.
    if (name in MISSING_NAMES or name in UNKNOWN_TRANSPORT or name.isdecimal()
            or not executable.isprintable() or executable.startswith("/proc/") or executable.lower() == "n/a"
            or any(token in executable for token in (":", "=", " /", " -", "@"))
            or re.fullmatch(r"(?:[0-9]+\.){3}[0-9]+", label)
            or (not verified_exe and " " in label and name not in MOZILLA_HELPERS)):
        return UNKNOWN_TRANSPORT.get(executable.lower(), UNATTRIBUTED)
    if name in MOZILLA_HELPERS:
        parent = Path(executable).parent.name.lower()
        if parent in APP_ALIASES:
            label = parent
    return cached_app(label, uid < 1000) if len(label) <= 200 else named_app(label, uid < 1000)


def named_app(label, system):
    name = label.lower()
    app_id, label = APP_ALIASES.get(name, (name, label))
    return app_id[:200], label[:200], "system" if system else "app"


cached_app = lru_cache(maxsize=128)(named_app)


def boot_ticks():
    try:
        return int(time.clock_gettime(time.CLOCK_BOOTTIME) * os.sysconf("SC_CLK_TCK"))
    except (AttributeError, OSError, ValueError):
        return 0


def process_identity(pid, uid, first_seen):
    """Resolve only a trace PID that already existed when its row first appeared."""
    if pid <= 0 or not first_seen or not sys.platform.startswith("linux"):
        return None
    try:
        # Pin this process directory across reads. A reused PID cannot redirect
        # a relative lookup through an open /proc directory to a new process.
        directory = os.open(PROC_ROOT / str(pid), os.O_DIRECTORY | os.O_NOFOLLOW)
        try:
            if os.fstat(directory).st_uid != uid:
                return None
            with os.fdopen(os.open("stat", os.O_RDONLY, dir_fd=directory), "rb") as status:
                raw = status.read(4096)
            # Field 2 (comm) can contain spaces and closing parentheses.
            prefix, _, fields = raw.rpartition(b") ")
            parts = fields.split()
            if (not prefix.startswith(f"{pid} (".encode()) or len(parts) < 20
                    or parts[0] in (b"Z", b"X", b"x")
                    or not 0 < int(parts[19]) < first_seen):  # field 22, starttime
                return None
            try:
                executable = os.readlink(b"exe", dir_fd=directory).decode()
            except PermissionError:
                # Cross-user exe links can be denied. Accept only a simple,
                # untruncated task name, never a path or a process title.
                comm = prefix.partition(b"(")[2]
                if not re.fullmatch(rb"[a-zA-Z0-9_.+-]{1,14}", comm):
                    return None
                executable = comm.decode()
            if os.fstat(directory).st_uid != uid:
                return None
            identity = app_identity(executable, uid, pid, verified_exe=True)
            return identity if identity[2] != "unknown" else None
        finally:
            os.close(directory)
    except (OSError, ValueError):
        return None


def parse_counters(counters):
    sent, received = counters.split("\t")
    if (len(sent) <= 19 and sent.isascii() and sent.isdecimal()
            and len(received) <= 19 and received.isascii() and received.isdecimal()):
        tx, rx = int(sent), int(received)
        if tx <= MAX_SQLITE_INTEGER and rx <= MAX_SQLITE_INTEGER:
            return rx, tx
        raise ValueError("Byte count outside storage range")
    tx, rx = Decimal(sent), Decimal(received)
    if not tx.is_finite() or not rx.is_finite():
        raise ValueError("Non-finite byte count")
    if not (0 <= tx <= MAX_SQLITE_INTEGER and 0 <= rx <= MAX_SQLITE_INTEGER):
        raise ValueError("Byte count outside storage range")
    return int(rx), int(tx)


def parse_trace_line(line):
    """NetHogs -t -v 2: executable/pid/uid TAB cumulative-TX TAB cumulative-RX."""
    process, _, counters = line.strip().partition("\t")
    return parse_trace_fields(process, counters)


def parse_trace_fields(process, counters):
    try:
        prefix, uid_text = process.rsplit("/", 1)
        executable, _, pid_text = prefix.rpartition("/")
        if not (len(pid_text) <= 7 and pid_text.isascii() and pid_text.isdecimal()
                and len(uid_text) <= 10 and uid_text.isascii() and uid_text.isdecimal()):
            return None
        pid, uid = int(pid_text), int(uid_text)
        if pid > 4_194_303 or uid >= 2**32 - 1:
            return None
        rx, tx = parse_counters(counters)
        return executable, pid, uid, rx, tx
    except (ValueError, InvalidOperation):
        return None


def physical_interfaces(sys_net=Path("/sys/class/net")):
    """One capture layer: physical interfaces only, excluding VPN/bridge/veth copies."""
    result = []
    for name in os.listdir(sys_net):
        base = os.path.join(sys_net, name)
        if not os.path.exists(base + "/device"):
            continue
        try:
            with open(base + "/operstate", "rb") as state:
                if state.read().strip() in (b"up", b"unknown"):
                    result.append(name)
        except OSError:
            pass
    return sorted(result)


class LinkWatch:
    """Skip unchanged sysfs scans. Never infer a physical interface from a message."""

    def __init__(self):
        self.link = None
        self.rescan_at = 0
        try:
            self.link = socket.socket(socket.AF_NETLINK, socket.SOCK_RAW, socket.NETLINK_ROUTE)
            self.link.bind((0, 1))  # RTMGRP_LINK, no address or traffic subscriptions
            self.link.setblocking(False)
        except (AttributeError, OSError):
            self.close()

    def needs_scan(self, now):
        if self.link is None:
            return True
        changed = now >= self.rescan_at
        # Drain a bounded burst at the normal one-second check. We only need
        # to know if something changed, not the contents of the datagrams.
        for _ in range(64):
            try:
                self.link.recv(1)
                changed = True
            except BlockingIOError:
                break
            except OSError:
                self.close()
                return True
        if changed:
            self.rescan_at = now + 30
        return changed

    def close(self):
        if self.link is not None:
            self.link.close()
            self.link = None


class TraceAccumulator:
    def __init__(self):
        self.previous = {}
        self.previous_unknown = {}
        self.pid_only = {}
        self.frame_ticks = None
        self.lookups = 0
        # None requests a full scan. Track at most two existing app keys.
        self.changed_apps = {}
        self.pending = defaultdict(lambda: [0, 0])
        self.frame = {}

    def observe_line(self, line):
        # A cumulative report repeats every dormant process. Only reuse an
        # exact match from the immediately preceding, fully validated frame.
        process, separator, counters = line.strip().partition("\t")
        if not separator:
            return
        old = self.previous.get(process)
        if old is not None:
            # Keep one copy of each process path across the two live frames.
            process = old[4]
            if old[2] == counters:
                self.frame[process] = old
                return
            try:
                rx, tx = parse_counters(counters)
            except (ValueError, InvalidOperation):
                return
            if self.changed_apps is not None:
                if len(self.changed_apps) < 2 and old[3][2] != "unknown":
                    self.changed_apps[process] = None
                else:
                    self.changed_apps = None
            identity = old[3]
            if process in self.pid_only:
                identity = self.resolve(process, rx, tx)
            self.frame[process] = (rx, tx, counters if len(counters) <= 64 else None, identity, process)
            return
        row = parse_trace_fields(process, counters)
        if row is not None:
            self.observe(row, counters if len(counters) <= 64 else None)

    def observe(self, row, counters=None):
        executable, pid, uid, rx, tx = row
        process = f"{executable}/{pid}/{uid}"
        identity = app_identity(executable, uid, pid)
        if pid > 0 and identity[2] == "unknown":
            # Canonicalize missing names so title changes do not reset the
            # counter or its age check. Never cache a rewritten process title.
            process = f"/{pid}/{uid}"
            if process not in self.pid_only:
                if self.frame_ticks is None:
                    self.frame_ticks = boot_ticks()
                self.pid_only[process] = (pid, uid, self.frame_ticks)
            identity = self.resolve(process, rx, tx, identity)
        self.changed_apps = None
        self.frame[process] = (rx, tx, counters, identity, process)

    def resolve(self, process, rx, tx, fallback=UNATTRIBUTED):
        # Active PID-only rows are rare. Check immediately, before the next
        # refresh can lose a short-lived process. Never cache a PID's label.
        pid, uid, first_seen = self.pid_only[process]
        old = self.previous.get(process, (0, 0))
        if (rx > old[0] or tx > old[1]) and self.lookups < MAX_PID_LOOKUPS:
            self.lookups += 1
            return process_identity(pid, uid, first_seen) or fallback
        return fallback

    def renamed_rows(self):
        # A missing name can appear or disappear while the same NetHogs
        # counter continues. Match only adjacent rows with the same PID and
        # UID, never two different named executables (possible PID reuse).
        dropped = {}
        for key in self.previous:
            if key not in self.frame:
                _, pid, uid = key.rsplit("/", 2)
                if pid != "0":
                    dropped[pid, uid] = key
        renamed = {}
        if not dropped:
            return renamed
        for key in self.frame:
            if key in self.previous:
                continue
            _, pid, uid = key.rsplit("/", 2)
            old = dropped.pop((pid, uid), None)
            if old and (old in self.pid_only or key in self.pid_only):
                renamed[key] = self.previous[old]
        return renamed

    def finish_frame(self):
        self.lookups = 0
        self.frame_ticks = None
        renamed = {}
        # Every reused row belongs to the last report. Equal sizes also
        # rule out a disappearance, including a drop in unknown traffic.
        if self.changed_apps is not None and len(self.frame) == len(self.previous):
            if not self.changed_apps:
                self.frame.clear()
                return
            # Only known apps changed. No unknown bytes can transfer, so
            # processing order is immaterial. Read the last row for duplicates.
            rows = map(self.frame.__getitem__, self.changed_apps)
            rx_credit = tx_credit = 0
        else:
            rows = self.frame.values()
            # NetHogs may move an existing connection out of unknown into a named
            # process. Those older bytes were already counted. Keep their historical
            # ownership unknown instead of counting them a second time under the app.
            if any(key not in self.frame or key not in self.previous for key in self.pid_only):
                renamed = self.renamed_rows()
                self.pid_only = {key: value for key, value in self.pid_only.items() if key in self.frame}
            # Only PID-zero pools transfer bytes. A rise in UDP must not
            # conceal a simultaneous drop in TCP (or vice versa).
            unknown = {}
            for rx, tx, _, identity, process in self.frame.values():
                if identity[2] == "unknown" and process not in self.pid_only:
                    prior_rx, prior_tx = unknown.get(identity, (0, 0))
                    unknown[identity] = prior_rx + rx, prior_tx + tx
            rx_credit = tx_credit = 0
            for identity, (rx, tx) in self.previous_unknown.items():
                current_rx, current_tx = unknown.get(identity, (0, 0))
                rx_credit += max(0, rx - current_rx)
                tx_credit += max(0, tx - current_tx)
            self.previous_unknown = unknown
        self.changed_apps = {}
        for current in rows:
            previous = self.previous.get(current[4]) or renamed.get(current[4], (0, 0))
            if current is previous:
                continue
            rx = current[0] - previous[0]
            tx = current[1] - previous[1]
            if rx <= 0 and tx <= 0:
                continue
            identity = current[3]
            if (rx_credit or tx_credit) and (identity[2] != "unknown" or current[4] in self.pid_only):
                if rx > 0 and rx_credit > 0:
                    transferred = min(rx, rx_credit)
                    rx_credit -= transferred
                    rx -= transferred
                if tx > 0 and tx_credit > 0:
                    transferred = min(tx, tx_credit)
                    tx_credit -= transferred
                    tx -= transferred
                if rx <= 0 and tx <= 0:
                    continue
            totals = self.pending[identity]
            if rx > 0:
                totals[0] += rx
            if tx > 0:
                totals[1] += tx
        self.previous = self.frame
        self.frame = {}

    def flush(self, db_path, start, end, *, timeout=5, writer=None):
        write_samples(db_path, self.pending, start, end, timeout=timeout, writer=writer)
        self.pending.clear()


class CaptureStopped(OSError):
    """The native helper closed the trace pipe."""


def capture(db_path, stop_event, interfaces, maintain_history, deferred=None):
    # Fixed administrator-owned executable. Never sudo or execute an arbitrary
    # environment-provided command from the collector.
    process = subprocess.Popen(
        [str(CAPTURE_PATH), "-t", "-v", "2", "-d", "1", "-C", *interfaces],
        stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, bufsize=0,
        env={"PATH": "/usr/bin:/bin", "LC_ALL": "C"},
    )
    accumulator = TraceAccumulator()
    flushed = previous_wall = int(time.time())
    last_frame = time.monotonic()
    next_flush = last_frame + FLUSH_SECONDS
    next_interface_check = last_frame + 1
    frame_seen = False
    frame_at = None
    buffer = b""
    try:
        with (selectors.DefaultSelector() as selector, contextlib.closing(LinkWatch()) as links,
              contextlib.closing(CaptureWriter(db_path)) as writer):
            selector.register(process.stdout, selectors.EVENT_READ)
            while not stop_event.is_set():
                # NetHogs reports every second plus a little processing time.
                # Let that report wake us, with a bounded wait if it stalls.
                deadline = next_interface_check + 0.05
                ready = selector.select(timeout=max(0, deadline - time.monotonic()))
                now = int(time.time())
                if not 0 <= now - previous_wall <= 15:
                    # A suspend or clock step breaks the coverage interval.
                    flushed = now
                    frame_at = None
                previous_wall = now
                for key, _ in ready:
                    payload = os.read(key.fd, 65536)
                    if not payload:
                        raise CaptureStopped("NetHogs stopped. Check the installed capture permissions.")
                    buffer += payload
                    if len(buffer) > 2**20:
                        raise OSError("Unexpected capture output; collection stopped.")
                    # Keep the incomplete row as bytes, including partial UTF-8.
                    # Decode complete rows together instead of once per process.
                    block, _, buffer = buffer.rpartition(b"\n")
                    if not block:
                        continue
                    for line in block.decode("utf-8", errors="replace").split("\n"):
                        if line.strip() == "Refreshing:":
                            if frame_seen:
                                accumulator.finish_frame()
                            frame_seen = True
                            accumulator.frame_ticks = boot_ticks()
                            last_frame = time.monotonic()
                            frame_at = now
                        elif frame_seen:
                            accumulator.observe_line(line)
                            if len(accumulator.frame) > MAX_FRAME_PROCESSES:
                                raise OSError("Capture process limit reached; restarting counters.")
                monotonic = time.monotonic()
                # EOF is reported only after the pipe's remaining data is read.
                if monotonic - last_frame > 15:
                    raise OSError("Capture heartbeat stopped. Check network permissions and interfaces.")
                if monotonic >= next_flush and (accumulator.pending or (frame_at is not None and frame_at > flushed)):
                    next_flush = monotonic + FLUSH_SECONDS
                    ended = frame_at if frame_at is not None else now
                    started = flushed if frame_at is not None else ended
                    try:
                        accumulator.flush(db_path, started, ended, timeout=FLUSH_TIMEOUT, writer=writer)
                    except sqlite3.OperationalError as error:
                        if not database_busy(error):
                            raise
                        # Bytes remain in pending until a transaction commits.
                    else:
                        flushed = ended
                        maintain_history()
                # One report can span many pipe reads. Check for changes once
                # per second, including when the pipe goes quiet.
                if monotonic >= next_interface_check:
                    next_interface_check = monotonic + 1
                    if links.needs_scan(monotonic) and physical_interfaces() != interfaces:
                        # This is a normal handoff. Flush and close the old
                        # helper before the worker scans for its replacement.
                        return
    finally:
        try:
            if process.poll() is None:
                process.send_signal(signal.SIGINT)
            try:
                process.wait(timeout=3)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()
            if accumulator.pending or (frame_at is not None and frame_at > flushed):
                ended = frame_at if frame_at is not None else previous_wall
                started = flushed if frame_at is not None else ended
                try:
                    accumulator.flush(db_path, started, ended, timeout=FLUSH_TIMEOUT)
                except sqlite3.OperationalError as error:
                    if deferred is not None and database_busy(error):
                        deferred.append((accumulator.pending, started, ended))
                    raise
        finally:
            if process.stdout:
                process.stdout.close()


def run_network_worker(db_path, stop_event):
    initialized = False
    next_maintenance = 0
    offline_report_due = 0
    deferred = []

    def flush_deferred(timeout):
        # Finish the previous helper's last batch before starting new counters.
        if deferred:
            write_samples(db_path, *deferred[0], timeout=timeout)
            deferred.clear()

    def maintain_history():
        nonlocal next_maintenance
        timestamp = time.time()
        if timestamp < next_maintenance:
            return
        now = datetime.fromtimestamp(timestamp, IST)
        try:
            changed = compact_history(db_path, now)
        except sqlite3.OperationalError as error:
            if not database_busy(error):
                raise
            next_maintenance = timestamp + 60
        else:
            if changed >= COMPACTION_BATCH_SIZE:
                next_maintenance = timestamp + FLUSH_SECONDS
            else:
                next_midnight = now.replace(hour=0, minute=0, second=0, microsecond=0) + timedelta(days=1)
                next_maintenance = next_midnight.timestamp()

    while not stop_event.is_set():
        try:
            if not initialized:
                initialize(db_path)
                initialized = True
            flush_deferred(FLUSH_TIMEOUT)
            maintain_history()
            if sys.platform == "win32":
                import windows_recorder
                set_status(db_path, "starting", "Connecting to Windows traffic counters.")
                windows_recorder.capture(db_path, stop_event, maintain_history)
                continue
            if sys.platform == "darwin":
                import macos
                set_status(db_path, "starting", "Reading macOS process counters.")
                macos.capture(db_path, stop_event, maintain_history)
                continue
            if not CAPTURE_PATH.is_file() or not os.access(CAPTURE_PATH, os.X_OK):
                offline_report_due = 0
                set_status(db_path, "setup_required", "Set up the native collector to start recording internet usage.")
                stop_event.wait(30)
                continue
            interfaces = physical_interfaces()
            if not interfaces:
                # Keep checking for reconnects every five seconds, but avoid
                # committing an unchanged offline status on every check.
                now = time.monotonic()
                if now >= offline_report_due:
                    set_status(db_path, "offline", "No active physical network interface. Tracking will resume automatically.")
                    offline_report_due = now + 60
                stop_event.wait(5)
                continue
            offline_report_due = 0
            set_status(db_path, "starting", "Connecting to the native collector.")
            try:
                capture(db_path, stop_event, interfaces, maintain_history, deferred)
            except CaptureStopped:
                # Removing a USB adapter can close pcap before the next link
                # check. Only back off when the helper failed on the same set.
                if physical_interfaces() == interfaces:
                    raise
        except (OSError, sqlite3.Error, ValueError) as error:
            offline_report_due = 0
            if stop_event.is_set():
                break
            # No native stdout/stderr is persisted: it may contain addresses.
            message = ("The usage database is busy or unavailable. Collection will retry."
                       if isinstance(error, sqlite3.Error) else str(error))
            try:
                set_status(db_path, "error", message, timeout=FLUSH_TIMEOUT)
            except sqlite3.Error:
                pass
            stop_event.wait(10)
    if initialized:
        try:
            # Keep the last SQLite retry within the monitor's shutdown window.
            flush_deferred(timeout=3)
        except sqlite3.Error:
            pass
        try:
            set_status(db_path, "stopped", "The HyprTrack collector is stopped.", timeout=FLUSH_TIMEOUT)
        except sqlite3.Error:
            pass
