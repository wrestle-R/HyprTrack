import contextlib
import os, subprocess, sys, types, unittest
from pathlib import Path
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import linux_focus as focus


class DesktopTests(unittest.TestCase):
    def test_hyprland_wins_even_with_xwayland_and_other_sockets(self):
        env = dict(HYPRLAND_INSTANCE_SIGNATURE="real", SWAYSOCK="test", DISPLAY=":1")
        self.assertEqual(focus.detect(env), "hyprland")

    def test_auto_selection_does_not_treat_xwayland_as_x11(self):
        for desktop, expected in [("ubuntu:GNOME", "gnome"), ("KDE", "plasma"),
                                  ("labwc", "wlroots"), ("niri", "niri")]:
            env = dict(XDG_CURRENT_DESKTOP=desktop, WAYLAND_DISPLAY="wayland-1", DISPLAY=":0")
            self.assertEqual(focus.detect(env), expected)
            self.assertEqual(focus.detect(dict(env, XDG_SESSION_TYPE="x11")), "x11")
        self.assertEqual(focus.detect({"SWAYSOCK": "socket"}), "sway")
        self.assertEqual(focus.detect({}), "network")

    def test_focus_change_lock_unlock_and_disconnect(self):
        events = [("42", "Editor", "First"), ("43", "Terminal", "Second"), OSError("lost")]
        tracker, stop, clock = Mock(), Mock(), Mock()
        stop.is_set.return_value = False
        clock.now.return_value = "time"
        with (patch.object(focus, "reader", return_value=contextlib.nullcontext(Mock(side_effect=events))),
              patch.object(focus, "locked", side_effect=[False, True, False, False]),
              patch.object(focus.time, "monotonic", side_effect=range(50)),
              self.assertRaises(OSError)):
            focus.listen("sway", tracker, stop, 15, clock)
        self.assertEqual([c.args[0] for c in tracker.observe.call_args_list],
                         [("Editor", "First"), ("Terminal", "Second")])
        tracker.pause.assert_called_once()
        tracker.interrupt.assert_called_once()

    def test_no_stale_bridge_after_compositor_stops(self):
        bridge = object.__new__(focus.Bridge)
        bridge.bus = Mock()
        bridge.bus.is_closed.return_value = False
        bridge.context = Mock()
        bridge.context.iteration.return_value = False
        bridge.updated = focus.time.monotonic()-60
        bridge.focus = ("id","app","test")
        self.assertIsNone(bridge.read())

    def _fake_gi(self, proxy, context, fail=False):
        class FakeError(Exception):
            pass
        reply = Mock(unpack=Mock(return_value=("/org/freedesktop/login1/session/s1",)))
        bus = Mock(call_sync=Mock(side_effect=FakeError("unavailable") if fail else None, return_value=reply))
        gio = types.SimpleNamespace(
            BusType=types.SimpleNamespace(SYSTEM="system"),
            DBusCallFlags=types.SimpleNamespace(NO_AUTO_START=1),
            DBusProxyFlags=types.SimpleNamespace(DO_NOT_AUTO_START=1),
            bus_get_sync=Mock(return_value=bus),
            DBusProxy=types.SimpleNamespace(new_sync=Mock(return_value=proxy)),
        )
        glib = types.SimpleNamespace(Error=FakeError, Variant=lambda sig, val: (sig, val),
                                     MainContext=types.SimpleNamespace(default=Mock(return_value=context)))
        gi_repo = types.SimpleNamespace(Gio=gio, GLib=glib)
        return gio, bus, {"gi": types.SimpleNamespace(repository=gi_repo), "gi.repository": gi_repo}

    def test_logind_proxy_locked_and_inactive_state(self):
        self.addCleanup(focus._session_proxy.cache_clear)
        props, proxy = {}, Mock(get_name_owner=Mock(return_value=":1.2"))
        proxy.get_cached_property.side_effect = lambda k: Mock(unpack=Mock(return_value=props[k]))
        context = Mock(iteration=Mock(side_effect=[True, False] * 3))
        gio, bus, modules = self._fake_gi(proxy, context)
        with (patch.dict(os.environ, {"XDG_SESSION_ID": "s1"}, clear=True),
              patch.dict(sys.modules, modules), patch.object(subprocess, "run") as run):
            for hint, active, expected in [(False, True, False), (True, True, True), (False, False, True)]:
                props.update(LockedHint=hint, Active=active)
                self.assertIs(focus.locked(), expected)
            run.assert_not_called()
        gio.bus_get_sync.assert_called_once_with("system", None)
        self.assertEqual((bus.call_sync.call_count, context.iteration.call_count), (1, 6))

    def test_logind_stale_proxy_and_bus_error_fall_back_to_loginctl(self):
        self.addCleanup(focus._session_proxy.cache_clear)
        ok = subprocess.CompletedProcess([], 0, stdout=b"LockedHint=no\nActive=yes\n")
        for owner, hint, fail in [(None, True, False), (":1.2", None, False), (":1.2", True, True)]:
            focus._session_proxy.cache_clear()
            proxy = Mock(get_name_owner=Mock(return_value=owner))
            proxy.get_cached_property.side_effect = lambda k: (
                None if (k == "LockedHint" and hint is None) else Mock(unpack=Mock(return_value=True)))
            _, _, modules = self._fake_gi(proxy, Mock(iteration=Mock(return_value=False)), fail=fail)
            with (patch.dict(os.environ, {"XDG_SESSION_ID": "s1"}, clear=True), patch.dict(sys.modules, modules),
                  patch.object(focus.shutil, "which", return_value="/usr/bin/loginctl"),
                  patch.object(subprocess, "run", return_value=ok) as run):
                self.assertFalse(focus.locked())
                run.assert_called_once()
            self.assertEqual(focus._session_proxy.cache_info().currsize, 1 if fail else 0)

    def test_loginctl_fallback_states_and_errors(self):
        self.addCleanup(focus._session_proxy.cache_clear)
        ok = lambda rc, out: subprocess.CompletedProcess([], rc, stdout=out)
        cases = [(ok(0, b"LockedHint=no\nActive=yes\n"), False), (ok(0, b"LockedHint=yes\nActive=yes\n"), True),
                 (ok(0, b"LockedHint=no\nActive=no\n"), True), (ok(1, b""), True),
                 (OSError("exec failed"), True), (subprocess.TimeoutExpired("loginctl", 1), True)]
        cmd = ["loginctl", "show-session", "s1", "-p", "LockedHint", "-p", "Active"]
        with (patch.dict(os.environ, {"XDG_SESSION_ID": "s1"}, clear=True),
              patch.object(focus, "_session_proxy", return_value=None),
              patch.object(focus.shutil, "which", return_value="/usr/bin/loginctl")):
            for out, expected in cases:
                kw = {"side_effect": out} if isinstance(out, Exception) else {"return_value": out}
                with patch.object(subprocess, "run", **kw) as run:
                    self.assertIs(focus.locked(), expected)
                    run.assert_called_once_with(cmd, capture_output=True, timeout=1, check=False)
            with patch.object(focus.shutil, "which", return_value=None), patch.object(subprocess, "run") as run:
                self.assertFalse(focus.locked())
                run.assert_not_called()
        with (patch.dict(os.environ, {}, clear=True), patch.object(focus, "_session_proxy", return_value=None),
              patch.object(subprocess, "run") as run):
            self.assertFalse(focus.locked())
            run.assert_not_called()

    def test_listen_interrupts_on_suspend_jump(self):
        tracker, stop, clock = Mock(), Mock(is_set=Mock(return_value=False)), Mock(now=Mock(return_value="t"))
        mono, boot = [10.0, 10.0, 10.0, 11.0, 11.0, 11.0, 12.0], [100.0, 101.0, 107.0]
        with (patch.object(focus, "reader", return_value=contextlib.nullcontext(Mock(return_value=("1", "Ed", "Doc")))),
              patch.object(focus, "locked", return_value=False),
              patch.object(focus.time, "monotonic", side_effect=mono),
              patch.object(focus.time, "clock_gettime", side_effect=boot)):
            focus.listen("sway", tracker, stop, 15, clock)
        tracker.observe.assert_called_once_with(("Ed", "Doc"), "t", address="1")
        tracker.interrupt.assert_called_once_with()
        tracker.pause.assert_not_called()
        stop.wait.assert_called_once_with(1)

    def test_listen_network_only_skips_reader_and_lock_checks(self):
        tracker, stop, clock = Mock(), Mock(), Mock()
        with patch.object(focus, "reader") as reader, patch.object(focus, "locked") as locked:
            focus.listen("network", tracker, stop, 15, clock)
        stop.wait.assert_called_once_with()
        reader.assert_not_called()
        locked.assert_not_called()
        self.assertEqual(tracker.method_calls, [])
