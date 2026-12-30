import contextlib
import importlib.util
import io
import json
import os
import socket
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from threading import Thread
from datetime import datetime
from pathlib import Path
from unittest import mock


PROJECT_ROOT = Path(__file__).resolve().parents[1]
SCRIPT_PATH = PROJECT_ROOT / "hyprtrack-monitor.py"


def load_hyprtrack():
    spec = importlib.util.spec_from_file_location("hyprtrack", SCRIPT_PATH)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class HyprTrackTests(unittest.TestCase):

    def test_no_arguments_starts_the_desktop_collector(self):
        hyprtrack = load_hyprtrack()
        with mock.patch.dict(os.environ, {"HYPRLAND_INSTANCE_SIGNATURE":"fixture"}), mock.patch.object(sys, "argv", ["hyprtrack-monitor.py"]), mock.patch.object(hyprtrack, "run") as run:
            self.assertEqual(hyprtrack.main(), 0)
            run.assert_called_once_with(hyprtrack.DEFAULT_DATABASE)

    def test_default_database_lives_next_to_script(self):
        hyprtrack = load_hyprtrack()

        self.assertEqual(
            hyprtrack.DEFAULT_DATABASE,
            SCRIPT_PATH.with_name("hyprtrack.db"),
        )

    def test_checkpoint_interval_matches_desktop_recovery_window(self):
        hyprtrack = load_hyprtrack()

        self.assertEqual(hyprtrack.CHECKPOINT_INTERVAL, 15)

    @mock.patch.dict(os.environ, HYPRLAND_INSTANCE_SIGNATURE="")
    def test_record_sample_stores_valid_active_window(self):
        hyprtrack = load_hyprtrack()
        active_window = {"class": "kitty", "title": "HyprTrack"}

        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "activity.db"
            completed = subprocess.CompletedProcess(
                ["hyprctl", "activewindow", "-j"],
                0,
                stdout=json.dumps(active_window),
                stderr="",
            )

            with mock.patch.object(
                hyprtrack.subprocess, "run", return_value=completed
            ):
                self.assertTrue(hyprtrack.record_sample(db_path))

            with contextlib.closing(sqlite3.connect(db_path)) as connection:
                row = connection.execute(
                    "SELECT sampled_at, app_class, window_title, window_full "
                    "FROM activity_samples"
                ).fetchone()

        self.assertIsNotNone(row)
        sampled_at = datetime.fromisoformat(row[0])
        self.assertEqual(sampled_at.utcoffset().total_seconds(), 5.5 * 60 * 60)
        self.assertEqual(row[1:], ("kitty", "Terminal", "HyprTrack"))

    def test_initialize_database_adds_window_full_to_legacy_schema(self):
        hyprtrack = load_hyprtrack()

        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "legacy.db"
            with contextlib.closing(sqlite3.connect(db_path)) as connection:
                connection.execute(
                    """
                    CREATE TABLE activity_samples (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        sampled_at TEXT NOT NULL,
                        app_class TEXT NOT NULL,
                        window_title TEXT NOT NULL
                    )
                    """
                )
                connection.commit()

            hyprtrack.initialize_database(db_path)

            with contextlib.closing(sqlite3.connect(db_path)) as connection:
                columns = {
                    row[1]
                    for row in connection.execute(
                        "PRAGMA table_info(activity_samples)"
                    )
                }

        self.assertIn("window_full", columns)
        self.assertIn("ended_at", columns)
        self.assertIn("last_seen_at", columns)
        self.assertIn("window_address", columns)

    def test_interval_index_survives_repeated_initialization(self):
        hyprtrack = load_hyprtrack()
        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "activity.db"
            tracker = hyprtrack.ActivityTracker(db_path)
            tracker.observe(("kitty", "one"), "2026-10-01T12:00:00+05:30")
            tracker.pause("2026-10-02T12:00:00+05:30")
            hyprtrack.initialize_database(db_path)
            with contextlib.closing(sqlite3.connect(db_path)) as db:
                rows = db.execute(
                    "SELECT window_full FROM activity_samples INDEXED BY activity_samples_by_end "
                    "WHERE ended_at >= ?", ("2026-10-02",)
                ).fetchall()
                starts = db.execute(
                    "SELECT window_full FROM activity_samples INDEXED BY activity_samples_by_start "
                    "WHERE sampled_at < ? ORDER BY sampled_at, id", ("2026-10-02",)
                ).fetchall()
            self.assertEqual(starts, [("one",)])
            self.assertEqual(rows, [("one",)])

    def test_recover_interrupted_activity_uses_last_checkpoint(self):
        hyprtrack = load_hyprtrack()

        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "activity.db"
            hyprtrack.initialize_database(db_path)
            with contextlib.closing(sqlite3.connect(db_path)) as connection:
                connection.execute(
                    """
                    INSERT INTO activity_samples (
                        sampled_at,
                        app_class,
                        window_title,
                        window_full,
                        ended_at,
                        last_seen_at
                    )
                    VALUES (?, ?, ?, ?, NULL, ?)
                    """,
                    (
                        "2026-06-14T10:00:00+05:30",
                        "code",
                        "VS Code",
                        "private title",
                        "2026-06-14T10:04:00+05:30",
                    ),
                )
                connection.commit()

            self.assertEqual(hyprtrack.recover_interrupted_activity(db_path), 1)

            with contextlib.closing(sqlite3.connect(db_path)) as connection:
                row = connection.execute(
                    "SELECT ended_at, last_seen_at FROM activity_samples"
                ).fetchone()

        self.assertEqual(
            row,
            (
                "2026-06-14T10:04:00+05:30",
                "2026-06-14T10:04:00+05:30",
            ),
        )

    def test_recovery_does_not_change_legacy_samples(self):
        hyprtrack = load_hyprtrack()

        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "activity.db"
            hyprtrack.initialize_database(db_path)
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
                    (
                        "2026-06-14T10:00:00+05:30",
                        "code",
                        "VS Code",
                        "private title",
                    ),
                )
                connection.commit()

            self.assertEqual(hyprtrack.recover_interrupted_activity(db_path), 0)

            with contextlib.closing(sqlite3.connect(db_path)) as connection:
                ended_at = connection.execute(
                    "SELECT ended_at FROM activity_samples"
                ).fetchone()[0]

        self.assertIsNone(ended_at)

    def test_tracker_checkpoints_without_creating_another_row(self):
        hyprtrack = load_hyprtrack()

        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "activity.db"
            tracker = hyprtrack.ActivityTracker(db_path)

            self.assertEqual(
                tracker.observe(
                    ("zen", "GitHub — Zen Browser"),
                    "2026-06-14T10:00:00+05:30",
                ),
                "started",
            )
            tracker.checkpoint("2026-06-14T10:01:00+05:30")

            with contextlib.closing(sqlite3.connect(db_path)) as connection:
                rows = connection.execute(
                    """
                    SELECT sampled_at, ended_at, last_seen_at
                    FROM activity_samples
                    """
                ).fetchall()

        self.assertEqual(
            rows,
            [
                (
                    "2026-06-14T10:00:00+05:30",
                    None,
                    "2026-06-14T10:01:00+05:30",
                )
            ],
        )

    def test_cached_writer_commits_each_window_and_releases_on_checkpoint(self):
        hyprtrack = load_hyprtrack()
        with tempfile.TemporaryDirectory() as temp_dir:
            path = Path(temp_dir) / "events.db"
            tracker = hyprtrack.ActivityTracker(path, cache_writes=True)
            first = "2026-06-14T10:00:00+05:30"
            changed = "2026-06-14T10:00:01+05:30"
            checkpoint = "2026-06-14T10:00:15+05:30"
            with contextlib.closing(sqlite3.connect(path, timeout=0)) as peer:
                tracker.observe(("kitty", "one"), first)
                self.assertEqual(peer.execute("SELECT window_full FROM activity_samples").fetchone(), ("one",))
                # A second writer must not wait for a cached transaction.
                with peer:
                    peer.execute("CREATE TABLE concurrent_writer(id INTEGER)")
                tracker.observe(("code", "two"), changed)
                self.assertEqual(peer.execute(
                    "SELECT window_full, ended_at FROM activity_samples ORDER BY id"
                ).fetchall(), [("one", changed), ("two", None)])
                self.assertTrue(tracker.checkpoint(checkpoint))
                self.assertEqual(peer.execute(
                    "SELECT last_seen_at FROM activity_samples WHERE ended_at IS NULL"
                ).fetchone(), (checkpoint,))
            # Linux must no longer hold the database open during idle periods.
            self.assertFalse(any(fd.resolve() == path for fd in Path("/proc/self/fd").iterdir()))
            tracker.close(checkpoint)

    def test_failed_switch_rolls_back_before_the_next_observation(self):
        hyprtrack = load_hyprtrack()
        with tempfile.TemporaryDirectory() as temp_dir:
            path = Path(temp_dir) / "events.db"
            tracker = hyprtrack.ActivityTracker(path, cache_writes=True)
            first = "2026-06-14T10:00:00+05:30"
            failed = "2026-06-14T10:00:01+05:30"
            retry = "2026-06-14T10:00:02+05:30"
            tracker.observe(("kitty", "one"), first)
            with contextlib.closing(sqlite3.connect(path, timeout=0)) as peer:
                peer.execute("CREATE TRIGGER reject_insert BEFORE INSERT ON activity_samples "
                             "BEGIN SELECT RAISE(ABORT, 'fixture error'); END")
                with self.assertRaises(sqlite3.IntegrityError):
                    tracker.observe(("code", "two"), failed)
                self.assertEqual(peer.execute("SELECT ended_at FROM activity_samples").fetchone(), (None,))
                peer.execute("DROP TRIGGER reject_insert")
                self.assertEqual(tracker.observe(("code", "two"), retry), "changed")
                tracker.interrupt()
                self.assertEqual(peer.execute(
                    "SELECT sampled_at, ended_at FROM activity_samples ORDER BY id"
                ).fetchall(), [(first, retry), (retry, retry)])

    def test_tracker_closes_previous_row_on_raw_title_change(self):
        hyprtrack = load_hyprtrack()

        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "activity.db"
            tracker = hyprtrack.ActivityTracker(db_path)

            tracker.observe(
                ("zen", "First video - YouTube — Zen Browser"),
                "2026-06-14T10:00:00+05:30",
            )
            self.assertEqual(
                tracker.observe(
                    ("zen", "Second video - YouTube — Zen Browser"),
                    "2026-06-14T10:02:00+05:30",
                ),
                "changed",
            )

            with contextlib.closing(sqlite3.connect(db_path)) as connection:
                rows = connection.execute(
                    """
                    SELECT window_title, window_full, ended_at, last_seen_at
                    FROM activity_samples
                    ORDER BY id
                    """
                ).fetchall()

        self.assertEqual(
            rows,
            [
                (
                    "YouTube",
                    "First video - YouTube — Zen Browser",
                    "2026-06-14T10:02:00+05:30",
                    "2026-06-14T10:02:00+05:30",
                ),
                (
                    "YouTube",
                    "Second video - YouTube — Zen Browser",
                    None,
                    "2026-06-14T10:02:00+05:30",
                ),
            ],
        )

    def test_tracker_ignores_duplicate_window_observations(self):
        hyprtrack = load_hyprtrack()

        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "activity.db"
            tracker = hyprtrack.ActivityTracker(db_path)
            window = ("kitty", "HyprTrack")

            tracker.observe(window, "2026-06-14T10:00:00+05:30")
            self.assertEqual(
                tracker.observe(window, "2026-06-14T10:00:10+05:30"),
                "unchanged",
            )

            with contextlib.closing(sqlite3.connect(db_path)) as connection:
                count = connection.execute(
                    "SELECT COUNT(*) FROM activity_samples"
                ).fetchone()[0]

        self.assertEqual(count, 1)

    def test_tracker_records_same_title_on_different_window_addresses(self):
        hyprtrack = load_hyprtrack()

        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "activity.db"
            tracker = hyprtrack.ActivityTracker(db_path)
            window = ("code", "HyprTrack - Visual Studio Code")

            tracker.observe(
                window,
                "2026-06-14T10:00:00.100+05:30",
                address="abc",
            )
            tracker.observe(
                window,
                "2026-06-14T10:00:00.200+05:30",
                address="def",
            )

            with contextlib.closing(sqlite3.connect(db_path)) as connection:
                rows = connection.execute(
                    """
                    SELECT window_address, sampled_at, ended_at
                    FROM activity_samples
                    ORDER BY id
                    """
                ).fetchall()

        self.assertEqual(
            rows,
            [
                (
                    "abc",
                    "2026-06-14T10:00:00.100+05:30",
                    "2026-06-14T10:00:00.200+05:30",
                ),
                (
                    "def",
                    "2026-06-14T10:00:00.200+05:30",
                    None,
                ),
            ],
        )

    def test_tracker_pauses_on_valid_no_window_state(self):
        hyprtrack = load_hyprtrack()

        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "activity.db"
            tracker = hyprtrack.ActivityTracker(db_path)
            tracker.observe(
                ("code", "HyprTrack - Visual Studio Code"),
                "2026-06-14T10:00:00+05:30",
            )

            self.assertTrue(
                tracker.pause("2026-06-14T10:03:00+05:30")
            )

            with contextlib.closing(sqlite3.connect(db_path)) as connection:
                row = connection.execute(
                    "SELECT ended_at, last_seen_at FROM activity_samples"
                ).fetchone()

        self.assertEqual(
            row,
            (
                "2026-06-14T10:03:00+05:30",
                "2026-06-14T10:03:00+05:30",
            ),
        )

    def test_tracker_interrupt_closes_at_last_checkpoint(self):
        hyprtrack = load_hyprtrack()

        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "activity.db"
            tracker = hyprtrack.ActivityTracker(db_path)
            tracker.observe(
                ("code", "HyprTrack - Visual Studio Code"),
                "2026-06-14T10:00:00+05:30",
            )
            tracker.checkpoint("2026-06-14T10:04:00+05:30")

            self.assertTrue(tracker.interrupt())

            with contextlib.closing(sqlite3.connect(db_path)) as connection:
                row = connection.execute(
                    "SELECT ended_at, last_seen_at FROM activity_samples"
                ).fetchone()

        self.assertEqual(
            row,
            (
                "2026-06-14T10:04:00+05:30",
                "2026-06-14T10:04:00+05:30",
            ),
        )

    def test_detects_wall_clock_gap_caused_by_suspend(self):
        hyprtrack = load_hyprtrack()

        self.assertTrue(
            hyprtrack.suspension_detected(
                previous_wall=100.0,
                current_wall=710.0,
                previous_monotonic=50.0,
                current_monotonic=60.0,
            )
        )
        self.assertFalse(
            hyprtrack.suspension_detected(
                previous_wall=100.0,
                current_wall=110.0,
                previous_monotonic=50.0,
                current_monotonic=60.0,
            )
        )

    def test_browser_title_stores_service_after_last_separator(self):
        hyprtrack = load_hyprtrack()

        cases = {
            "The Best Claire & Jay Moments | TBS - YouTube — Zen Browser": (
                "YouTube"
            ),
            "PC usage tracker with app monitoring - Claude — Zen Browser": (
                "Claude"
            ),
            "HyprTrack logger discussion - ChatGPT — Zen Browser": "ChatGPT",
        }

        for title, expected in cases.items():
            with self.subTest(title=title):
                self.assertEqual(
                    hyprtrack.normalize_window_title("zen", title),
                    expected,
                )

    def test_zen_recognizes_direct_service_titles(self):
        hyprtrack = load_hyprtrack()

        cases = {
            "WhatsApp — Zen Browser": "WhatsApp",
            "GitHub — Zen Browser": "GitHub",
            "Vercel — Zen Browser": "Vercel",
        }

        for title, expected in cases.items():
            with self.subTest(title=title):
                self.assertEqual(
                    hyprtrack.normalize_window_title("zen", title),
                    expected,
                )

    def test_zen_recognizes_github_repository_titles(self):
        hyprtrack = load_hyprtrack()

        self.assertEqual(
            hyprtrack.normalize_window_title(
                "zen",
                "Technode-system/php-dashboard — Zen Browser",
            ),
            "GitHub",
        )

    def test_zen_groups_personal_website_titles(self):
        hyprtrack = load_hyprtrack()

        titles = [
            "Running Out of Excuses — Zen Browser",
            "Russel Daniel Paul — Zen Browser",
            "Home | Blogs — Zen Browser",
        ]

        for title in titles:
            with self.subTest(title=title):
                self.assertEqual(
                    hyprtrack.normalize_window_title("zen", title),
                    "Personal Websites",
                )

    def test_brave_uses_the_same_browser_classification_as_zen(self):
        hyprtrack = load_hyprtrack()

        cases = {
            "Sign in - Claude - Brave Origin": "Claude",
            "Technode-system/php-dashboard - Brave Origin": "GitHub",
            "Problems - LeetCode - Brave Origin": "LeetCode",
            "Running Out of Excuses - Brave Origin": "Personal Websites",
            "WhatsApp - Brave Origin": "WhatsApp",
            "Vercel - Brave Origin": "Vercel",
        }

        for title, expected in cases.items():
            with self.subTest(title=title):
                self.assertEqual(
                    hyprtrack.normalize_window_title(
                        "brave-origin-nightly",
                        title,
                    ),
                    expected,
                )

    def test_zen_recognizes_leetcode_in_both_title_orders(self):
        hyprtrack = load_hyprtrack()

        titles = [
            (
                "LeetCode - The World's Leading Online Programming Learning "
                "Platform — Zen Browser"
            ),
            "Problems - LeetCode — Zen Browser",
        ]

        for title in titles:
            with self.subTest(title=title):
                self.assertEqual(
                    hyprtrack.normalize_window_title("zen", title),
                    "LeetCode",
                )

    def test_non_zen_window_stores_only_application_label(self):
        hyprtrack = load_hyprtrack()
        title = "hyprtrack-monitor.py - HyprTrack - Visual Studio Code"

        self.assertEqual(
            hyprtrack.normalize_window_title("code", title),
            "VS Code",
        )
        for app_class in ("com.microsoft.VSCode", "code-oss", "vscode"):
            with self.subTest(app_class=app_class):
                self.assertEqual(hyprtrack.normalize_window_title(app_class, title), "VS Code")

        self.assertEqual(
            hyprtrack.normalize_window_title(
                "kitty",
                "sleep 1 && hyprctl activewindow",
            ),
            "Terminal",
        )

    @mock.patch.dict(os.environ, HYPRLAND_INSTANCE_SIGNATURE="")
    def test_record_sample_skips_insert_when_hyprctl_fails(self):
        hyprtrack = load_hyprtrack()

        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "activity.db"
            stderr = io.StringIO()

            with (
                mock.patch.object(
                    hyprtrack.subprocess,
                    "run",
                    side_effect=subprocess.CalledProcessError(
                        1,
                        ["hyprctl", "activewindow", "-j"],
                        stderr="socket unavailable",
                    ),
                ),
                contextlib.redirect_stderr(stderr),
            ):
                self.assertFalse(hyprtrack.record_sample(db_path))

            with contextlib.closing(sqlite3.connect(db_path)) as connection:
                count = connection.execute(
                    "SELECT COUNT(*) FROM activity_samples"
                ).fetchone()[0]

        self.assertEqual(count, 0)
        self.assertIn("hyprctl failed", stderr.getvalue())

    @mock.patch.dict(os.environ, HYPRLAND_INSTANCE_SIGNATURE="")
    def test_record_sample_skips_insert_for_invalid_json(self):
        hyprtrack = load_hyprtrack()
        completed = subprocess.CompletedProcess(
            ["hyprctl", "activewindow", "-j"],
            0,
            stdout="{invalid",
            stderr="",
        )

        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "activity.db"
            stderr = io.StringIO()

            with (
                mock.patch.object(
                    hyprtrack.subprocess, "run", return_value=completed
                ),
                contextlib.redirect_stderr(stderr),
            ):
                self.assertFalse(hyprtrack.record_sample(db_path))

            with contextlib.closing(sqlite3.connect(db_path)) as connection:
                count = connection.execute(
                    "SELECT COUNT(*) FROM activity_samples"
                ).fetchone()[0]

        self.assertEqual(count, 0)
        self.assertIn("invalid JSON", stderr.getvalue())

    @mock.patch.dict(os.environ, HYPRLAND_INSTANCE_SIGNATURE="")
    def test_record_sample_skips_insert_for_missing_window_fields(self):
        hyprtrack = load_hyprtrack()
        completed = subprocess.CompletedProcess(
            ["hyprctl", "activewindow", "-j"],
            0,
            stdout=json.dumps({"class": "", "title": ""}),
            stderr="",
        )

        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "activity.db"
            stderr = io.StringIO()

            with (
                mock.patch.object(
                    hyprtrack.subprocess, "run", return_value=completed
                ),
                contextlib.redirect_stderr(stderr),
            ):
                self.assertFalse(hyprtrack.record_sample(db_path))

            with contextlib.closing(sqlite3.connect(db_path)) as connection:
                count = connection.execute(
                    "SELECT COUNT(*) FROM activity_samples"
                ).fetchone()[0]

        self.assertEqual(count, 0)

    def test_event_processor_records_rapid_focus_and_browser_title_changes(self):
        hyprtrack = load_hyprtrack()

        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "activity.db"
            tracker = hyprtrack.ActivityTracker(db_path)
            processor = hyprtrack.EventProcessor(
                tracker,
                {
                    "aaa": hyprtrack.WindowInfo(
                        "aaa",
                        "zen",
                        "First - YouTube — Zen Browser",
                    ),
                    "bbb": hyprtrack.WindowInfo(
                        "bbb",
                        "code",
                        "HyprTrack - Visual Studio Code",
                    ),
                },
            )

            processor.handle(
                "activewindowv2>>aaa",
                "2026-06-14T10:00:00.100+05:30",
            )
            processor.handle(
                "windowtitlev2>>aaa,Second - YouTube — Zen Browser",
                "2026-06-14T10:00:00.200+05:30",
            )
            processor.handle(
                "activewindowv2>>bbb",
                "2026-06-14T10:00:00.300+05:30",
            )

            with contextlib.closing(sqlite3.connect(db_path)) as connection:
                rows = connection.execute(
                    """
                    SELECT window_address, window_full, sampled_at, ended_at
                    FROM activity_samples
                    ORDER BY id
                    """
                ).fetchall()

        self.assertEqual(
            rows,
            [
                (
                    "aaa",
                    "First - YouTube — Zen Browser",
                    "2026-06-14T10:00:00.100+05:30",
                    "2026-06-14T10:00:00.200+05:30",
                ),
                (
                    "aaa",
                    "Second - YouTube — Zen Browser",
                    "2026-06-14T10:00:00.200+05:30",
                    "2026-06-14T10:00:00.300+05:30",
                ),
                (
                    "bbb",
                    "HyprTrack - Visual Studio Code",
                    "2026-06-14T10:00:00.300+05:30",
                    None,
                ),
            ],
        )

    def test_event_processor_ignores_duplicate_and_background_title_events(self):
        hyprtrack = load_hyprtrack()

        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "activity.db"
            tracker = hyprtrack.ActivityTracker(db_path)
            processor = hyprtrack.EventProcessor(
                tracker,
                {
                    "aaa": hyprtrack.WindowInfo(
                        "aaa",
                        "zen",
                        "Active - YouTube — Zen Browser",
                    ),
                    "bbb": hyprtrack.WindowInfo(
                        "bbb",
                        "zen",
                        "Background - GitHub — Zen Browser",
                    ),
                },
            )
            processor.handle(
                "activewindowv2>>aaa",
                "2026-06-14T10:00:00.100+05:30",
            )
            processor.handle(
                "windowtitlev2>>bbb,Changed - GitHub — Zen Browser",
                "2026-06-14T10:00:00.200+05:30",
            )
            processor.handle(
                "windowtitlev2>>aaa,Active - YouTube — Zen Browser",
                "2026-06-14T10:00:00.300+05:30",
            )

            with contextlib.closing(sqlite3.connect(db_path)) as connection:
                count = connection.execute(
                    "SELECT COUNT(*) FROM activity_samples"
                ).fetchone()[0]

        self.assertEqual(count, 1)

    def test_event_processor_updates_metadata_and_pauses_for_empty_focus(self):
        hyprtrack = load_hyprtrack()

        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "activity.db"
            tracker = hyprtrack.ActivityTracker(db_path)
            processor = hyprtrack.EventProcessor(tracker, {})

            processor.handle(
                "openwindow>>abc,1,kitty,Terminal",
                "2026-06-14T10:00:00.100+05:30",
            )
            processor.handle(
                "activewindowv2>>abc",
                "2026-06-14T10:00:00.200+05:30",
            )
            processor.handle(
                "activewindowv2>>",
                "2026-06-14T10:00:00.300+05:30",
            )
            processor.handle(
                "closewindow>>abc",
                "2026-06-14T10:00:00.400+05:30",
            )

            with contextlib.closing(sqlite3.connect(db_path)) as connection:
                row = connection.execute(
                    """
                    SELECT window_address, sampled_at, ended_at
                    FROM activity_samples
                    """
                ).fetchone()

        self.assertEqual(
            row,
            (
                "abc",
                "2026-06-14T10:00:00.200+05:30",
                "2026-06-14T10:00:00.300+05:30",
            ),
        )

    def test_event_processor_uses_recovery_only_for_unknown_active_address(self):
        hyprtrack = load_hyprtrack()

        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "activity.db"
            tracker = hyprtrack.ActivityTracker(db_path)
            recovered = hyprtrack.WindowInfo(
                "missing",
                "code",
                "Recovered - Visual Studio Code",
            )
            recovery = mock.Mock(return_value=recovered)
            processor = hyprtrack.EventProcessor(
                tracker,
                {},
                recover_active=recovery,
            )

            processor.handle(
                "activewindowv2>>missing",
                "2026-06-14T10:00:00.123+05:30",
            )

        recovery.assert_called_once_with("missing")

    def test_unresolved_focus_ends_the_previous_window_at_the_event(self):
        hyprtrack = load_hyprtrack()
        first = "2026-06-14T10:00:00.100+05:30"
        focus_changed = "2026-06-14T10:00:01.000+05:30"
        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "activity.db"
            tracker = hyprtrack.ActivityTracker(db_path)
            processor = hyprtrack.EventProcessor(
                tracker,
                {"aaa": hyprtrack.WindowInfo("aaa", "zen", "Previous")},
                recover_active=lambda _address: None,
            )
            processor.handle("activewindowv2>>aaa", first)
            processor.handle("activewindowv2>>bbb", focus_changed)
            tracker.checkpoint("2026-06-14T10:00:15.000+05:30")
            with contextlib.closing(sqlite3.connect(db_path)) as connection:
                row = connection.execute(
                    "SELECT window_address, ended_at, last_seen_at FROM activity_samples"
                ).fetchone()
        self.assertEqual(row, ("aaa", focus_changed, focus_changed))

    def test_late_window_metadata_starts_tracking_without_another_focus_event(self):
        hyprtrack = load_hyprtrack()
        appeared = "2026-06-14T10:00:01.000+05:30"
        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "activity.db"
            processor = hyprtrack.EventProcessor(hyprtrack.ActivityTracker(db_path), {})
            processor.handle("activewindowv2>>bbb", "2026-06-14T10:00:00.000+05:30")
            processor.handle("openwindow>>bbb,1,code,New title", appeared)
            with contextlib.closing(sqlite3.connect(db_path)) as connection:
                rows = connection.execute("SELECT window_address, sampled_at FROM activity_samples").fetchall()
        self.assertEqual(rows, [("bbb", appeared)])

    def test_stop_wakes_an_idle_socket_with_its_peer_still_open(self):
        hyprtrack = load_hyprtrack()
        stop = hyprtrack.CollectorStop()
        reader, peer = hyprtrack.socket.socketpair()
        with reader, peer:
            stop.reader = reader
            stop.set()
            self.assertTrue(stop.is_set())
            reader.settimeout(0.5)
            self.assertEqual(reader.recv(1), b"")

    def test_locked_start_waits_for_unlock_before_taking_a_focus_snapshot(self):
        hyprtrack = load_hyprtrack()
        window = hyprtrack.WindowInfo("aaa", "kitty", "After unlock")
        stale, fresh = mock.Mock(), mock.Mock()
        stale.recv.side_effect = [
            b"windowtitlev2>>aaa,Background change\nactivewindowv2>>aaa\n",
            b"activewindowv2>>aaa\n",
        ]
        fresh.recv.return_value = b""
        clock = mock.Mock()
        clock.now.return_value = "2026-06-14T10:00:20.000+05:30"
        with tempfile.TemporaryDirectory() as temp_dir:
            database = Path(temp_dir) / "activity.db"
            tracker = hyprtrack.ActivityTracker(database)
            stop = hyprtrack.CollectorStop()
            with (
                mock.patch.object(hyprtrack.socket, "socket", side_effect=[stale, fresh]),
                mock.patch.object(hyprtrack, "hyprland_event_socket_path", return_value=Path("/fixture")),
                mock.patch.object(hyprtrack, "session_locked", side_effect=[True, True, False, False]),
                mock.patch.object(hyprtrack, "query_clients", return_value={"aaa": window}),
                mock.patch.object(hyprtrack, "query_active_window", return_value=hyprtrack.ActiveWindowResult("active", window)),
                contextlib.closing(sqlite3.connect(database)) as db,
            ):
                hyprtrack.listen_for_events(tracker, stop, 15, clock)
                self.assertEqual(db.execute("SELECT COUNT(*) FROM activity_samples").fetchone(), (0,))
                with self.assertRaises(ConnectionError):
                    hyprtrack.listen_for_events(tracker, stop, 15, clock)
                self.assertEqual(db.execute("SELECT window_full FROM activity_samples").fetchall(), [("After unlock",)])

    def test_lock_reply_handles_supported_and_older_compositors(self):
        hyprtrack = load_hyprtrack()
        for reply, locked in [(b'{"locked": true}', True), (b'{"locked": false}', False), (b"unknown request", False)]:
            with (
                self.subTest(reply=reply),
                mock.patch.object(hyprtrack, "hyprland_event_socket_path", return_value=Path("/fixture/.socket2.sock")),
                mock.patch.object(hyprtrack.socket, "socket") as socket,
            ):
                socket.return_value.__enter__.return_value.makefile.return_value = io.BytesIO(reply)
                self.assertIs(hyprtrack.session_locked(), locked)

    def test_socket_preserves_split_unicode_and_checkpoints_on_disconnect(self):
        hyprtrack = load_hyprtrack()
        first = "2026-06-14T10:00:00.000+05:30"
        changed = "2026-06-14T10:00:01.000+05:30"
        native_socket = mock.Mock()
        native_socket.recv.side_effect = [
            b"workspace>>3\nwindowtitle>>aaa\nwindowtitlev2>>aaa,Caf\xc3",
            b"\xa9\nactivewindow>>zen,Caf\xc3\xa9\n", b"",
        ]
        window = hyprtrack.WindowInfo("aaa", "zen", "Previous")
        clock = mock.Mock()
        clock.now.side_effect = [first, changed]
        stop = hyprtrack.CollectorStop()
        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "activity.db"
            tracker = hyprtrack.ActivityTracker(db_path)
            with (
                mock.patch.object(hyprtrack.socket, "socket", return_value=native_socket),
                mock.patch.object(hyprtrack, "session_locked", return_value=False),
                mock.patch.object(hyprtrack, "hyprland_event_socket_path", return_value=Path("/fixture")),
                mock.patch.object(hyprtrack, "query_clients", return_value={"aaa": window}),
                mock.patch.object(hyprtrack, "query_active_window", return_value=hyprtrack.ActiveWindowResult("active", window)),
                self.assertRaises(ConnectionError),
            ):
                hyprtrack.listen_for_events(tracker, stop, 15, clock)
            with contextlib.closing(sqlite3.connect(db_path)) as connection:
                rows = connection.execute(
                    "SELECT window_full, sampled_at, ended_at FROM activity_samples ORDER BY id"
                ).fetchall()
        self.assertEqual(rows, [("Previous", first, changed), ("Café", changed, changed)])

    def test_suspend_reopens_the_event_socket_before_attributing_resume(self):
        hyprtrack = load_hyprtrack()
        before = "2026-06-14T10:00:00.000+05:30"
        after = "2026-06-14T10:10:00.000+05:30"
        old_socket = mock.Mock()
        old_socket.recv.return_value = b"activewindowv2>>old\n"
        new_socket = mock.Mock()
        new_socket.recv.return_value = b""
        remembered = hyprtrack.WindowInfo("old", "zen", "Before suspend")
        resumed = hyprtrack.WindowInfo("new", "kitty", "After resume")
        clock = mock.Mock()
        clock.now.side_effect = [before, after]
        stop = hyprtrack.CollectorStop()
        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "activity.db"
            tracker = hyprtrack.ActivityTracker(db_path)
            with (
                mock.patch.object(hyprtrack.socket, "socket", side_effect=[old_socket, new_socket]),
                mock.patch.object(hyprtrack, "session_locked", return_value=False),
                mock.patch.object(hyprtrack, "hyprland_event_socket_path", return_value=Path("/fixture")),
                mock.patch.object(hyprtrack, "query_clients", return_value={"old": remembered, "new": resumed}),
                mock.patch.object(hyprtrack, "query_active_window", side_effect=[
                    hyprtrack.ActiveWindowResult("active", remembered),
                    hyprtrack.ActiveWindowResult("active", resumed),
                ]),
                mock.patch.object(hyprtrack, "time") as clock_source,
            ):
                # Wall time stayed flat after RTC correction, but boot time advanced.
                clock_source.time.return_value = 100.0
                clock_source.monotonic.return_value = 10.0
                clock_source.clock_gettime.side_effect = [100.0, 700.0, 700.0, 700.0]
                hyprtrack.listen_for_events(tracker, stop, 15, clock)
                with self.assertRaises(ConnectionError):
                    hyprtrack.listen_for_events(tracker, stop, 15, clock)
            with contextlib.closing(sqlite3.connect(db_path)) as connection:
                rows = connection.execute(
                    "SELECT window_address, sampled_at, ended_at FROM activity_samples ORDER BY id"
                ).fetchall()
        self.assertEqual(rows, [("old", before, before), ("new", after, after)])

    def test_checkpoint_recovers_when_the_first_focus_snapshot_fails(self):
        hyprtrack = load_hyprtrack()
        active = hyprtrack.WindowInfo("aaa", "kitty", "Existing window")
        observed = "2026-06-14T10:00:15.000+05:30"
        event_socket = mock.Mock()
        event_socket.recv.side_effect = [hyprtrack.socket.timeout, b""]
        clock = mock.Mock()
        clock.now.return_value = observed
        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "activity.db"
            with (
                mock.patch.object(hyprtrack.socket, "socket", return_value=event_socket),
                mock.patch.object(hyprtrack, "session_locked", return_value=False),
                mock.patch.object(hyprtrack, "hyprland_event_socket_path", return_value=Path("/fixture")),
                mock.patch.object(hyprtrack, "query_clients", return_value={"aaa": active}),
                mock.patch.object(hyprtrack, "query_active_window", side_effect=[
                    hyprtrack.ActiveWindowResult("error"),
                    hyprtrack.ActiveWindowResult("active", active),
                ]),
                mock.patch.object(hyprtrack, "time") as clock_source,
                self.assertRaises(ConnectionError),
            ):
                clock_source.monotonic.side_effect = [0.0, 0.0, 0.0, 15.0, 15.0, 15.0, 15.0]
                clock_source.time.side_effect = [100.0, 115.0, 115.0]
                clock_source.clock_gettime.side_effect = [100.0, 115.0, 115.0]
                hyprtrack.listen_for_events(hyprtrack.ActivityTracker(db_path), hyprtrack.CollectorStop(), 15, clock)
            with contextlib.closing(sqlite3.connect(db_path)) as connection:
                rows = connection.execute("SELECT window_address, sampled_at, ended_at FROM activity_samples").fetchall()
        self.assertEqual(rows, [("aaa", observed, observed)])

    def test_shutdown_keeps_activity_ordered_when_wall_clock_moves_back(self):
        hyprtrack = load_hyprtrack()
        before = datetime.fromisoformat("2026-06-14T10:00:10+05:30")
        after = datetime.fromisoformat("2026-06-14T10:00:05+05:30")

        def record_until_stop(tracker, stop, _checkpoint_interval, clock):
            tracker.observe(("kitty", "Previous"), clock.now(), address="aaa")
            stop.set()

        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "activity.db"
            with (
                mock.patch.object(hyprtrack, "listen_for_events", side_effect=record_until_stop),
                mock.patch.object(hyprtrack, "datetime") as wall_clock,
                mock.patch.dict(sys.modules, {"hyprtrack_network": None}),
            ):
                wall_clock.now.side_effect = [before, after]
                hyprtrack.run(db_path)
            with contextlib.closing(sqlite3.connect(db_path)) as connection:
                sampled_at, ended_at = connection.execute(
                    "SELECT sampled_at, ended_at FROM activity_samples"
                ).fetchone()
        self.assertGreaterEqual(datetime.fromisoformat(ended_at), datetime.fromisoformat(sampled_at))

    def test_collector_recovers_after_a_locked_checkpoint(self):
        hyprtrack = load_hyprtrack()
        start = "2026-06-14T10:00:00.000+05:30"
        resumed = "2026-06-14T10:00:20.000+05:30"
        ended = "2026-06-14T10:00:30.000+05:30"
        connect = sqlite3.connect
        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "activity.db"
            with contextlib.closing(connect(db_path)) as writer:
                def locked_checkpoint(tracker, _stop, _interval, _clock):
                    tracker.observe(("kitty", "Before lock"), start)
                    writer.execute("BEGIN EXCLUSIVE")
                    tracker.checkpoint("2026-06-14T10:00:15.000+05:30")

                def resume_tracking(tracker, stop, _interval, _clock):
                    tracker.observe(("code", "After lock"), resumed)
                    stop.set()

                readers = iter([locked_checkpoint, resume_tracking])
                stop = mock.Mock(wraps=hyprtrack.CollectorStop())
                stop.wait.side_effect = lambda _delay: writer.rollback()
                with (
                    mock.patch.dict(sys.modules, {"hyprtrack_network": None}),
                    mock.patch.object(hyprtrack, "CollectorStop", return_value=stop),
                    mock.patch.object(hyprtrack, "listen_for_events",
                                      side_effect=lambda *args: next(readers)(*args)),
                    mock.patch.object(sqlite3, "connect", side_effect=lambda path: connect(path, timeout=0)),
                    mock.patch.object(hyprtrack, "datetime") as wall_clock,
                ):
                    wall_clock.now.return_value = datetime.fromisoformat(ended)
                    hyprtrack.run(db_path)
                rows = writer.execute(
                    "SELECT window_full, sampled_at, ended_at FROM activity_samples ORDER BY id"
                ).fetchall()
        self.assertEqual(rows[0], ("Before lock", start, start))
        self.assertEqual(rows[1], ("After lock", resumed, ended))

    def test_now_ist_preserves_milliseconds(self):
        hyprtrack = load_hyprtrack()

        with mock.patch.object(hyprtrack, "datetime") as fake_datetime:
            fake_datetime.now.return_value = datetime.fromisoformat(
                "2026-06-14T10:00:00.123456+05:30"
            )
            self.assertEqual(
                hyprtrack.now_ist(),
                "2026-06-14T10:00:00.123+05:30",
            )

    @mock.patch.dict(os.environ, HYPRLAND_INSTANCE_SIGNATURE="")
    def test_query_clients_builds_address_metadata_map(self):
        hyprtrack = load_hyprtrack()
        completed = subprocess.CompletedProcess(
            ["hyprctl", "clients", "-j"],
            0,
            stdout=json.dumps(
                [
                    {
                        "address": "0xABC",
                        "class": "zen",
                        "title": "GitHub — Zen Browser",
                    },
                    {"address": "", "class": "code", "title": "Ignored"},
                ]
            ),
            stderr="",
        )

        with mock.patch.object(
            hyprtrack.subprocess,
            "run",
            return_value=completed,
        ):
            windows = hyprtrack.query_clients()

        self.assertEqual(
            windows,
            {
                "abc": hyprtrack.WindowInfo(
                    "abc",
                    "zen",
                    "GitHub — Zen Browser",
                )
            },
        )

    def test_session_snapshots_use_control_socket_and_handle_split_json(self):
        hyprtrack = load_hyprtrack()
        window = {"address": "0xABC", "class": "kitty", "title": "Ω" * 40000}
        requests = []
        with tempfile.TemporaryDirectory() as root, socket.socket(socket.AF_UNIX) as server:
            directory = Path(root) / "hypr/test"
            directory.mkdir(parents=True)
            server.bind(str(directory / ".socket.sock"))
            server.listen()
            server.settimeout(3)

            def respond():
                for data in (window, [window], {}, None, "invalid"):
                    with server.accept()[0] as client:
                        requests.append(client.recv(128))
                        payload = json.dumps(data, ensure_ascii=False).encode()
                        client.sendall(payload if data != "invalid" else b"{")

            worker = Thread(target=respond, daemon=True)
            worker.start()
            with (
                mock.patch.dict(os.environ, XDG_RUNTIME_DIR=root, HYPRLAND_INSTANCE_SIGNATURE="test"),
                mock.patch.object(hyprtrack.subprocess, "run", side_effect=AssertionError),
                contextlib.redirect_stderr(io.StringIO()),
            ):
                result = hyprtrack.query_active_window()
                self.assertEqual(result.window, hyprtrack.WindowInfo("abc", "kitty", window["title"]))
                self.assertEqual(hyprtrack.query_clients(), {"abc": result.window})
                self.assertEqual(hyprtrack.query_active_window().status, "none")
                self.assertEqual(hyprtrack.query_clients(), {})
                self.assertEqual(hyprtrack.query_active_window().status, "error")
            worker.join(3)
        self.assertEqual(requests, [b"j/activewindow", b"j/clients", b"j/activewindow",
                                    b"j/clients", b"j/activewindow"])

    def test_snapshot_timeout_does_not_report_an_empty_desktop(self):
        hyprtrack = load_hyprtrack()
        with tempfile.TemporaryDirectory() as root, socket.socket(socket.AF_UNIX) as server:
            directory = Path(root) / "hypr/test"
            directory.mkdir(parents=True)
            server.bind(str(directory / ".socket.sock"))
            server.listen()
            with (
                mock.patch.dict(os.environ, XDG_RUNTIME_DIR=root, HYPRLAND_INSTANCE_SIGNATURE="test"),
                mock.patch.object(hyprtrack, "HYPRCTL_TIMEOUT", 0.05),
                contextlib.redirect_stderr(io.StringIO()),
            ):
                self.assertEqual(hyprtrack.query_active_window().status, "error")
                self.assertEqual(hyprtrack.query_clients(), {})

    def test_instance_lock_rejects_second_collector(self):
        hyprtrack = load_hyprtrack()

        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "activity.db"
            with hyprtrack.instance_lock(db_path):
                with self.assertRaisesRegex(
                    OSError,
                    "already running",
                ):
                    with hyprtrack.instance_lock(db_path):
                        pass

    def test_once_cli_creates_database_at_requested_path(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "custom.db"
            fake_bin = Path(temp_dir) / "bin"
            fake_bin.mkdir()
            fake_hyprctl = fake_bin / "hyprctl"
            fake_hyprctl.write_text(
                "#!/bin/sh\n"
                "printf '%s\\n' "
                '\'{"class":"foot","title":"Terminal"}\'\n',
                encoding="utf-8",
            )
            fake_hyprctl.chmod(0o755)

            env = {"PATH": f"{fake_bin}:{Path('/usr/bin')}", "PYTHONPATH": ""}
            result = subprocess.run(
                [
                    sys.executable,
                    str(SCRIPT_PATH),
                    "--once",
                    "--db",
                    str(db_path),
                ],
                capture_output=True,
                text=True,
                env=env,
                check=False,
            )

            self.assertEqual(result.returncode, 0, result.stderr)
            with contextlib.closing(sqlite3.connect(db_path)) as connection:
                row = connection.execute(
                    "SELECT app_class, window_title FROM activity_samples"
                ).fetchone()

        self.assertEqual(row, ("foot", "foot"))

    def test_socket_burst_commits_once_in_order_and_preserves_rollback_mode(self):
        hyprtrack = load_hyprtrack()
        connect = sqlite3.connect
        commits = 0

        class CountingConnection(sqlite3.Connection):
            def commit(self):
                nonlocal commits
                commits += 1
                return super().commit()

        windows = {
            f"w{i}": hyprtrack.WindowInfo(f"w{i}", "zen" if i % 2 == 0 else "code", f"Title {i}")
            for i in range(12)
        }
        payload = "".join(f"activewindowv2>>w{i}\n" for i in range(12)).encode()
        timestamps = [f"2026-06-14T10:00:00.{i:03d}+05:30" for i in range(13)]
        event_socket = mock.Mock()
        event_socket.recv.side_effect = [payload, b""]
        clock = mock.Mock()
        clock.now.side_effect = timestamps
        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "burst.db"
            tracker = hyprtrack.ActivityTracker(db_path, cache_writes=True)
            with contextlib.closing(connect(db_path)) as peer:
                self.assertEqual(peer.execute("PRAGMA journal_mode").fetchone()[0], "delete")
                self.assertEqual(peer.execute("PRAGMA synchronous").fetchone()[0], 2)
                tracker.observe(("kitty", "Initial"), timestamps[0], address="init")
                tracker.checkpoint(timestamps[0])
                commits = 0
                with (
                    mock.patch.object(
                        sqlite3,
                        "connect",
                        side_effect=lambda path: connect(path, factory=CountingConnection),
                    ),
                    mock.patch.object(hyprtrack.socket, "socket", return_value=event_socket),
                    mock.patch.object(hyprtrack, "session_locked", return_value=False),
                    mock.patch.object(hyprtrack, "hyprland_event_socket_path", return_value=Path("/fixture")),
                    mock.patch.object(hyprtrack, "query_clients", return_value=windows),
                    mock.patch.object(
                        hyprtrack,
                        "query_active_window",
                        return_value=hyprtrack.ActiveWindowResult("none"),
                    ),
                    self.assertRaises(ConnectionError),
                ):
                    hyprtrack.listen_for_events(tracker, hyprtrack.CollectorStop(), 15, clock)
                self.assertEqual(commits, 1)
                rows = peer.execute(
                    "SELECT window_address, window_full, sampled_at, ended_at, last_seen_at "
                    "FROM activity_samples ORDER BY id"
                ).fetchall()
            self.assertEqual(len(rows), 13)
            self.assertEqual(rows[0], ("init", "Initial", timestamps[0], timestamps[0], timestamps[0]))
            for i in range(12):
                expected_end = timestamps[i + 2] if i < 11 else timestamps[12]
                self.assertEqual(
                    rows[i + 1],
                    (f"w{i}", f"Title {i}", timestamps[i + 1], expected_end, expected_end),
                )

    def test_batch_rollback_restores_in_memory_state_and_closes_writer(self):
        hyprtrack = load_hyprtrack()
        t0 = "2026-06-14T10:00:00.000+05:30"
        t1 = "2026-06-14T10:00:01.000+05:30"
        t2 = "2026-06-14T10:00:02.000+05:30"
        t3 = "2026-06-14T10:00:03.000+05:30"
        t4 = "2026-06-14T10:00:04.000+05:30"
        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "rollback.db"
            tracker = hyprtrack.ActivityTracker(db_path, cache_writes=True)
            tracker.observe(("kitty", "base"), t0, address="a0")
            base_id = tracker.current_id
            base_window = tracker.current_window
            with contextlib.closing(sqlite3.connect(db_path, timeout=0)) as peer:
                peer.execute(
                    "CREATE TRIGGER reject_bad BEFORE INSERT ON activity_samples "
                    "WHEN NEW.window_full = 'bad' BEGIN SELECT RAISE(ABORT, 'boom'); END"
                )
                with self.assertRaises(sqlite3.IntegrityError):
                    with tracker.batch():
                        tracker.observe(("code", "one"), t1, address="a1")
                        tracker.pause(t2)
                        tracker.observe(("zen", "bad"), t3, address="a2")
                self.assertEqual(tracker.current_id, base_id)
                self.assertEqual(tracker.current_window, base_window)
                self.assertIsNone(tracker._writer)
                # Only peer may hold the database open after rollback.
                self.assertEqual(
                    sum(1 for fd in Path("/proc/self/fd").iterdir() if fd.resolve() == db_path),
                    1,
                )
                self.assertEqual(
                    peer.execute("SELECT id, window_full, ended_at FROM activity_samples ORDER BY id").fetchall(),
                    [(base_id, "base", None)],
                )
                # Verify subsequent writes and interrupt still chain from the restored row.
                tracker.observe(("code", "recovered"), t4, address="a3")
                tracker.interrupt()
                self.assertEqual(
                    peer.execute("SELECT window_full, sampled_at, ended_at FROM activity_samples ORDER BY id").fetchall(),
                    [("base", t0, t4), ("recovered", t4, t4)],
                )

    def test_batch_failed_commit_rolls_back_on_reader_lock_and_recovers(self):
        hyprtrack = load_hyprtrack()
        connect = sqlite3.connect
        t0 = "2026-06-14T10:00:00.000+05:30"
        t1 = "2026-06-14T10:00:01.000+05:30"
        t2 = "2026-06-14T10:00:02.000+05:30"
        t3 = "2026-06-14T10:00:03.000+05:30"
        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "commit_lock.db"
            tracker = hyprtrack.ActivityTracker(db_path, cache_writes=True)
            tracker.observe(("kitty", "base"), t0, address="a0")
            tracker.checkpoint(t0)
            base_id = tracker.current_id
            base_window = tracker.current_window
            with (
                contextlib.closing(connect(db_path, timeout=0)) as reader,
                mock.patch.object(sqlite3, "connect", side_effect=lambda path: connect(path, timeout=0)),
            ):
                # Hold a SHARED lock so BEGIN IMMEDIATE + DML succeed, but COMMIT fails with SQLITE_BUSY.
                reader.execute("BEGIN")
                reader.execute("SELECT COUNT(*) FROM activity_samples").fetchone()
                with self.assertRaises(sqlite3.OperationalError) as caught:
                    with tracker.batch():
                        tracker.observe(("code", "first"), t1, address="a1")
                        tracker.observe(("zen", "second"), t2, address="a2")
                self.assertTrue(hyprtrack.database_busy(caught.exception))
                self.assertEqual(tracker.current_id, base_id)
                self.assertEqual(tracker.current_window, base_window)
                self.assertIsNone(tracker._writer)
                reader.rollback()
                self.assertEqual(
                    reader.execute("SELECT id, window_full, ended_at FROM activity_samples ORDER BY id").fetchall(),
                    [(base_id, "base", None)],
                )
                with reader:
                    reader.execute("CREATE TABLE peer_can_write(id INTEGER)")
                tracker.observe(("code", "after"), t3, address="a3")
                tracker.interrupt()
                self.assertEqual(
                    reader.execute("SELECT window_full, sampled_at, ended_at FROM activity_samples ORDER BY id").fetchall(),
                    [("base", t0, t3), ("after", t3, t3)],
                )

    def test_batch_begin_immediate_fails_fast_when_writer_locked(self):
        hyprtrack = load_hyprtrack()
        connect = sqlite3.connect
        t0 = "2026-06-14T10:00:00.000+05:30"
        t1 = "2026-06-14T10:00:01.000+05:30"
        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "begin_lock.db"
            tracker = hyprtrack.ActivityTracker(db_path, cache_writes=True)
            tracker.observe(("kitty", "base"), t0, address="a0")
            tracker.checkpoint(t0)
            base_id = tracker.current_id
            base_window = tracker.current_window
            with (
                contextlib.closing(connect(db_path, timeout=0)) as writer,
                mock.patch.object(sqlite3, "connect", side_effect=lambda path: connect(path, timeout=0)),
            ):
                writer.execute("BEGIN EXCLUSIVE")
                with self.assertRaises(sqlite3.OperationalError) as caught:
                    with tracker.batch():
                        tracker.observe(("code", "blocked"), t1, address="a1")
                self.assertTrue(hyprtrack.database_busy(caught.exception))
                self.assertEqual(tracker.current_id, base_id)
                self.assertEqual(tracker.current_window, base_window)
                self.assertIsNone(tracker._writer)
                writer.rollback()
                self.assertEqual(
                    writer.execute("SELECT id, window_full, ended_at FROM activity_samples").fetchall(),
                    [(base_id, "base", None)],
                )

    def test_burst_flushes_before_unknown_window_ipc_and_anchors_later_rollback(self):
        hyprtrack = load_hyprtrack()
        t0 = "2026-06-14T10:00:00.000+05:30"
        t1 = "2026-06-14T10:00:01.000+05:30"
        t2 = "2026-06-14T10:00:02.000+05:30"
        t3 = "2026-06-14T10:00:03.000+05:30"
        t4 = "2026-06-14T10:00:04.000+05:30"
        payload = (
            b"activewindowv2>>a1\n"
            b"activewindowv2>>unknown\n"
            b"activewindowv2>>bad\n"
        )
        event_socket = mock.Mock()
        event_socket.recv.side_effect = [payload, b""]
        clock = mock.Mock()
        clock.now.side_effect = [t0, t1, t2, t3, t4]
        ipc_saw = {}
        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "ipc_flush.db"
            tracker = hyprtrack.ActivityTracker(db_path, cache_writes=True)
            with contextlib.closing(sqlite3.connect(db_path, timeout=0)) as peer:
                peer.execute(
                    "CREATE TRIGGER reject_bad BEFORE INSERT ON activity_samples "
                    "WHEN NEW.window_full = 'Bad' BEGIN SELECT RAISE(ABORT, 'boom'); END"
                )

                def fake_recover(address):
                    ipc_saw["address"] = address
                    ipc_saw["rows"] = peer.execute(
                        "SELECT window_address, ended_at FROM activity_samples ORDER BY id"
                    ).fetchall()
                    ipc_saw["fd_count"] = sum(
                        1 for fd in Path("/proc/self/fd").iterdir() if fd.resolve() == db_path
                    )
                    with peer:
                        peer.execute("CREATE TABLE ipc_writer_ok(id INTEGER)")
                    return hyprtrack.WindowInfo(address, "code", "Recovered")

                windows = {
                    "a0": hyprtrack.WindowInfo("a0", "kitty", "Start"),
                    "a1": hyprtrack.WindowInfo("a1", "zen", "Before IPC"),
                    "bad": hyprtrack.WindowInfo("bad", "code", "Bad"),
                }
                with (
                    mock.patch.object(hyprtrack.socket, "socket", return_value=event_socket),
                    mock.patch.object(hyprtrack, "session_locked", return_value=False),
                    mock.patch.object(hyprtrack, "hyprland_event_socket_path", return_value=Path("/fixture")),
                    mock.patch.object(hyprtrack, "query_clients", return_value=windows),
                    mock.patch.object(
                        hyprtrack,
                        "query_active_window",
                        return_value=hyprtrack.ActiveWindowResult("active", windows["a0"]),
                    ),
                    mock.patch.object(hyprtrack, "recover_active_window", side_effect=fake_recover),
                    self.assertRaises(sqlite3.IntegrityError),
                ):
                    hyprtrack.listen_for_events(tracker, hyprtrack.CollectorStop(), 15, clock)
                self.assertEqual(ipc_saw["address"], "unknown")
                self.assertEqual(ipc_saw["rows"], [("a0", t1), ("a1", None)])
                # Only peer may hold the database open during IPC.
                self.assertEqual(ipc_saw["fd_count"], 1)
                # Flushed batch stays committed; post-IPC batch rolled back cleanly.
                self.assertEqual(
                    peer.execute("SELECT window_address, sampled_at, ended_at FROM activity_samples ORDER BY id").fetchall(),
                    [("a0", t0, t1), ("a1", t1, None)],
                )
                self.assertEqual(tracker.current_window, ("a1", "zen", "Before IPC"))
                self.assertIsNone(tracker._writer)

    def test_burst_checkpoint_runs_after_commit_and_releases_handle(self):
        hyprtrack = load_hyprtrack()
        t0 = "2026-06-14T10:00:00.000+05:30"
        t1 = "2026-06-14T10:00:15.000+05:30"
        t2 = "2026-06-14T10:00:15.001+05:30"
        t_cp = "2026-06-14T10:00:15.050+05:30"
        payload = b"activewindowv2>>a1\nactivewindowv2>>a2\n"
        event_socket = mock.Mock()
        event_socket.recv.side_effect = [payload, b""]
        clock = mock.Mock()
        clock.now.side_effect = [t0, t1, t2, t_cp]
        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "burst_cp.db"
            tracker = hyprtrack.ActivityTracker(db_path, cache_writes=True)
            windows = {
                "a0": hyprtrack.WindowInfo("a0", "kitty", "Zero"),
                "a1": hyprtrack.WindowInfo("a1", "code", "One"),
                "a2": hyprtrack.WindowInfo("a2", "zen", "Two"),
            }
            with (
                mock.patch.object(hyprtrack.socket, "socket", return_value=event_socket),
                mock.patch.object(hyprtrack, "session_locked", return_value=False),
                mock.patch.object(hyprtrack, "hyprland_event_socket_path", return_value=Path("/fixture")),
                mock.patch.object(hyprtrack, "query_clients", return_value=windows),
                mock.patch.object(
                    hyprtrack,
                    "query_active_window",
                    return_value=hyprtrack.ActiveWindowResult("active", windows["a0"]),
                ),
                mock.patch.object(hyprtrack, "time") as clock_source,
                self.assertRaises(ConnectionError),
            ):
                clock_source.monotonic.side_effect = [0.0, 0.0, 0.0, 15.0, 15.0, 15.0, 15.0]
                clock_source.time.side_effect = [100.0, 115.0, 115.0]
                clock_source.clock_gettime.side_effect = [100.0, 115.0, 115.0]
                hyprtrack.listen_for_events(tracker, hyprtrack.CollectorStop(), 15, clock)
            self.assertIsNone(tracker._writer)
            self.assertFalse(any(fd.resolve() == db_path for fd in Path("/proc/self/fd").iterdir()))
            with contextlib.closing(sqlite3.connect(db_path)) as db:
                self.assertEqual(
                    db.execute("SELECT window_address, sampled_at, ended_at, last_seen_at FROM activity_samples ORDER BY id").fetchall(),
                    [
                        ("a0", t0, t1, t1),
                        ("a1", t1, t2, t2),
                        ("a2", t2, t_cp, t_cp),
                    ],
                )

    def test_batch_guards_disallowed_operations_and_closes_on_pause(self):
        hyprtrack = load_hyprtrack()
        t0 = "2026-06-14T10:00:00.000+05:30"
        t1 = "2026-06-14T10:00:01.000+05:30"
        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "guards.db"
            tracker = hyprtrack.ActivityTracker(db_path, cache_writes=True)
            with tracker.batch():
                with self.assertRaises(RuntimeError):
                    with tracker.batch():
                        pass
                with self.assertRaises(RuntimeError):
                    tracker.checkpoint(t0)
                with self.assertRaises(RuntimeError):
                    tracker.interrupt()
                tracker.observe(("kitty", "one"), t0, address="a0")
                tracker.pause(t1)
            self.assertIsNone(tracker._writer)
            self.assertFalse(any(fd.resolve() == db_path for fd in Path("/proc/self/fd").iterdir()))
            # Empty/noop batch must not open SQLite at all.
            with mock.patch.object(sqlite3, "connect", side_effect=AssertionError("unexpected connect")):
                with tracker.batch():
                    tracker.pause(t1)

    def test_oversized_line_flushes_prior_events_before_interrupt(self):
        hyprtrack = load_hyprtrack()
        t0 = "2026-06-14T10:00:00.000+05:30"
        t1 = "2026-06-14T10:00:01.000+05:30"
        payload = b"activewindowv2>>a1\n" + (b"x" * (hyprtrack.MAX_EVENT_LINE_BYTES + 1)) + b"\n"
        event_socket = mock.Mock()
        event_socket.recv.return_value = payload
        clock = mock.Mock()
        clock.now.side_effect = [t0, t1]
        windows = {
            "a0": hyprtrack.WindowInfo("a0", "kitty", "Zero"),
            "a1": hyprtrack.WindowInfo("a1", "code", "One"),
        }
        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "oversized.db"
            tracker = hyprtrack.ActivityTracker(db_path, cache_writes=True)
            with (
                mock.patch.object(hyprtrack.socket, "socket", return_value=event_socket),
                mock.patch.object(hyprtrack, "session_locked", return_value=False),
                mock.patch.object(hyprtrack, "hyprland_event_socket_path", return_value=Path("/fixture")),
                mock.patch.object(hyprtrack, "query_clients", return_value=windows),
                mock.patch.object(
                    hyprtrack,
                    "query_active_window",
                    return_value=hyprtrack.ActiveWindowResult("active", windows["a0"]),
                ),
                self.assertRaises(OSError),
            ):
                hyprtrack.listen_for_events(tracker, hyprtrack.CollectorStop(), 15, clock)
            with contextlib.closing(sqlite3.connect(db_path)) as db:
                self.assertEqual(
                    db.execute("SELECT window_address, sampled_at, ended_at FROM activity_samples ORDER BY id").fetchall(),
                    [("a0", t0, t1), ("a1", t1, t1)],
                )

    def test_shutdown_during_burst_commits_events_and_closes_final_row(self):
        hyprtrack = load_hyprtrack()
        t0 = "2026-06-14T10:00:00.000+05:30"
        t1 = "2026-06-14T10:00:01.000+05:30"
        t2 = "2026-06-14T10:00:02.000+05:30"
        t_stop = "2026-06-14T10:00:03.000+05:30"
        payload = b"activewindowv2>>a1\nactivewindowv2>>a2\n"
        event_socket = mock.Mock()
        event_socket.recv.return_value = payload
        windows = {
            "a0": hyprtrack.WindowInfo("a0", "kitty", "Zero"),
            "a1": hyprtrack.WindowInfo("a1", "code", "One"),
            "a2": hyprtrack.WindowInfo("a2", "zen", "Two"),
        }
        stop_holder = {}
        orig_stop = hyprtrack.CollectorStop
        clock_values = iter([t0, t1, t2, t_stop])

        def make_stop():
            stop = orig_stop()
            stop_holder["stop"] = stop
            return stop

        orig_observe = hyprtrack.ActivityTracker.observe

        def observe_and_stop(self, window, observed_at, *, address=""):
            result = orig_observe(self, window, observed_at, address=address)
            if address == "a1":
                stop_holder["stop"].set()
            return result

        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "shutdown_burst.db"
            with (
                mock.patch.dict(sys.modules, {"hyprtrack_network": None}),
                mock.patch.object(hyprtrack, "CollectorStop", side_effect=make_stop),
                mock.patch.object(hyprtrack.ActivityTracker, "observe", observe_and_stop),
                mock.patch.object(hyprtrack.socket, "socket", return_value=event_socket),
                mock.patch.object(hyprtrack, "session_locked", return_value=False),
                mock.patch.object(hyprtrack, "hyprland_event_socket_path", return_value=Path("/fixture")),
                mock.patch.object(hyprtrack, "query_clients", return_value=windows),
                mock.patch.object(
                    hyprtrack,
                    "query_active_window",
                    return_value=hyprtrack.ActiveWindowResult("active", windows["a0"]),
                ),
                mock.patch.object(hyprtrack, "datetime") as wall_clock,
            ):
                wall_clock.now.side_effect = [datetime.fromisoformat(v) for v in clock_values]
                hyprtrack.run(db_path)
            with contextlib.closing(sqlite3.connect(db_path)) as db:
                self.assertEqual(
                    db.execute("SELECT window_address, sampled_at, ended_at FROM activity_samples ORDER BY id").fetchall(),
                    [("a0", t0, t1), ("a1", t1, t2), ("a2", t2, t_stop)],
                )

    def test_collector_recovers_after_failed_batch_commit(self):
        hyprtrack = load_hyprtrack()
        t0 = "2026-06-14T10:00:00.000+05:30"
        t1 = "2026-06-14T10:00:01.000+05:30"
        t2 = "2026-06-14T10:00:02.000+05:30"
        t3 = "2026-06-14T10:00:10.000+05:30"
        t_stop = "2026-06-14T10:00:11.000+05:30"
        connect = sqlite3.connect
        with tempfile.TemporaryDirectory() as temp_dir:
            db_path = Path(temp_dir) / "batch_recover.db"
            with contextlib.closing(connect(db_path, timeout=0)) as reader:
                def locked_batch(tracker, _stop, _interval, _clock):
                    tracker.observe(("kitty", "Before lock"), t0, address="a0")
                    tracker.checkpoint(t0)
                    reader.execute("BEGIN")
                    reader.execute("SELECT COUNT(*) FROM activity_samples").fetchone()
                    with tracker.batch():
                        tracker.observe(("code", "Dropped 1"), t1, address="a1")
                        tracker.observe(("zen", "Dropped 2"), t2, address="a2")

                def resumed(tracker, stop, _interval, _clock):
                    tracker.observe(("code", "After lock"), t3, address="a3")
                    stop.set()

                readers = iter([locked_batch, resumed])
                stop = mock.Mock(wraps=hyprtrack.CollectorStop())
                stop.wait.side_effect = lambda _delay: reader.rollback()
                with (
                    mock.patch.dict(sys.modules, {"hyprtrack_network": None}),
                    mock.patch.object(hyprtrack, "CollectorStop", return_value=stop),
                    mock.patch.object(
                        hyprtrack,
                        "listen_for_events",
                        side_effect=lambda *args: next(readers)(*args),
                    ),
                    mock.patch.object(sqlite3, "connect", side_effect=lambda path: connect(path, timeout=0)),
                    mock.patch.object(hyprtrack, "datetime") as wall_clock,
                ):
                    wall_clock.now.return_value = datetime.fromisoformat(t_stop)
                    hyprtrack.run(db_path)
                rows = reader.execute(
                    "SELECT window_full, sampled_at, ended_at FROM activity_samples ORDER BY id"
                ).fetchall()
        self.assertEqual(rows, [("Before lock", t0, t0), ("After lock", t3, t_stop)])


if __name__ == "__main__":
    unittest.main()
