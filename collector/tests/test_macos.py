"""Portable regressions for the native adapter. CI also runs a real Aqua session."""
import contextlib
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import macos


class MacTests(unittest.TestCase):
    def test_process_counters_handle_reset_exit_and_pid_reuse(self):
        header = ",bytes_in,bytes_out,\n"
        first = macos.counters(header + 'Editor.app.1,5,20,\nBrowser.2,60,10,\nEditor.app.3,3,4,\n')
        second = macos.counters(header + 'Editor.app.1,8,1,\nNew.2,1000,80,\nEditor.app.3,6,9,\n')
        self.assertEqual(dict(macos.traffic(first, second)),
                         {("editor.app", "Editor.app", "app"): [6, 5]})
        with self.assertRaises(ValueError):
            macos.counters(header)
        with self.assertRaises(ValueError):
            macos.counters(header + "Browser.1,invalid,20,")

    def test_session_lock_and_switch_never_ask_for_window_titles(self):
        appkit, ax, quartz = Mock(), Mock(), Mock()
        modules = dict(AppKit=appkit, ApplicationServices=ax, Quartz=quartz,
                       objc=Mock(autorelease_pool=contextlib.nullcontext))
        with patch.dict(sys.modules, modules):
            for info in (None, {"CGSSessionScreenIsLocked": True}, {"kCGSessionOnConsoleKey": False}):
                quartz.CGSessionCopyCurrentDictionary.return_value = info
                self.assertIsNone(macos.read_focus())
            appkit.NSWorkspace.sharedWorkspace.assert_not_called()
            ax.AXIsProcessTrusted.assert_not_called()

    def test_no_accessibility_permission_still_records_the_app(self):
        appkit, ax, quartz = Mock(), Mock(), Mock()
        quartz.CGSessionCopyCurrentDictionary.return_value = {"kCGSessionOnConsoleKey": True}
        app = appkit.NSWorkspace.sharedWorkspace.return_value.frontmostApplication.return_value
        app.processIdentifier.return_value = 23
        app.localizedName.return_value = "Fixture"
        ax.AXIsProcessTrusted.return_value = False
        with patch.dict(sys.modules, dict(AppKit=appkit, ApplicationServices=ax, Quartz=quartz,
                                          objc=Mock(autorelease_pool=contextlib.nullcontext))):
            self.assertEqual(macos.read_focus(), ("23", "Fixture", ""))
            ax.AXUIElementCreateApplication.assert_not_called()
            ax.AXIsProcessTrusted.return_value = True
            ax.AXUIElementCopyAttributeValue.side_effect = [(0, object()), (0, "Test window")]
            self.assertEqual(macos.read_focus(), ("23", "Fixture", "Test window"))

    def test_sleep_interrupts_previous_session_before_resume(self):
        tracker, stop, clock = Mock(), Mock(), Mock()
        stop.is_set.side_effect = [False, False, False, True]
        with (patch.object(macos.time, "time", side_effect=[0, 1, 1000, 1001]),
              patch.object(macos, "read_focus", side_effect=[("1","A",""),("2","B",""),None])):
            macos.listen(tracker, stop, 15, clock)
        self.assertEqual([call[0] for call in tracker.method_calls],
                         ["observe", "interrupt", "observe", "pause"])

    def test_failed_approval_is_actionable_and_uninstall_is_safe(self):
        with (tempfile.TemporaryDirectory() as root,
              patch.dict(os.environ, HOME=root),
              patch.object(sys, "frozen", True, create=True),
              patch.object(sys, "executable", root+"/Test App.app/Contents/Resources/collector/recorder"),
              patch.object(macos.subprocess, "run", return_value=Mock(returncode=1))):
            with self.assertRaisesRegex(OSError, "Login Items"):
                macos.login("enable")
            self.assertEqual(macos.login("status"), "repair")
            self.assertEqual(macos.login("disable"), "disabled")
            self.assertEqual(macos.login("disable"), "disabled")
            self.assertEqual(macos.login("status"), "disabled")
