import sqlite3
import importlib.util
import builtins
import contextlib
import sys
import tempfile
import time
import unittest
from datetime import datetime
from pathlib import Path
from threading import Event
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import hyprtrack_network as network


@contextlib.contextmanager
def database_connection(path):
    with contextlib.closing(sqlite3.connect(path)) as connection, connection:
        yield connection


class NetworkTests(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.path = Path(self.directory.name) / "test.db"
        self.enter_patch(mock.patch.object(network, "PROC_ROOT", self.path.parent / "proc"))
        network.initialize(self.path)
        with database_connection(self.path) as connection:
            connection.execute("CREATE TABLE activity_samples (id INTEGER PRIMARY KEY, sampled_at TEXT, ended_at TEXT, last_seen_at TEXT, app_class TEXT)")

    def test_trace_parser_handles_paths_scientific_notation_and_invalid_output(self):
        row = network.parse_trace_line("/opt/zen browser/zen/123/1000\t1.2e+06\t2000\n")
        self.assertEqual(row, ("/opt/zen browser/zen", 123, 1000, 2000, 1200000))
        for line in ("Refreshing:", "Unknown connection: private address", "/usr/bin/zen/1/1000\tnan\t1", "/usr/bin/zen/1/1000\t-1\t1"):
            self.assertIsNone(network.parse_trace_line(line))

    def test_identity_keeps_browser_helpers_together_and_terminal_commands_separate(self):
        self.assertEqual(network.app_identity("/opt/zen/plugin-container", 1000, 123), ("zen", "Zen", "app"))
        self.assertEqual(network.app_identity("/usr/bin/curl", 1000, 12), ("curl", "curl", "app"))
        self.assertEqual(network.app_identity("/usr/lib/systemd/systemd-resolved", 991, 21)[2], "system")
        self.assertEqual(network.app_identity("unknown UDP", 0, 0), ("unattributed:udp", "UDP traffic", "unknown"))

    def test_transport_labels_are_specific_and_never_persist_endpoints(self):
        acc = network.TraceAccumulator()
        with mock.patch.object(network, "process_identity") as lookup:
            for line in ("unknown TCP/0/0\t4\t7", "unknown UDP/0/0\t3\t9",
                         "192.0.2.1:80-192.0.2.3:12/0/0\t1\t5", "unknown/0/0\t2\t3",
                         "/bin/name-without-pid/0/1000\t1\t3"):
                acc.observe_line(line)
            acc.finish_frame()
            lookup.assert_not_called()
        # Existing installations can have generic samples under the same key.
        network.write_samples(self.path, {("unattributed", "Unattributed", "unknown"): (11, 2)},
                              90, 95, timeout=1)
        network.initialize(self.path)
        acc.flush(self.path, 95, 100)
        network.compact_history(self.path, datetime(2026, 12, 26, tzinfo=network.IST))
        with database_connection(self.path) as db:
            self.assertEqual(db.execute(
                "SELECT app_id, app_name, scope, rx_bytes, tx_bytes FROM network_daily_summaries ORDER BY app_id"
            ).fetchall(), [
                ("unattributed", "Unattributed", "unknown", 22, 6),
                ("unattributed:tcp", "TCP traffic", "unknown", 7, 4),
                ("unattributed:udp", "UDP traffic", "unknown", 9, 3),
            ])

    def test_missing_names_and_deleted_helpers(self):
        for line in ("/123/1000\t4\t8", "123/1000\t4\t8"):
            self.assertEqual(network.parse_trace_line(line), ("", 123, 1000, 8, 4))
        for process in ("123", "/+123/1000", "/1_2/1000", "/0/-1", "/4194304/1", "/4/4294967295"):
            self.assertIsNone(network.parse_trace_line(process + "\t4\t8"))
        for name in ("", "/", "?", "[unknown]", "unknown", "unknown process", "123", "/proc/self/exe",
                     "192.0.2.1", "fe80::1", "/bin/app --private=/home/secret",
                     "process title", "https://example.com/secret", "bad\x00name"):
            self.assertEqual(network.app_identity(name, 1000, 123), network.UNATTRIBUTED)
        for executable, expected in (
            ("/opt/zen/Socket Process (deleted)", ("zen", "Zen", "app")),
            ("/opt/My Browser/firefox-bin (deleted)", ("firefox", "Firefox", "app")),
            ("/bin/Helper (deleted)", ("helper", "Helper", "app")),
            ("unknown-agent", ("unknown-agent", "unknown-agent", "app")),
        ):
            self.assertEqual(network.app_identity(executable, 1000, 123), expected)

    def fake_process(self, pid=123):
        root = Path(self.directory.name) / "proc"
        directory = root / str(pid)
        directory.mkdir(parents=True)
        self.enter_patch(mock.patch.object(network, "boot_ticks", return_value=100))
        return directory, directory.stat().st_uid

    def enter_patch(self, patch):
        self.addCleanup(patch.stop)
        return patch.start()

    @staticmethod
    def process_stat(directory, started=10, name="fake) worker", state="S"):
        fields = [state] + ["0"] * 18 + [str(started)] + ["0"] * 30
        (directory / "stat").write_text(f"{directory.name} ({name}) " + " ".join(fields))

    @unittest.skipUnless(sys.platform.startswith("linux"), "Linux procfs")
    def test_only_new_bytes_of_live_pid_use_verified_executable(self):
        directory, uid = self.fake_process()
        self.process_stat(directory)
        (directory / "exe").symlink_to("/opt/zen/plugin-container (deleted)")
        scope = "app" if uid >= 1000 else "system"
        acc = network.TraceAccumulator()

        def report(rx):
            acc.observe_line(f"/123/{uid}\t{rx // 2}\t{rx}")
            acc.finish_frame()

        with mock.patch.object(network, "process_identity", wraps=network.process_identity) as lookup:
            report(0)
            report(10)
            report(10)
            report(10)
            self.assertEqual(lookup.call_count, 1)
            self.assertEqual(dict(acc.pending), {("zen", "Zen", scope): [10, 5]})
            # A reused PID, even with the same uid, cannot inherit this row.
            self.process_stat(directory, started=105)
            (directory / "exe").unlink()
            (directory / "exe").symlink_to("/bin/other")
            with mock.patch.object(network, "boot_ticks", return_value=120):
                report(16)
                report(20)
                self.assertEqual(acc.pending[network.UNATTRIBUTED], [10, 5])
                acc.finish_frame()
                self.assertFalse(acc.pid_only)
                report(8)
                self.assertEqual(acc.pending[("other", "other", scope)], [8, 4])

    @unittest.skipUnless(sys.platform.startswith("linux"), "Linux procfs")
    def test_unverified_process_metadata_is_never_used(self):
        directory, uid = self.fake_process()
        (directory / "exe").symlink_to("/bin/secret")
        self.process_stat(directory)
        self.assertIsNone(network.process_identity(123, uid + 1, 100))
        for state, started in (("Z", 2), ("X", 1), ("S", 100), ("S", 101), ("S", 0)):
            self.process_stat(directory, started, state=state)
            self.assertIsNone(network.process_identity(123, uid, 100))
        (directory / "stat").write_text("truncated")
        self.assertIsNone(network.process_identity(123, uid, 100))
        (directory / "stat").unlink()
        self.assertIsNone(network.process_identity(123, uid, 100))
        self.assertIsNone(network.process_identity(456, uid, 100))

    @unittest.skipUnless(sys.platform.startswith("linux"), "Linux procfs")
    def test_denied_exe_can_use_a_safe_task_name_only(self):
        directory, uid = self.fake_process()
        with mock.patch.object(network.os, "readlink", side_effect=PermissionError):
            self.process_stat(directory, name="firefox-bin")
            self.assertEqual(network.process_identity(123, uid, 100)[:2], ("firefox", "Firefox"))
            for comm in ("unknown", "a" * 15, "url/secret", "bad) name", "192.0.2.1"):
                self.process_stat(directory, name=comm)
                self.assertIsNone(network.process_identity(123, uid, 100))

    @unittest.skipUnless(sys.platform.startswith("linux"), "Linux procfs")
    def test_capture_persists_only_the_verified_basename_for_rewritten_titles(self):
        directory, uid = self.fake_process()
        self.process_stat(directory)
        (directory / "exe").symlink_to("/private/Apps/Demo Browser (deleted)")
        trace = (f"Refreshing:\nworker --file=/private/secret/123/{uid}\t2\t14\n"
                 f"Refreshing:\n/proc/self/exe/123/{uid}\t4\t15\nRefreshing:\n").encode()
        self.check_capture_reads(iter([(101, trace, False), (102, b"", True)]))
        with database_connection(self.path) as db:
            self.assertEqual(db.execute(
                "SELECT app_id, app_name, scope, rx_bytes, tx_bytes FROM network_samples"
            ).fetchall(), [("demo browser", "Demo Browser", "app" if uid >= 1000 else "system", 15, 4)])

    def test_no_recount_or_unrelated_credit_when_pid_identity_changes(self):
        acc = network.TraceAccumulator()

        def report(*lines):
            for line in lines:
                acc.observe_line(line)
            acc.finish_frame()

        with mock.patch.object(network, "process_identity", side_effect=[
                None, ("curl", "curl", "app"), None, None]):
            report("/7/1000\t3\t5")
            report("/7/1000\t4\t8")
            report("/7/1000\t6\t10")
            report("/bin/other/8/1000\t9\t10", "/bin/curl/7/1000\t8\t12")
            report("?/7/1000\t10\t13")
            report("/bin/another/9/1000\t9\t10")
        self.assertEqual(dict(acc.pending), {
            network.UNATTRIBUTED: [8, 7], ("curl", "curl", "app"): [5, 3],
            ("other", "other", "app"): [10, 9], ("another", "another", "app"): [10, 9],
        })

    def test_independent_transport_transfers_into_pid_only_counters(self):
        acc = network.TraceAccumulator()
        acc.observe_line("unknown TCP/0/0\t30\t100")
        acc.observe_line("unknown UDP/0/0\t20\t5")
        acc.finish_frame()
        acc.observe_line("unknown TCP/0/0\t40\t0")
        acc.observe_line("unknown UDP/0/0\t0\t205")
        with mock.patch.object(network, "process_identity", return_value=("curl", "curl", "app")):
            acc.observe_line("/3/1000\t27\t125")
        acc.finish_frame()
        self.assertEqual(dict(acc.pending), {
            ("unattributed:tcp", "TCP traffic", "unknown"): [100, 40],
            ("unattributed:udp", "UDP traffic", "unknown"): [205, 20],
            ("curl", "curl", "app"): [25, 7],
        })

    def test_bound_metadata_work_and_keep_all_bytes(self):
        acc = network.TraceAccumulator()
        with (mock.patch.object(network, "MAX_PID_LOOKUPS", 2),
              mock.patch.object(network, "process_identity", return_value=None) as lookup):
            for n in (1, 1, 2):
                for pid in range(1, 11):
                    acc.observe_line(f"unknown/{pid}/1000\t{n}\t{n}")
                acc.finish_frame()
            self.assertEqual(lookup.call_count, 4)
            self.assertEqual(dict(acc.pending), {network.UNATTRIBUTED: [20, 20]})

    def test_cumulative_samples_count_deltas_once_and_preserve_zero_coverage(self):
        accumulator = network.TraceAccumulator()
        row = ("/opt/zen/zen", 10, 1000, 1000, 100)
        accumulator.observe(row)
        accumulator.finish_frame()
        accumulator.flush(self.path, 100, 105)
        accumulator.observe(row)
        accumulator.finish_frame()
        accumulator.flush(self.path, 105, 110)
        accumulator.observe(("/opt/zen/zen", 10, 1000, 1500, 125))
        accumulator.finish_frame()
        accumulator.flush(self.path, 110, 115)
        with database_connection(self.path) as connection:
            self.assertEqual(connection.execute("SELECT SUM(rx_bytes), SUM(tx_bytes) FROM network_samples").fetchone(), (1500, 125))
            self.assertEqual(connection.execute("SELECT DISTINCT scope FROM network_samples").fetchone()[0], "app")
            self.assertEqual(connection.execute("SELECT SUM(ended_at-started_at) FROM network_coverage").fetchone()[0], 15)

    def test_repeated_rows_and_reset_counters_preserve_each_direction(self):
        acc = network.TraceAccumulator()
        for rx, tx in [(10, 30), (10, 30), (10, 35), (5, 35), (10, 35)]:
            acc.observe(("/usr/bin/curl", 10, 1000, rx, tx))
            acc.finish_frame()
        self.assertEqual(acc.pending[("curl", "curl", "app")], [15, 35])
        acc.finish_frame()  # process gone
        acc.observe(("/usr/bin/curl", 10, 1000, 10, 35))
        acc.finish_frame()
        self.assertEqual(acc.pending[("curl", "curl", "app")], [25, 70])

    def test_repeated_trace_lines_keep_counter_and_identity_semantics(self):
        acc = network.TraceAccumulator()
        frames = [
            ["/usr/bin/app/7/1000\t10\t100", "unknown UDP/0/0\t3\t10"],
            ["/usr/bin/app/7/1000\t10\t100", "unknown UDP/0/0\t3\t10"],
            ["/usr/bin/app/7/1000\t13\t1.3e2", "unknown UDP/0/0\t0\t0"],
            ["/usr/bin/app/7/1000\t14\t135", "/usr/bin/app/7/1000\t-1\t999",
             "/usr/bin/app/7/1000\t99\tNaN", "/usr/bin/app/8/10\t1\t5"],
            [],
            ["/usr/bin/app/7/1000\t10\t100"],
        ]
        for frame in frames:
            for line in frame:
                acc.observe_line(line)
            acc.finish_frame()
        self.assertEqual(acc.pending[("app", "app", "app")], [225, 21])
        self.assertEqual(acc.pending[("app", "app", "system")], [5, 1])
        self.assertEqual(acc.pending[("unattributed:udp", "UDP traffic", "unknown")], [10, 3])

    def test_invalid_or_oversized_counters_do_not_override_a_valid_row(self):
        acc = network.TraceAccumulator()
        for _ in range(2):
            for value in ("42", "1e25", "-1", "inf", "3\t4", "bogus"):
                acc.observe_line(f"/bin/sample/1/1000\t2\t{value}")
            acc.finish_frame()
        self.assertEqual(acc.pending[("sample", "sample", "app")], [42, 2])

    def test_failed_flush_retains_pending_bytes_for_retry(self):
        accumulator = network.TraceAccumulator()
        accumulator.observe(("/usr/bin/curl", 10, 1000, 1000, 100))
        accumulator.finish_frame()
        with mock.patch.object(network, "connect", side_effect=sqlite3.OperationalError("busy")):
            with self.assertRaises(sqlite3.OperationalError):
                accumulator.flush(self.path, 100, 105)
        self.assertEqual(next(iter(accumulator.pending.values())), [1000, 100])
        accumulator.flush(self.path, 100, 105)
        self.assertFalse(accumulator.pending)

    def test_capture_commits_each_flush_and_follows_a_replaced_database(self):
        accumulator = network.TraceAccumulator()
        replacement = self.path.with_name("replacement.db")
        network.initialize(replacement)
        with contextlib.closing(network.CaptureWriter(self.path)) as writer:
            for second in (100, 105, 110):
                if second == 110:
                    replacement.replace(self.path)
                accumulator.pending["zen", "Zen", "app"] = [second, 1]
                accumulator.flush(self.path, second, second + 5, writer=writer)
                with database_connection(self.path) as reader:
                    reader.execute("BEGIN IMMEDIATE")
                    rows = reader.execute("SELECT SUM(rx_bytes) FROM network_samples").fetchone()
                    self.assertEqual(rows, ({100: 100, 105: 205, 110: 110}[second],))

    def test_capture_rolls_back_a_failed_batch_before_retrying(self):
        accumulator = network.TraceAccumulator()
        accumulator.pending["zen", "Zen", "app"] = [12, 1]
        accumulator.pending["test", "Test", "app"] = [-1, 2]
        with contextlib.closing(network.CaptureWriter(self.path)) as writer:
            with self.assertRaises(sqlite3.IntegrityError):
                accumulator.flush(self.path, 100, 105, writer=writer)
            with database_connection(self.path) as reader:
                self.assertEqual(reader.execute("SELECT COUNT(*) FROM network_samples").fetchone(), (0,))
            accumulator.pending["test", "Test", "app"][0] = 4
            accumulator.flush(self.path, 100, 105, writer=writer)
        with database_connection(self.path) as reader:
            self.assertEqual(reader.execute("SELECT SUM(rx_bytes), SUM(tx_bytes) FROM network_samples").fetchone(), (16, 3))

    def test_regular_reports_share_link_checks_and_a_stall_still_detects_disconnect(self):
        now = 100.0
        reports = iter([101.003, 102.006, 103.009])
        next_report = next(reports)
        wakeups = []
        with (
            mock.patch.object(network.subprocess, "Popen"),
            mock.patch.object(network.selectors, "DefaultSelector") as selector,
            mock.patch.object(network.os, "read", return_value=b"Refreshing:\n"),
            mock.patch.object(network, "physical_interfaces", side_effect=lambda: ["eth0"] if now < 104 else []),
            mock.patch.object(network, "LinkWatch") as watcher,
            mock.patch.object(network, "time") as clock,
        ):
            def wait(timeout):
                nonlocal now, next_report
                now = min(now + timeout, next_report)
                wakeups.append(now)
                self.assertLessEqual(len(wakeups), 8)
                if now < next_report:
                    return []
                next_report = next(reports, float("inf"))
                return [(mock.Mock(fd=1), None)]

            watcher.return_value.needs_scan.return_value = True
            clock.time.side_effect = clock.monotonic.side_effect = lambda: now
            selector.return_value.__enter__.return_value.select.side_effect = wait
            network.capture(self.path, Event(), ["eth0"], lambda: None)

        self.assertEqual(len(wakeups), 4)
        self.assertLessEqual(now, 104.06)
        with database_connection(self.path) as db:
            self.assertEqual(db.execute("SELECT * FROM network_coverage").fetchall(), [(100, 103)])

    def test_repeated_reports_keep_unknown_credit_and_handle_missing_rows(self):
        accumulator = network.TraceAccumulator()
        unknown = "unknown/0/0\t30\t100"
        app = "/bin/fixture/42/1000\t10\t20"

        def report(*rows):
            for row in rows:
                accumulator.observe_line(row)
            accumulator.finish_frame()

        report(unknown, app)
        accumulator.pending.clear()
        report(app, unknown, app)
        report(unknown, app)
        self.assertFalse(accumulator.pending)
        report("/bin/fixture/42/1000\t45\t130")
        self.assertEqual(list(accumulator.pending.values()), [[10, 5]])
        accumulator.pending.clear()
        report()
        report(app)
        self.assertEqual(list(accumulator.pending.values()), [[20, 10]])

    def test_sparse_report_uses_final_duplicate_and_handles_pid_reuse(self):
        acc = network.TraceAccumulator()

        def report(*lines):
            acc.pending.clear()
            for line in lines:
                acc.observe_line(line)
            acc.finish_frame()
            return dict(acc.pending)

        first = "/bin/first/1/1000\t20\t40"
        second = "/bin/second/2/1000\t10\t5"
        unknown = "unknown TCP/0/0\t4\t6"
        report(first, second, unknown)
        self.assertEqual(report("/bin/first/1/1000\t90\t41", first,
                                "/bin/second/2/1000\t11\t0", unknown),
                         {("second", "second", "app"): [0, 1]})
        self.assertEqual(report(first, "/bin/new/2/1000\t8\t13", unknown),
                         {("new", "new", "app"): [13, 8]})

    def test_unknown_credit_spans_apps_and_ignores_counter_resets(self):
        acc = network.TraceAccumulator()
        acc.observe_line("unknown UDP/0/0\t30\t100")
        acc.observe_line("/bin/first/1/1000\t90\t10")
        acc.finish_frame()
        acc.pending.clear()

        # The first app resets TX and takes 70 of the 100 unknown RX bytes.
        acc.observe_line("/bin/first/1/1000\t2\t80")
        acc.observe_line("/bin/second/2/1000\t40\t55")
        acc.finish_frame()
        self.assertEqual(dict(acc.pending), {("second", "second", "app"): [25, 10]})

    def test_capture_retries_locked_flush_without_restarting_the_helper(self):
        capture = Path(self.directory.name) / "native-fixture"
        capture.write_text(
            f"#!{sys.executable}\nimport time\nn=0\nwhile True:\n"
            " n+=1\n print('Refreshing:', flush=True)\n"
            " print(f'/usr/bin/zen/10/1000\\t{n*10}\\t{n*100}', flush=True)\n time.sleep(.03)\n"
        )
        capture.chmod(0o700)
        stop = Event()
        flush = network.TraceAccumulator.flush
        attempted = []
        with database_connection(self.path) as writer:
            def flush_with_one_lock(accumulator, path, start, end, **options):
                attempted.append(sum(rx for rx, _ in accumulator.pending.values()))
                if len(attempted) == 1:
                    writer.execute("BEGIN EXCLUSIVE")
                    try:
                        return flush(accumulator, path, start, end, **options)
                    finally:
                        writer.rollback()
                result = flush(accumulator, path, start, end, **options)
                stop.set()
                return result

            with (
                mock.patch.object(network, "CAPTURE_PATH", capture),
                mock.patch.object(network, "physical_interfaces", return_value=["eth0"]),
                mock.patch.object(network, "FLUSH_SECONDS", 1),
                mock.patch.object(network, "connect", side_effect=lambda path, **_: sqlite3.connect(path, timeout=0)),
                mock.patch.object(network.TraceAccumulator, "flush", flush_with_one_lock),
            ):
                network.capture(self.path, stop, ["eth0"], lambda: None)
        self.assertGreater(attempted[1], attempted[0])
        with database_connection(self.path) as db:
            self.assertEqual(db.execute("SELECT SUM(rx_bytes) FROM network_samples").fetchone(), (attempted[1],))

    def test_switch_interfaces_without_backoff_and_retry_real_failures(self):
        self.check_interface_change(eof_first=False)

    def test_interface_disappears_before_the_link_check(self):
        self.check_interface_change(eof_first=True)

    def check_interface_change(self, *, eof_first):
        stop = mock.Mock(wraps=Event())
        waits = []
        now = 100
        trace = b"Refreshing:\n/usr/bin/zen/10/1000\t10\t100\nRefreshing:\n"
        reads = iter([trace, b"", trace, b""] if eof_first else [trace, trace, b""])
        with (
            mock.patch.object(network, "CAPTURE_PATH", Path(sys.executable)),
            mock.patch.object(network.subprocess, "Popen") as spawn,
            mock.patch.object(network.selectors, "DefaultSelector") as create_selector,
            mock.patch.object(network.os, "read", side_effect=reads),
            mock.patch.object(network, "physical_interfaces", side_effect=[
                ["eth0", "wlan0"], ["wlan0"], ["wlan0"], ["wlan0"], ["wlan0"],
            ]),
            mock.patch.object(network, "LinkWatch") as watch,
            mock.patch.object(network, "time") as clock,
        ):
            def select(timeout):
                nonlocal now
                now += 1
                return [(mock.Mock(fd=1), None)]

            def wait(delay):
                waits.append((spawn.call_count, delay))
                if spawn.call_count >= 2:
                    stop.set()

            watch.return_value.needs_scan.side_effect = [not eof_first, True]
            clock.monotonic.side_effect = clock.time.side_effect = lambda: now
            stop.wait.side_effect = wait
            create_selector.return_value.__enter__.return_value.select.side_effect = select
            network.run_network_worker(self.path, stop)

        self.assertEqual(waits, [(2, 10)])
        self.assertEqual(spawn.call_count, 2)
        self.assertEqual(spawn.call_args_list[0].args[0][-2:], ["eth0", "wlan0"])
        self.assertEqual(spawn.call_args_list[1].args[0][-2:], ["-C", "wlan0"])
        with database_connection(self.path) as db:
            self.assertEqual(db.execute("SELECT SUM(rx_bytes), SUM(tx_bytes) FROM network_samples").fetchone(),
                             (200, 20))

    def test_worker_retries_a_locked_startup_with_the_helper_missing(self):
        db_path = Path(self.directory.name) / "locked-startup.db"
        stop = mock.Mock(wraps=Event())
        with database_connection(db_path) as writer:
            writer.execute("BEGIN EXCLUSIVE")
            waits = []

            def release_lock(delay):
                waits.append(delay)
                writer.rollback()
                if len(waits) == 2:
                    stop.set()

            stop.wait.side_effect = release_lock
            with (
                mock.patch.object(network, "CAPTURE_PATH", Path(self.directory.name) / "missing"),
                mock.patch.object(network, "connect", side_effect=lambda path, **_: sqlite3.connect(path, timeout=0)),
            ):
                network.run_network_worker(db_path, stop)
        self.assertEqual(len(waits), 2)
        with database_connection(db_path) as db:
            self.assertEqual(db.execute("SELECT state FROM network_status").fetchone(), ("stopped",))

    def test_worker_counts_each_helpers_completed_frames_once_after_exit(self):
        self.check_worker_capture_totals(lock_on_exit=False)

    def test_worker_preserves_completed_frames_if_helper_exit_flush_is_locked(self):
        self.check_worker_capture_totals(lock_on_exit=True)

    def test_worker_retries_locked_final_batch_on_shutdown(self):
        self.check_worker_capture_totals(lock_on_exit=True, shutdown=True)

    def check_worker_capture_totals(self, *, lock_on_exit, shutdown=False):
        capture = Path(self.directory.name) / "native-fixture"
        launches = capture.with_suffix(".launches")
        capture.write_text(
            f"#!{sys.executable}\nimport pathlib,sys,time\n"
            "launches=pathlib.Path(sys.argv[0]).with_suffix('.launches')\n"
            "restarted=launches.exists()\n"
            "with launches.open('a') as count: count.write('launch\\n')\n"
            "for n in range(1,4):\n"
            " print(f'Refreshing:\\n/usr/bin/zen/10/1000\\t{n*10}\\t{n*100}', flush=True)\n"
            "print('Refreshing:', flush=True)\n"
            "if restarted: time.sleep(20)\n"
        )
        capture.chmod(0o700)
        stop = mock.Mock(wraps=Event())

        def bound_retries(_delay):
            if stop.wait.call_count >= 3:
                stop.set()

        stop.wait.side_effect = bound_retries
        flush = network.TraceAccumulator.flush

        with database_connection(self.path) as writer:
            def finish_after_restart(accumulator, *args, **kwargs):
                if lock_on_exit and len(launches.read_text().splitlines()) == 1:
                    writer.execute("BEGIN EXCLUSIVE")
                    try:
                        if shutdown:
                            stop.set()
                        flush(accumulator, *args, **kwargs)
                    finally:
                        writer.rollback()
                else:
                    flush(accumulator, *args, **kwargs)
                    if len(launches.read_text().splitlines()) == 2:
                        stop.set()

            with (
                mock.patch.object(network, "CAPTURE_PATH", capture),
                mock.patch.object(network, "physical_interfaces", return_value=["eth0"]),
                mock.patch.object(network, "FLUSH_SECONDS", 1),
                mock.patch.object(network, "connect", side_effect=lambda path, **_: sqlite3.connect(path, timeout=0)),
                mock.patch.object(network.TraceAccumulator, "flush", finish_after_restart),
            ):
                network.run_network_worker(self.path, stop)
        self.assertEqual(launches.read_text().splitlines(), ["launch"] if shutdown else ["launch", "launch"])
        with database_connection(self.path) as db:
            expected = (300, 30) if shutdown else (600, 60)
            self.assertEqual(db.execute("SELECT SUM(rx_bytes),SUM(tx_bytes) FROM network_samples").fetchone(), expected)
            self.assertEqual(db.execute("SELECT state FROM network_status").fetchone(), ("stopped",))

    def check_capture_reads(self, reads, *, flush_seconds=5):
        # Model a pipe which stays readable through EOF, including after its
        # writer has exited. Keep trace parsing and SQLite writes real.
        with (
            mock.patch.object(network.subprocess, "Popen") as spawn,
            mock.patch.object(network.selectors, "DefaultSelector") as create_selector,
            mock.patch.object(network.os, "read") as read,
            mock.patch.object(network, "physical_interfaces", return_value=["eth0"]) as interfaces,
            mock.patch.object(network, "LinkWatch") as watcher,
            mock.patch.object(network, "FLUSH_SECONDS", flush_seconds),
            mock.patch.object(network, "time") as clock,
        ):
            watcher.return_value.needs_scan.return_value = True
            spawn.return_value.poll.return_value = None
            selector = create_selector.return_value.__enter__.return_value
            now = 100

            def select(timeout):
                nonlocal now
                now, payload, exited = next(reads)
                spawn.return_value.poll.return_value = 0 if exited else None
                read.return_value = payload
                return [] if payload is None else [(mock.Mock(fd=1), None)]

            selector.select.side_effect = select
            clock.time.side_effect = lambda: now
            clock.monotonic.side_effect = lambda: now
            with self.assertRaises(OSError):
                network.capture(self.path, Event(), ["eth0"], lambda: None)

            return interfaces.call_count

    def test_link_changes_are_coalesced_with_periodic_rescans(self):
        with mock.patch.object(network.socket, "socket") as create:
            link = create.return_value
            link.recv.side_effect = [
                BlockingIOError(), BlockingIOError(), b"a", b"b", BlockingIOError(),
                BlockingIOError(), BlockingIOError(), OSError("link unavailable"),
            ]
            with contextlib.closing(network.LinkWatch()) as watch:
                self.assertTrue(watch.needs_scan(100))
                self.assertFalse(watch.needs_scan(101))
                self.assertTrue(watch.needs_scan(102))
                self.assertFalse(watch.needs_scan(131))
                self.assertTrue(watch.needs_scan(132))
                self.assertTrue(watch.needs_scan(133))
                self.assertTrue(watch.needs_scan(134))
            link.close.assert_called_once()

    def test_no_netlink_permission_keeps_original_scan_schedule(self):
        with mock.patch.object(network.socket, "socket") as create:
            create.return_value.bind.side_effect = PermissionError()
            with contextlib.closing(network.LinkWatch()) as watch:
                self.assertTrue(watch.needs_scan(100))
                self.assertTrue(watch.needs_scan(101))
            create.return_value.close.assert_called_once()

    def test_only_active_physical_interfaces_count(self):
        root = Path(self.directory.name)
        for name, state in [("usb", "unknown"), ("en1", "up"), ("wlan", "down"), ("lo", "up")]:
            (root / name).mkdir()
            if name != "lo":
                (root / name / "device").mkdir()
            (root / name / "operstate").write_text(state + "\n")
        self.assertEqual(network.physical_interfaces(root), ["en1", "usb"])

    def test_fragmented_report_preserves_rows_and_limits_interface_scans(self):
        report = (b"Refreshing:\n/opt/caf\xc3\xa9/10/1000\t10\t100\n"
                  b"/usr/bin/zen/11/1000\t8\t50\nRefreshing:\n")
        checks = self.check_capture_reads(iter([
            *((101, bytes([byte]), False) for byte in report),
            (102, None, False),
            (102, b"", True),
        ]))
        self.assertEqual(checks, 2)
        with database_connection(self.path) as db:
            self.assertEqual(db.execute(
                "SELECT app_id, rx_bytes, tx_bytes FROM network_samples ORDER BY app_id"
            ).fetchall(), [("café", 100, 10), ("zen", 50, 8)])

    def test_multiple_frames_with_split_and_invalid_utf8(self):
        self.check_capture_reads(iter([
            (101, b"Refreshing:\n/opt/caf\xc3", False),
            (102, b"\xa9/2/1000\t4\t3\n/opt/a\xff/3/1000\t7\t1\nRefreshing:\n"
                  b"/opt/caf\xc3\xa9/2/1000\t4\t3\n/opt/a\xff/3/1000\t9\t2\n"
                  b"Refreshing:\n/opt/a\xff/3/1000\t100\t200", True),
            (103, b"", True),
        ]))
        with database_connection(self.path) as db:
            self.assertEqual(db.execute(
                "SELECT app_id, rx_bytes, tx_bytes FROM network_samples ORDER BY app_id"
            ).fetchall(), [("a\ufffd", 2, 9), ("café", 3, 4)])

    def test_capture_reads_completed_frames_through_eof(self):
        self.check_capture_reads(iter([
            (101, b"Refreshing:\n/usr/bin/zen/10/1000\t10\t100\n", True),
            (102, b"Refreshing:\n/usr/bin/zen/10/1000\t40\t400\n", True),
            (103, b"Refreshing:\n", True),
            (103, b"", True),
        ]))
        with database_connection(self.path) as db:
            self.assertEqual(db.execute("SELECT SUM(rx_bytes), SUM(tx_bytes) FROM network_samples").fetchone(), (400, 40))

    def test_capture_records_final_zero_traffic_coverage(self):
        self.check_capture_reads(iter([
            (101, b"Refreshing:\n", False),
            (103, b"Refreshing:\n", False),
            (104, b"", True),
        ]))
        with database_connection(self.path) as db:
            self.assertEqual(db.execute("SELECT started_at, ended_at FROM network_coverage").fetchall(), [(100, 103)])
            self.assertEqual(db.execute("SELECT COUNT(*) FROM network_samples").fetchone(), (0,))

    def test_capture_covers_only_observed_time_before_heartbeat_loss(self):
        self.check_capture_reads(iter([
            (101, b"Refreshing:\n/usr/bin/zen/10/1000\t40\t400\n", False),
            (103, b"Refreshing:\n", False),
            *((now, None, False) for now in range(104, 121)),
        ]))
        with database_connection(self.path) as db:
            self.assertEqual(db.execute("SELECT started_at, ended_at FROM network_coverage").fetchall(), [(100, 103)])
            self.assertEqual(db.execute("SELECT SUM(rx_bytes), SUM(tx_bytes) FROM network_samples").fetchone(), (400, 40))

    def test_capture_keeps_coverage_gap_after_a_wall_clock_jump(self):
        self.check_capture_reads(iter([
            (101, b"Refreshing:\n", False),
            (105, b"Refreshing:\n", False),
            (207, b"Refreshing:\n", False),
            (210, b"Refreshing:\n", False),
            (211, b"", True),
        ]))
        with database_connection(self.path) as db:
            self.assertEqual(db.execute("SELECT started_at, ended_at FROM network_coverage").fetchall(), [(100, 105), (207, 210)])

    def test_unknown_ownership_transfer_does_not_count_old_bytes_twice(self):
        accumulator = network.TraceAccumulator()
        accumulator.observe(("unknown TCP", 0, 0, 1000, 100))
        accumulator.finish_frame()
        accumulator.flush(self.path, 100, 105)
        accumulator.observe(("unknown TCP", 0, 0, 0, 0))
        accumulator.observe(("/usr/bin/curl", 10, 1000, 1500, 150))
        accumulator.finish_frame()
        accumulator.flush(self.path, 105, 110)
        with database_connection(self.path) as connection:
            self.assertEqual(connection.execute("SELECT SUM(rx_bytes), SUM(tx_bytes) FROM network_samples").fetchone(), (1500, 150))

    def test_fractional_activity_on_either_side_of_ist_midnight(self):
        midnight = datetime(2026, 10, 1, tzinfo=network.IST).timestamp()
        self.assertEqual(list(network.day_parts(midnight - 0.25, midnight + 0.5)),
                         [("2026-09-30", 0.25), ("2026-10-01", 0.5)])
        self.assertEqual(list(network.day_parts(midnight + 0.25, midnight + 0.75)),
                         [("2026-10-01", 0.5)])
        self.assertEqual(list(network.day_parts(midnight, midnight)), [])

    def test_smart_storage_keeps_activity_longer_and_preserves_saved_choice(self):
        now = datetime(2026, 12, 26, 18, tzinfo=network.IST)
        stamp = int(datetime(2026, 11, 1, tzinfo=network.IST).timestamp())
        with database_connection(self.path) as db:
            db.execute("INSERT INTO activity_samples VALUES (1,'2026-11-01T00:00:00','2026-11-01T00:01:00',NULL,'zen')")
            db.execute("INSERT INTO network_samples VALUES (?, 'zen','Zen','app',10,3)", (stamp,))
            db.execute("INSERT INTO network_coverage VALUES (?,?)", (stamp,stamp+5))
        self.assertEqual(network.compact_history(self.path, now), 2)
        with database_connection(self.path) as db:
            self.assertEqual(db.execute("SELECT count(*) FROM activity_samples").fetchone(), (1,))
            self.assertEqual(db.execute("SELECT observed_seconds FROM network_daily_coverage").fetchone(), (5,))
            self.assertEqual(db.execute("SELECT rx_bytes,tx_bytes FROM network_daily_summaries").fetchone(), (10,3))
            for table, date in [("history_maintenance","2026-09-26"), ("network_maintenance","2026-11-26")]:
                self.assertEqual(db.execute(f"SELECT compacted_before FROM {table}").fetchone()[0],date+"T00:00:00+05:30")
            db.execute("UPDATE history_policy SET mode='forever'")
        network.initialize(self.path)
        with database_connection(self.path) as db:
            self.assertEqual(db.execute("SELECT mode FROM history_policy").fetchone(), ("forever",))

    def test_history_policy_preserves_detail_or_removes_old_archives(self):
        now = datetime(2024, 5, 31, 14, tzinfo=network.IST)
        self.assertEqual(network.history_cutoff(now), datetime(2024, 2, 29, tzinfo=network.IST))
        with database_connection(self.path) as db:
            db.execute("UPDATE history_policy SET mode='forever'")
            db.execute("INSERT INTO network_samples VALUES (1, 'zen', 'Zen', 'app', 12, 4)")
            db.execute("INSERT INTO activity_daily_summaries VALUES ('2023-12-31','zen',60,1)")
            db.execute("INSERT INTO network_daily_coverage VALUES ('2024-02-29',60)")
        self.assertEqual(network.compact_history(self.path, now), 0)
        with database_connection(self.path) as db:
            self.assertEqual(db.execute("SELECT count(*) FROM network_samples").fetchone()[0], 1)
            db.execute("UPDATE history_policy SET mode='delete'")
        network.compact_history(self.path, now)
        self.assertEqual(network.compact_history(self.path, now), 0)
        with database_connection(self.path) as db:
            for table in ("activity_daily_summaries", "network_daily_summaries", "network_samples"):
                self.assertEqual(db.execute(f"SELECT count(*) FROM {table}").fetchone()[0], 0)
            self.assertEqual(db.execute("SELECT observed_seconds FROM network_daily_coverage").fetchone()[0], 60)

    def test_delete_policy_skips_transient_summaries_and_drains_small_batches(self):
        now = datetime(2026, 12, 26, 12, tzinfo=network.IST)
        with database_connection(self.path) as db:
            db.execute("UPDATE history_policy SET mode='delete'")
            for table in ("network_daily_summaries", "network_daily_coverage", "activity_daily_summaries"):
                db.execute(f"CREATE TRIGGER no_insert_{table} BEFORE INSERT ON {table} "
                           "BEGIN SELECT RAISE(ABORT, 'unneeded summary'); END")
            db.executemany("INSERT INTO network_samples VALUES (?, 'x', 'X', 'app', 1, 2)", [(100,), (110,), (120,)])
            db.execute("INSERT INTO network_coverage VALUES (100, 120)")
        self.assertEqual(network.compact_history(self.path, now, batch_size=2), 3)
        self.assertEqual(network.compact_history(self.path, now, batch_size=2), 1)
        self.assertEqual(network.compact_history(self.path, now, batch_size=2), 0)

    def test_compaction_preserves_totals_both_histories_and_is_idempotent(self):
        now = datetime(2026, 12, 26, 12, tzinfo=network.IST)
        old = int(datetime(2026, 9, 1, 12, tzinfo=network.IST).timestamp())
        recent = int(now.timestamp()) - 10
        with database_connection(self.path) as connection:
            connection.executemany("INSERT INTO network_samples VALUES (?, 'zen', 'Zen', 'app', ?, ?)", [(old, 1000, 100), (old + 5, 2000, 200), (recent, 500, 50)])
            connection.execute("INSERT INTO network_coverage VALUES (?, ?)", (old, old + 10))
            connection.executemany("INSERT INTO activity_samples VALUES (?, ?, ?, ?, 'zen')", [
                (1, '2026-09-01T23:59:00+05:30', '2026-09-02T00:01:00+05:30', None),
                (2, '2026-10-26T10:00:00+05:30', '2026-10-26T10:01:00+05:30', None),
                (3, '2026-09-01T12:00:00+05:30', None, '2026-10-26T12:00:00+05:30'),
            ])
        self.assertEqual(network.compact_history(self.path, now), 4)
        self.assertEqual(network.compact_history(self.path, now), 0)
        with database_connection(self.path) as connection:
            self.assertEqual(connection.execute("SELECT rx_bytes,tx_bytes FROM network_daily_summaries").fetchone(), (3000, 300))
            self.assertEqual(connection.execute("SELECT COUNT(*) FROM network_samples").fetchone()[0], 1)
            self.assertEqual(connection.execute("SELECT SUM(seconds) FROM activity_daily_summaries").fetchone()[0], 120)
            self.assertEqual(connection.execute("SELECT COUNT(*) FROM activity_daily_summaries").fetchone()[0], 2)
            self.assertEqual(connection.execute("SELECT COUNT(*) FROM activity_samples").fetchone()[0], 2)
            self.assertEqual(connection.execute("SELECT observed_seconds FROM network_daily_coverage").fetchone()[0], 10)

    def test_compaction_restarts_across_ist_midnight_and_skipped_days(self):
        now = datetime(2026, 12, 26, tzinfo=network.IST)
        midnight = int(datetime(2026, 9, 2, tzinfo=network.IST).timestamp())
        with database_connection(self.path) as db:
            db.executemany("INSERT INTO network_samples VALUES (?, 'zen', 'Zen', 'app', ?, ?)", [
                (midnight + 3 * 86400, 8, 80), (midnight - 1, 1, 10),
                (midnight, 2, 20), (midnight + 1, 4, 40),
            ])
            db.execute("INSERT INTO network_coverage VALUES (?, ?)", (midnight - 3, midnight + 7))
        self.assertEqual(network.compact_history(self.path, now, batch_size=2), 3)
        self.assertEqual(network.compact_history(self.path, now, batch_size=2), 2)
        self.assertEqual(network.compact_history(self.path, now), 0)
        with database_connection(self.path) as db:
            self.assertEqual(db.execute(
                "SELECT day, rx_bytes, tx_bytes FROM network_daily_summaries ORDER BY day"
            ).fetchall(), [("2026-09-01", 1, 10), ("2026-09-02", 6, 60), ("2026-09-05", 8, 80)])
            self.assertEqual(db.execute("SELECT * FROM network_daily_coverage ORDER BY day").fetchall(),
                             [("2026-09-01", 3), ("2026-09-02", 7)])

    def test_indexed_cutoff_keeps_local_day_and_crossing_coverage(self):
        now = datetime(2026, 12, 26, 12, tzinfo=network.IST)
        cutoff = int(datetime(2026, 11, 26, tzinfo=network.IST).timestamp())
        with database_connection(self.path) as db:
            db.execute("CREATE INDEX activity_samples_by_start ON activity_samples(sampled_at)")
            db.executemany("INSERT INTO activity_samples VALUES (?, ?, ?, NULL, 'zen')", [
                (1, "2026-09-26T08:28:00+14:00", "2026-09-26T08:29:00+14:00"),
                (2, "2026-09-25T18:29:00Z", "2026-09-25T18:31:00Z"),
                (3, "2026-09-26T01:00:00", "2026-09-26T01:30:00"),
            ])
            db.executemany("INSERT INTO network_coverage VALUES (?, ?)", [
                (cutoff - 10, cutoff), (cutoff - 1, cutoff + 1), (cutoff + 5, cutoff + 8),
            ])
        self.assertEqual(network.compact_history(self.path, now), 2)
        with database_connection(self.path) as db:
            self.assertEqual(db.execute("SELECT id FROM activity_samples ORDER BY id").fetchall(), [(2,), (3,)])
            self.assertEqual(db.execute("SELECT seconds FROM activity_daily_summaries").fetchone(), (60,))
            self.assertEqual(db.execute("SELECT observed_seconds FROM network_daily_coverage").fetchone(), (10,))

    def test_fractional_compaction_preserves_addition_order_across_batches(self):
        now = datetime(2027, 1, 27, tzinfo=network.IST)
        base = 70000.1
        with database_connection(self.path) as db:
            db.execute("INSERT INTO activity_daily_summaries VALUES ('2026-10-01','zen',?,7)", (base,))
            db.executemany("INSERT INTO activity_samples VALUES (?, ?, ?, NULL, 'zen')", [
                (i, f"2026-10-01T09:00:{i:02}", f"2026-10-01T09:00:{i:02}.100") for i in range(17)
            ])
            db.execute("INSERT INTO activity_samples VALUES "
                       "(18,'2026-10-01T23:59:59.750','2026-10-02T00:00:00.500',NULL,'zen')")
        for size in (8, 8, 2, 0):
            self.assertEqual(network.compact_history(self.path, now, batch_size=8), size)
        for _ in range(17):
            base += 0.1
        with database_connection(self.path) as db:
            self.assertEqual(db.execute(
                "SELECT seconds, interval_count FROM activity_daily_summaries ORDER BY day"
            ).fetchall(), [(base + 0.25, 25), (0.5, 1)])

    def test_summary_cache_flush_keeps_prior_totals(self):
        with database_connection(self.path) as db:
            network._merge_activity(db, [("2026-01-01", str(i % 600), 0.125) for i in range(1200)])
            self.assertEqual(db.execute(
                "SELECT COUNT(*) FROM activity_daily_summaries WHERE seconds=0.25 AND interval_count=2"
            ).fetchone(), (600,))

    def test_activity_batch_rolls_back_and_retries_across_midnight(self):
        now = datetime(2027, 1, 27, tzinfo=network.IST)
        with database_connection(self.path) as db:
            db.executemany("INSERT INTO activity_samples VALUES (?, ?, ?, NULL, 'zen')", [
                (1, "2026-10-01T23:59:59.750", "2026-10-02T00:00:00.500"),
                (2, "2026-10-02T00:00:01.000", "2026-10-02T00:00:02.250"),
            ])
            db.execute("CREATE TRIGGER stop_second BEFORE DELETE ON activity_samples "
                       "WHEN OLD.id=2 BEGIN SELECT RAISE(ABORT, 'disk failure'); END")
        with self.assertRaises(sqlite3.IntegrityError):
            network.compact_history(self.path, now)
        with database_connection(self.path) as db:
            self.assertEqual(db.execute("SELECT COUNT(*) FROM activity_samples").fetchone(), (2,))
            self.assertEqual(db.execute("SELECT COUNT(*) FROM activity_daily_summaries").fetchone(), (0,))
            db.execute("DROP TRIGGER stop_second")
        self.assertEqual(network.compact_history(self.path, now), 2)
        self.assertEqual(network.compact_history(self.path, now), 0)
        with database_connection(self.path) as db:
            self.assertEqual(db.execute(
                "SELECT day, seconds, interval_count FROM activity_daily_summaries ORDER BY day"
            ).fetchall(), [("2026-10-01", 0.25, 1), ("2026-10-02", 1.75, 2)])

    def test_delete_failure_rolls_back_summary_and_preserves_detail(self):
        with database_connection(self.path) as connection:
            connection.executescript("INSERT INTO network_samples VALUES (1, 'zen', 'Zen', 'app', 1000, 100); CREATE TRIGGER prevent_delete BEFORE DELETE ON network_samples BEGIN SELECT RAISE(ABORT, 'disk failure'); END;")
        with self.assertRaises(sqlite3.IntegrityError):
            network.compact_history(self.path)
        with database_connection(self.path) as connection:
            self.assertEqual(connection.execute("SELECT COUNT(*) FROM network_samples").fetchone()[0], 1)
            self.assertEqual(connection.execute("SELECT COUNT(*) FROM network_daily_summaries").fetchone()[0], 0)

    def test_network_cutoff_is_ist_and_keeps_thirty_days(self):
        now = datetime(2026, 10, 26, 12, tzinfo=network.IST)
        cutoff = int(datetime(2026, 9, 26, tzinfo=network.IST).timestamp())
        with database_connection(self.path) as connection:
            connection.executemany("INSERT INTO network_samples VALUES (?, 'zen', 'Zen', 'app', 10, 1)", [(cutoff - 1,), (cutoff,)])
        network.compact_history(self.path, now)
        with database_connection(self.path) as connection:
            self.assertEqual(connection.execute("SELECT sampled_at FROM network_samples").fetchone()[0], cutoff)
            self.assertEqual(connection.execute("SELECT day FROM network_daily_summaries").fetchone()[0], "2026-09-25")

    def test_retention_preserves_malformed_rows_and_keeps_archiving_eligible_rows(self):
        now = datetime(2026, 12, 26, 12, tzinfo=network.IST)
        with database_connection(self.path) as db:
            db.executemany("INSERT INTO activity_samples VALUES (?, ?, ?, NULL, 'zen')", [
                (1, "2026-09-01T12:00:00+05:30", "invalid end"),
                (2, "2026-09-02T12:00:00+05:30", ""),
                (3, "2026-09-03T12:00:00+05:30", "2026-09-03T12:00:02+05:30"),
                (4, "2026-09-25T22:00:00", None),
                (5, "2026-09-25T23:59:30+05:30", None),
            ])
        self.assertEqual(network.compact_history(self.path, now, batch_size=1), 1)
        self.assertEqual(network.compact_history(self.path, now, batch_size=1), 1)
        self.assertEqual(network.compact_history(self.path, now, batch_size=1), 0)
        with database_connection(self.path) as db:
            self.assertEqual(db.execute("SELECT id FROM activity_samples ORDER BY id").fetchall(), [(1,), (2,), (5,)])
            summaries = db.execute("SELECT day, seconds FROM activity_daily_summaries ORDER BY day").fetchall()
        self.assertEqual(summaries, [("2026-09-03", 2.0), ("2026-09-25", 60.0)])

    def test_offline_heartbeat_still_checks_for_reconnects_every_five_seconds(self):
        stop = mock.Mock(wraps=Event())
        now = 0

        def advance(delay):
            nonlocal now
            self.assertEqual(delay, 5)
            now += delay

        def connected(*args):
            stop.set()

        stop.wait.side_effect = advance
        with (
            mock.patch.object(network, "CAPTURE_PATH", Path(sys.executable)),
            mock.patch.object(network, "physical_interfaces", side_effect=[[]] * 24 + [["eth0"]]) as scan,
            mock.patch.object(network, "capture", side_effect=connected),
            mock.patch.object(network, "set_status", wraps=network.set_status) as status,
            mock.patch.object(network.time, "monotonic", side_effect=lambda: now),
        ):
            network.run_network_worker(self.path, stop)
        self.assertEqual(scan.call_count, 25)
        self.assertEqual([call.args[1] for call in status.call_args_list],
                         ["offline", "offline", "starting", "stopped"])

    def test_worker_only_advances_idle_maintenance_when_the_ist_cutoff_changes(self):
        begin = int(datetime(2026, 10, 26, tzinfo=network.IST).timestamp())
        now = begin
        stop = mock.Mock(wraps=Event())
        checkpoints = []

        def advance_clock(_delay):
            nonlocal now
            with database_connection(self.path) as db:
                checkpoints.append(db.execute("SELECT completed_at FROM history_maintenance").fetchone()[0])
            now += 6 * 3600
            if len(checkpoints) == 5:
                stop.set()

        stop.wait.side_effect = advance_clock
        with (
            mock.patch.object(network, "CAPTURE_PATH", Path(self.directory.name) / "missing"),
            mock.patch.object(network, "time") as clock,
            mock.patch.object(network, "datetime", wraps=datetime) as calendar,
        ):
            clock.time.side_effect = lambda: now
            clock.monotonic.side_effect = lambda: now
            calendar.now.side_effect = lambda _timezone: datetime.fromtimestamp(now, network.IST)
            network.run_network_worker(self.path, stop)
        self.assertEqual(checkpoints, [begin] * 4 + [begin + 86_400])

    def test_coverage_merges_contiguous_writes_but_keeps_gaps_and_ist_midnight(self):
        now = datetime(2026, 10, 26, 12, tzinfo=network.IST)
        start = int(datetime(2026, 9, 25, 23, 59, 50, tzinfo=network.IST).timestamp())
        accumulator = network.TraceAccumulator()
        for begin, end in ((0, 5), (5, 15), (15, 20), (15, 20)):
            accumulator.flush(self.path, start + begin, start + end)
        network.TraceAccumulator().flush(self.path, start + 35, start + 40)
        with database_connection(self.path) as db:
            rows = db.execute("SELECT started_at, ended_at FROM network_coverage").fetchall()
        self.assertEqual(rows, [(start, start + 10), (start + 10, start + 20), (start + 35, start + 40)])
        self.assertEqual(network.compact_history(self.path, now), 1)
        with database_connection(self.path) as db:
            self.assertEqual(db.execute("SELECT * FROM network_daily_coverage").fetchall(), [("2026-09-25", 10)])
            self.assertEqual(db.execute("SELECT SUM(ended_at - started_at) FROM network_coverage").fetchone(), (15,))

    def test_one_collector_records_screen_time_and_network_together(self):
        script = Path(__file__).resolve().parents[1] / "hyprtrack-monitor.py"
        spec = importlib.util.spec_from_file_location("combined_hyprtrack", script)
        collector = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(collector)
        # Fresh database uses the actual activity schema. Never touch the live DB.
        database = Path(self.directory.name) / "combined.db"
        capture = Path(self.directory.name) / "native-fixture"
        capture.write_text(
            f"#!{sys.executable}\nimport time\nn=0\nwhile True:\n"
            " n+=1\n print('Refreshing:', flush=True)\n"
            " print(f'/opt/zen/zen/10/1000\\t{n*10}\\t{n*100}', flush=True)\n time.sleep(.1)\n"
        )
        capture.chmod(0o755)

        def screen_events(tracker, stop, checkpoint_interval, _clock):
            tracker.observe(("code", "Existing screen behavior"), collector.now_ist(), address="abc")
            deadline = time.monotonic() + 4
            while time.monotonic() < deadline:
                with database_connection(database) as connection:
                    ready = connection.execute("SELECT COUNT(*) FROM sqlite_master WHERE name='network_samples'").fetchone()[0]
                    if ready and connection.execute("SELECT COUNT(*) FROM network_samples").fetchone()[0]:
                        break
                time.sleep(.05)
            stop.set()

        with mock.patch.object(network, "CAPTURE_PATH", capture), mock.patch.object(network, "physical_interfaces", return_value=["eth0"]), mock.patch.object(network, "FLUSH_SECONDS", 1), mock.patch.object(collector, "listen_for_events", side_effect=screen_events):
            collector.run(database)
        with database_connection(database) as connection:
            self.assertEqual(connection.execute("SELECT app_class FROM activity_samples").fetchone()[0], "code")
            self.assertGreater(connection.execute("SELECT SUM(rx_bytes) FROM network_samples").fetchone()[0], 0)
            self.assertEqual(connection.execute("SELECT state FROM network_status").fetchone()[0], "stopped")

    def test_missing_network_module_does_not_change_screen_time_collection(self):
        script = Path(__file__).resolve().parents[1] / "hyprtrack-monitor.py"
        spec = importlib.util.spec_from_file_location("screen_only_hyprtrack", script)
        collector = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(collector)
        database = Path(self.directory.name) / "screen-only.db"
        original_import = builtins.__import__

        def import_without_network(name, *args, **kwargs):
            if name == "hyprtrack_network":
                raise ImportError("missing companion")
            return original_import(name, *args, **kwargs)

        def screen_events(tracker, stop, checkpoint_interval, _clock):
            tracker.observe(("code", "Screen time survives"), collector.now_ist(), address="abc")
            tracker.checkpoint(collector.now_ist())
            stop.set()

        with mock.patch.object(builtins, "__import__", side_effect=import_without_network), mock.patch.object(collector, "listen_for_events", side_effect=screen_events):
            collector.run(database)
        with database_connection(database) as connection:
            row = connection.execute("SELECT app_class, ended_at, last_seen_at FROM activity_samples").fetchone()
            self.assertEqual(row[0], "code")
            self.assertIsNotNone(row[1])
            self.assertIsNotNone(row[2])


if __name__ == "__main__":
    unittest.main()
