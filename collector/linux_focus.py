"""Optional Linux desktop readers. Hyprland uses its own event socket."""
import contextlib
from functools import lru_cache
import os
import shutil
import time

BACKENDS = ("hyprland", "x11", "sway", "niri", "wlroots", "gnome", "plasma", "network")


def detect(env):
    desktop = env.get("XDG_CURRENT_DESKTOP", "").lower().split(":")
    if env.get("HYPRLAND_INSTANCE_SIGNATURE") or "hyprland" in desktop:
        return "hyprland"
    if env.get("XDG_SESSION_TYPE") == "x11":
        return "x11"
    if env.get("SWAYSOCK"):
        return "sway"
    if env.get("NIRI_SOCKET") or "niri" in desktop:
        return "niri"
    if env.get("WAYLAND_DISPLAY") or env.get("XDG_SESSION_TYPE") == "wayland":
        if "gnome" in desktop:
            return "gnome"
        if "kde" in desktop or "plasma" in desktop:
            return "plasma"
        # Never infer X11 from XWayland's DISPLAY. That would silently miss
        # native clients and charge time to the last focused X11 window.
        return "wlroots"
    if env.get("DISPLAY"):
        return "x11"
    return "network"


class X11:
    def __init__(self):
        try:
            from Xlib import display, error, X
        except ImportError as exc:
            raise OSError("X11 needs the Python Xlib package (python3-xlib or python-xlib)") from exc
        self.error = error
        self.X = X
        try:
            self.display = display.Display()
            self.root = self.display.screen().root
            self.active = self.display.intern_atom("_NET_ACTIVE_WINDOW")
            self.title = self.display.intern_atom("_NET_WM_NAME")
        except (error.DisplayError, error.ConnectionClosedError) as exc:
            raise OSError("Cannot connect to X11") from exc

    def read(self):
        try:
            prop = self.root.get_property(self.active, self.X.AnyPropertyType, 0, 1)
            if prop and len(prop.value):
                if not prop.value[0]:
                    return None
                window = self.display.create_resource_object("window", prop.value[0])
            else:
                window = self.display.get_input_focus().focus
                if not hasattr(window, "get_wm_class"):
                    return None
            group = window.get_wm_class()
            if not prop or not len(prop.value):
                # Legacy WMs can focus an input widget inside a client.
                # Never treat the root or its metadata as a focused client.
                while not group or not group[-1]:
                    window = window.query_tree().parent
                    if not window or window == self.root:
                        return None
                    group = window.get_wm_class()
            if not group or not group[-1]:
                return None
            name = window.get_property(self.title, self.X.AnyPropertyType, 0, 4096)
            title = (name.value.decode("utf8", "replace") if name and name.format == 8
                     else window.get_wm_name() or "")
            return hex(window.id), group[-1], title
        except self.error.BadWindow:
            return None  # window closed between the focus and title requests
        except (self.error.XError, self.error.ConnectionClosedError, ValueError, UnicodeError) as exc:
            raise OSError("X11 focus read failed") from exc

    def close(self):
        with contextlib.suppress(Exception):
            self.display.close()


class Bridge:
    """Receive directed session-bus calls. Never export titles for clients to query."""
    name = "org.hyprtrack.Collector"
    path = "/org/hyprtrack/Collector"
    xml = """<node><interface name="org.hyprtrack.Collector"><method name="Focus">
    <arg type="s" direction="in"/><arg type="s" direction="in"/><arg type="s" direction="in"/>
    </method></interface></node>"""

    def __init__(self, backend="gnome"):
        self.plasma = backend == "plasma"
        self.check_owner = self.plasma
        try:
            from gi.repository import Gio, GLib
        except ImportError as exc:
            raise OSError("GNOME and Plasma bridges need Python GObject (python3-gi)") from exc
        self.glib = GLib
        self.context = GLib.MainContext.default()
        self.focus = None
        self.updated = None
        self.shielded = False
        try:
            self.bus = Gio.bus_get_sync(Gio.BusType.SESSION, None)
            reply = self.bus.call_sync(
                "org.freedesktop.DBus", "/org/freedesktop/DBus", "org.freedesktop.DBus",
                "RequestName", GLib.Variant("(su)", (self.name, 4)), None,
                Gio.DBusCallFlags.NONE, 1000, None)
            if reply.unpack()[0] != 1:
                raise OSError("A bridge is already running. Stop it before testing another collector.")
            info = Gio.DBusNodeInfo.new_for_xml(self.xml)
            self.registration = self.bus.register_object(self.path, info.interfaces[0], self.receive, None, None)
            self.shield_signal = self.bus.signal_subscribe(
                "org.freedesktop.ScreenSaver", "org.freedesktop.ScreenSaver", "ActiveChanged",
                None, None, Gio.DBusSignalFlags.NONE, self.screen_changed)
            self.owner_signal = self.bus.signal_subscribe(
                "org.freedesktop.DBus", "org.freedesktop.DBus", "NameOwnerChanged",
                "/org/freedesktop/DBus", "org.freedesktop.ScreenSaver",
                Gio.DBusSignalFlags.NONE, self.shield_changed)
        except GLib.Error as exc:
            raise OSError("Cannot start the HyprTrack session bus bridge") from exc

    def shield_changed(self, bus, sender, path, interface, signal, params):
        # A request to the previous service may still be in flight.
        self.focus = self.updated = None
        self.shielded = self.check_owner = self.plasma

    def screen_changed(self, bus, sender, path, interface, signal, params):
        self.shielded, = params.unpack()
        # Unlock must wait for fresh focus, never reuse the last title.
        self.focus = None
        self.updated = None

    def receive(self, bus, sender, path, interface, method, params, call):
        address, app, title = params.unpack()
        if app and self.check_owner:
            # Only on startup or replacement. Ask the current service directly
            # before trusting a possibly delayed response forwarded by KWin.
            from gi.repository import Gio
            try:
                locked, = self.bus.call_sync(
                    "org.freedesktop.ScreenSaver", "/ScreenSaver",
                    "org.freedesktop.ScreenSaver", "GetActive", None,
                    self.glib.VariantType.new("(b)"), Gio.DBusCallFlags.NO_AUTO_START,
                    2000, None).unpack()  # Match the KWin heartbeat interval.
                self.shielded = self.check_owner = locked
            except self.glib.Error:
                self.shielded = True
        if self.shielded:
            call.return_value(None)
            return
        self.focus = (address[:256], app[:512], title[:16384]) if app.strip() else None
        self.updated = time.monotonic()
        call.return_value(None)

    def read(self):
        if self.bus.is_closed():
            raise OSError("Desktop session bus disconnected")
        for _ in range(100):
            if not self.context.iteration(False):
                break
        if self.updated is None or time.monotonic() - self.updated > 12:
            return None
        return self.focus

    def close(self):
        from gi.repository import Gio
        self.bus.signal_unsubscribe(self.owner_signal)
        self.bus.signal_unsubscribe(self.shield_signal)
        self.bus.unregister_object(self.registration)
        with contextlib.suppress(self.glib.Error):
            self.bus.call_sync("org.freedesktop.DBus", "/org/freedesktop/DBus",
                               "org.freedesktop.DBus", "ReleaseName",
                               self.glib.Variant("(s)", (self.name,)), None,
                               Gio.DBusCallFlags.NONE, 1000, None)


@lru_cache(maxsize=1)
def _session_proxy(session):
    """Subscribe to logind changes instead of spawning loginctl on every tick."""
    try:
        from gi.repository import Gio, GLib
    except ImportError:
        return None
    try:
        bus = Gio.bus_get_sync(Gio.BusType.SYSTEM, None)
        path, = bus.call_sync(
            "org.freedesktop.login1", "/org/freedesktop/login1",
            "org.freedesktop.login1.Manager", "GetSession",
            GLib.Variant("(s)", (session,)), None,
            Gio.DBusCallFlags.NO_AUTO_START, 500, None).unpack()
        proxy = Gio.DBusProxy.new_sync(bus, Gio.DBusProxyFlags.DO_NOT_AUTO_START, None,
                                      "org.freedesktop.login1", path,
                                      "org.freedesktop.login1.Session", None)
        return proxy, GLib.MainContext.default()
    except GLib.Error:
        return None


def locked():
    # logind is optional on non-systemd desktops. A missing session is not
    # evidence of a lock. Screen lockers must publish LockedHint.
    session = os.environ.get("XDG_SESSION_ID", "")
    source = _session_proxy(session)
    if source:
        proxy, context = source
        for _ in range(32):
            if not context.iteration(False):
                break
        hint = proxy.get_cached_property("LockedHint")
        active = proxy.get_cached_property("Active")
        if proxy.get_name_owner() and hint is not None and active is not None:
            return hint.unpack() or not active.unpack()
        _session_proxy.cache_clear()
    if not session or not shutil.which("loginctl"):
        return False
    import subprocess
    try:
        r = subprocess.run(["loginctl", "show-session", session,
                            "-p", "LockedHint", "-p", "Active"],
                           capture_output=True, timeout=1, check=False)
    except (OSError, subprocess.TimeoutExpired):
        return True
    return r.returncode != 0 or b"LockedHint=yes" in r.stdout or b"Active=no" in r.stdout


@contextlib.contextmanager
def reader(backend):
    if backend == "x11":
        with contextlib.closing(X11()) as source:
            yield source.read
    elif backend in ("gnome", "plasma"):
        with contextlib.closing(Bridge(backend)) as source:
            yield source.read
    else:
        from wayland_focus import read_focus
        yield lambda: read_focus(backend)


def sample(backend):
    with reader(backend) as read:
        deadline = time.monotonic() + 10
        while True:
            value = read()
            if value or backend not in ("gnome", "plasma") or time.monotonic() >= deadline:
                return None if locked() else value
            time.sleep(.1)


def listen(backend, tracker, stop, checkpoint_interval, clock):
    if backend == "network":
        stop.wait()
        return
    try:
        with reader(backend) as read:
            interval = .25 if backend in ("gnome", "plasma", "x11") else 1
            last_boot = time.clock_gettime(time.CLOCK_BOOTTIME)
            last = time.monotonic()
            checkpoint = last + checkpoint_interval
            lock_check = last
            while not stop.is_set():
                if time.monotonic() >= lock_check:
                    paused = locked()
                    lock_check = time.monotonic() + 1
                value = read() if not paused or backend in ("gnome", "plasma") else None
                now = time.monotonic()
                boot = time.clock_gettime(time.CLOCK_BOOTTIME)
                if boot - last_boot - (now - last) >= 5:
                    tracker.interrupt()
                    return
                last, last_boot = now, boot
                if paused or value is None:
                    tracker.pause(clock.now())
                else:
                    address, app, title = value
                    tracker.observe((app, title), clock.now(), address=address)
                if now >= checkpoint:
                    tracker.checkpoint(clock.now())
                    checkpoint = now + checkpoint_interval
                stop.wait(interval)
    except OSError:
        tracker.interrupt()
        raise
