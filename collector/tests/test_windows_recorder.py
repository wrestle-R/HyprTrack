"""Portable regression tests, with real OS integration covered by Windows CI."""
from pathlib import Path
import sys
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch
import tempfile
import sqlite3
import contextlib

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import hyprtrack_network as network
import windows_recorder as win
from windows_traffic import group


def counter(rx, tx):
    return SimpleNamespace(bytes_recv=rx, bytes_sent=tx)


class WindowsTests(unittest.TestCase):
    def test_network_resets_and_adapter_changes_never_import_old_counters(self):
        previous = {"Wi-Fi": counter(90, 400), "Old": counter(900, 1),
                    "Loopback Pseudo-Interface 1": counter(8, 1)}
        current = {"Wi-Fi": counter(140, 30), "Ethernet": counter(700, 1300),
                   "Loopback Pseudo-Interface 1": counter(980, 1000)}
        self.assertEqual(win.traffic(previous, current), {("adapter:wi-fi", "Wi-Fi", "system"): (50, 0)})

    def test_app_traffic_groups_browser_processes_and_preserves_unknown(self):
        self.assertEqual(group([SimpleNamespace(name=name, rx=rx, tx=tx) for name, rx, tx in (
            ("Browser.exe", 1, 200), ("Browser.exe", 3, 2), ("tool.EXE", 2000, 0), ("", 4, 5)
        )]), {("windows:browser.exe", "Browser", "app"): (4, 202),
              ("windows:tool.exe", "tool", "app"): (2000, 0),
              ("unknown", "Unattributed", "unknown"): (4, 5)})

    def test_switching_to_process_traffic_never_counts_two_sources(self):
        stop, source, stats = Mock(), Mock(), Mock()
        stop.is_set.side_effect = [False] * 5 + [True]
        error = PermissionError()
        error.winerror = 5
        rows = {("windows:app.exe", "app", "app"): (18, 7)}
        source.read.side_effect = [None, None, (rows, False), (rows, True), (rows, False)]
        stats.net_io_counters.side_effect = [{"Wi-Fi": counter(rx, 0)} for rx in (100, 120)]
        with tempfile.TemporaryDirectory() as folder, patch.object(win, "psutil", stats, create=True), \
             patch.object(win, "ProcessTraffic", side_effect=error), \
             patch.object(win, "ApprovedTraffic", return_value=source), \
             patch.object(win.time, "time", side_effect=[100, 105, 110, 190, 195]):
            path = Path(folder) / "history.db"
            network.initialize(path)
            win.capture(path, stop, lambda: None)
            source.close.assert_called_once()
            with contextlib.closing(sqlite3.connect(path)) as db:
                self.assertEqual(db.execute("SELECT app_id, sum(rx_bytes), sum(tx_bytes) "
                                            "FROM network_samples GROUP BY app_id ORDER BY app_id").fetchall(),
                                 [("adapter:wi-fi", 20, 0), ("windows:app.exe", 36, 14)])
                self.assertEqual(db.execute("SELECT detail FROM network_status").fetchone(), ("windows:partial",))
                self.assertEqual(db.execute("SELECT sum(ended_at-started_at) FROM network_coverage").fetchone(), (15,))

    @patch.object(win, "ApprovedTraffic", side_effect=OSError)
    @patch.object(win, "ProcessTraffic", side_effect=OSError)
    def test_network_coverage_excludes_sleep_and_first_sample(self, direct, approved):
        stop = Mock()
        stop.is_set.side_effect = [False] * 4 + [True]
        stats = Mock()
        stats.net_io_counters.side_effect = [{"Wi-Fi": counter(rx, 0)} for rx in (100, 120, 2000, 2015)]
        with tempfile.TemporaryDirectory() as folder, patch.object(win, "psutil", stats, create=True), \
             patch.object(win.time, "time", side_effect=[100, 105, 200, 205]):
            path = Path(folder) / "history.db"
            network.initialize(path)
            win.capture(path, stop, lambda: None)
            with contextlib.closing(sqlite3.connect(path)) as db:
                self.assertEqual(db.execute("SELECT sum(rx_bytes) FROM network_samples").fetchone(), (35,))
                self.assertEqual(db.execute("SELECT sum(ended_at-started_at) FROM network_coverage").fetchone(), (10,))

    def test_locked_desktop_records_no_title_and_pauses_at_last_observation(self):
        with patch.object(win, "active_desktop", return_value=False):
            self.assertIsNone(win.read_focus())
        tracker = Mock()
        stop = Mock()
        stop.is_set.side_effect = [False, False, False, True]
        clock = Mock()
        clock.now.side_effect = ["a", "b", "c"]
        with patch.object(win.time, "time", side_effect=[0, 0, 20, 21]), \
             patch.object(win, "wait", return_value=258, create=True), \
             patch.object(win, "read_focus", side_effect=[("1", "Code", "File"), None, ("2", "Browser", "Page")]):
            win.listen(tracker, stop, 15, clock, object())
        tracker.interrupt.assert_called_once()
        tracker.pause.assert_called_once_with("b")
        self.assertEqual(tracker.observe.call_count, 2)
        tracker.observe.assert_called_with(("Browser", "Page"), "c", address="2")

    def test_register_twice_disable_and_preserve_other_startup_entries(self):
        values = {"Example": "existing"}
        registry = Mock()
        registry.OpenKey.return_value = registry.CreateKeyEx.return_value = contextlib.nullcontext("key")
        def read(_, name):
            if name not in values:
                raise FileNotFoundError
            return values[name], 1
        registry.QueryValueEx.side_effect = read
        registry.SetValueEx.side_effect = lambda _, name, *args: values.update({name: args[-1]})
        registry.DeleteValue.side_effect = lambda _, name: values.pop(name)
        with patch.object(win, "winreg", registry, create=True), patch.object(sys, "frozen", True, create=True), \
             patch.object(sys, "executable", r"C:\Program Files\HyprTrack Desktop\collector\hyprtrack-recorder.exe"), \
             patch.object(win, "running", return_value=False) as active, \
             patch.object(win, "start_recorder") as start, patch.object(win, "stop_recorder"):
            self.assertEqual(win.login("status"), 2)
            win.login("resume")
            start.assert_not_called()
            start.side_effect = OSError
            with self.assertRaises(OSError):
                win.login("enable")
            self.assertNotIn(win.RUN_NAME, values)
            start.side_effect = None
            for _ in range(2):
                self.assertEqual(win.login("enable"), 0)
            self.assertEqual(values[win.RUN_NAME], f'"{sys.executable}"')
            self.assertEqual(win.login("status"), 3)
            active.return_value = True
            self.assertEqual(win.login("status"), 0)
            win.login("stop")
            win.login("resume")
            self.assertIn(win.RUN_NAME, values)
            win.login("disable")
            self.assertEqual(values, {"Example": "existing"})
            values[win.RUN_NAME] = "unrelated command"
            with self.assertRaises(OSError):
                win.login("enable")
            win.login("disable")
            self.assertEqual(values[win.RUN_NAME], "unrelated command")
