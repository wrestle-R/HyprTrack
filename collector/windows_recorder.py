"""Foreground activity, app traffic and opt-in sign-in on Windows."""
import contextlib
import ctypes
from ctypes import wintypes as wt
import os
from pathlib import Path
import subprocess
import sys
import time

from windows_traffic import ApprovedTraffic, ProcessTraffic, pipe_name

RUN_KEY = r"Software\Microsoft\Windows\CurrentVersion\Run"
RUN_NAME = "HyprTrack Recorder"
STOP_EVENT = r"Local\com.hyprtrack.desktop.recorder.stop"


def _function(dll, name, result, *args):
    fn = getattr(dll, name)
    fn.argtypes = args
    fn.restype = result
    return fn


if sys.platform == "win32":
    import psutil
    import winreg

    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    user = ctypes.WinDLL("user32", use_last_error=True)
    create_event = _function(kernel, "CreateEventW", wt.HANDLE, wt.LPVOID, wt.BOOL, wt.BOOL, wt.LPCWSTR)
    open_event = _function(kernel, "OpenEventW", wt.HANDLE, wt.DWORD, wt.BOOL, wt.LPCWSTR)
    set_event = _function(kernel, "SetEvent", wt.BOOL, wt.HANDLE)
    close_handle = _function(kernel, "CloseHandle", wt.BOOL, wt.HANDLE)
    wait = _function(kernel, "WaitForSingleObject", wt.DWORD, wt.HANDLE, wt.DWORD)
    input_desktop = _function(user, "OpenInputDesktop", wt.HANDLE, wt.DWORD, wt.BOOL, wt.DWORD)
    desktop_info = _function(user, "GetUserObjectInformationW", wt.BOOL, wt.HANDLE, ctypes.c_int,
                             wt.LPVOID, wt.DWORD, ctypes.POINTER(wt.DWORD))
    close_desktop = _function(user, "CloseDesktop", wt.BOOL, wt.HANDLE)
    foreground = _function(user, "GetForegroundWindow", wt.HWND)
    owner = _function(user, "GetWindowThreadProcessId", wt.DWORD, wt.HWND, ctypes.POINTER(wt.DWORD))
    caption = _function(user, "GetWindowTextW", ctypes.c_int, wt.HWND, wt.LPWSTR, ctypes.c_int)
    wts = ctypes.WinDLL("wtsapi32", use_last_error=True)
    session_info = _function(wts, "WTSQuerySessionInformationW", wt.BOOL, wt.HANDLE, wt.DWORD,
                             ctypes.c_int, ctypes.POINTER(wt.LPVOID), ctypes.POINTER(wt.DWORD))
    free_info = _function(wts, "WTSFreeMemory", None, wt.LPVOID)


def active_desktop():
    # A disconnected Remote Desktop session can retain its foreground window.
    state, length = wt.LPVOID(), wt.DWORD()
    if not session_info(None, 0xFFFFFFFF, 8, ctypes.byref(state), ctypes.byref(length)):
        return False
    try:
        if not state or length.value < 4 or wt.DWORD.from_address(state.value).value != 0:
            return False
    finally:
        free_info(state)
    # Only observe the normal input desktop. Never switch to another desktop.
    desktop = input_desktop(0, False, 1)  # DESKTOP_READOBJECTS
    if not desktop:
        return False
    try:
        name = ctypes.create_unicode_buffer(256)
        return bool(desktop_info(desktop, 2, name, ctypes.sizeof(name), ctypes.byref(length))
                    and name.value.casefold() == "default")
    finally:
        close_desktop(desktop)


def read_focus():
    if not active_desktop():
        return None
    window = foreground()
    pid = wt.DWORD()
    if not window or not owner(window, ctypes.byref(pid)) or not pid.value:
        return None
    try:
        name = Path(psutil.Process(pid.value).name()).stem
    except (psutil.Error, OSError):
        return None
    if not name or name.casefold() in {"lockapp", "logonui", "screensaver", "consent"}:
        return None
    title = ctypes.create_unicode_buffer(16385)
    caption(window, title, len(title))
    if foreground() != window:
        return None
    return str(window), name, title.value.encode("utf-8", "replace").decode("utf-8")


def listen(tracker, stop, checkpoint_interval, clock, event):
    previous = time.time()
    deadline = time.monotonic() + checkpoint_interval
    while not stop.is_set():
        now = time.time()
        if not 0 <= now - previous <= 5:
            tracker.interrupt()
        previous = now
        focus = read_focus()
        if focus:
            tracker.observe(focus[1:], clock.now(), address=focus[0])
        else:
            tracker.pause(clock.now())
        if time.monotonic() >= deadline:
            tracker.checkpoint(clock.now())
            deadline = time.monotonic() + checkpoint_interval
        if wait(event, 1000) != 258:  # WAIT_TIMEOUT
            stop.set()


def traffic(previous, current):
    # A newly connected adapter can already have days of traffic in its counters.
    result = {}
    for name, stats in current.items():
        if name not in previous or "loopback" in name.casefold():
            continue
        old = previous[name]
        result["adapter:" + name.casefold(), name, "system"] = (
            max(0, stats.bytes_recv - old.bytes_recv),
            max(0, stats.bytes_sent - old.bytes_sent),
        )
    return result


def capture(db_path, stop, maintenance):
    from hyprtrack_network import CaptureWriter, write_samples
    with contextlib.ExitStack() as resources:
        writer = CaptureWriter(db_path)
        resources.callback(writer.close)
        try:
            source = ProcessTraffic()
        except OSError as error:
            reason = ("access" if getattr(error, "winerror", None) == 5 else "unavailable")
            try:
                source = ApprovedTraffic()
            except OSError:
                source = None
                reason = "unavailable"
        if source is not None:
            resources.callback(source.close)
        previous, started = None, None
        partial = False
        while not stop.is_set():
            maintenance()
            sample = source.read() if source is not None else None
            if sample is not None:
                pending, dropped = sample
                partial |= dropped
                detail = "windows:partial" if partial else "windows:apps"
            else:
                current = psutil.net_io_counters(pernic=True, nowrap=False)
                pending = traffic(previous, current) if previous is not None else {}
                previous = current
                detail = "windows:adapters:" + reason
            ended = int(time.time())
            # Drain but don't count the first partial interval or a sleep gap.
            if started is not None and 0 < ended - started <= 15:
                write_samples(db_path, pending, started, ended, timeout=1,
                              writer=writer, detail=detail)
            started = ended
            stop.wait(5)


@contextlib.contextmanager
def recorder_event():
    ctypes.set_last_error(0)
    event = create_event(None, True, False, STOP_EVENT)
    if not event:
        raise ctypes.WinError(ctypes.get_last_error())
    try:
        if ctypes.get_last_error() == 183:  # ERROR_ALREADY_EXISTS
            raise OSError("The HyprTrack recorder is already running.")
        yield event
    finally:
        close_handle(event)


def running(request_stop=False):
    event = open_event(2, False, STOP_EVENT)  # EVENT_MODIFY_STATE
    if not event:
        if ctypes.get_last_error() != 2:  # ERROR_FILE_NOT_FOUND
            raise ctypes.WinError(ctypes.get_last_error())
        return False
    try:
        if request_stop and not set_event(event):
            raise ctypes.WinError(ctypes.get_last_error())
        return True
    finally:
        close_handle(event)


def stop_recorder():
    if running(request_stop=True):
        deadline = time.monotonic() + 15
        while running():
            if time.monotonic() >= deadline:
                raise OSError("The recorder is still closing.")
            time.sleep(0.1)


def start_recorder():
    if running():
        return
    env = dict(os.environ, PYINSTALLER_RESET_ENVIRONMENT="1")
    child = subprocess.Popen([sys.executable], env=env, close_fds=True,
                             creationflags=subprocess.CREATE_NO_WINDOW)
    deadline = time.monotonic() + 15
    while not running():
        if child.poll() is not None or time.monotonic() >= deadline:
            raise OSError("The recorder could not start.")
        time.sleep(0.1)


def request_traffic():
    # Only this explicit dashboard action can request Windows approval. The
    # recorder and dashboard keep their existing permissions and login entries.
    helper = Path(__file__).with_name("hyprtrack_traffic.exe")
    if not helper.is_file() or not running():
        return 4
    available = _function(kernel, "WaitNamedPipeW", wt.BOOL, wt.LPCWSTR, wt.DWORD)
    launch = _function(ctypes.WinDLL("shell32", use_last_error=True), "ShellExecuteW",
                       wt.HANDLE, wt.HWND, wt.LPCWSTR, wt.LPCWSTR, wt.LPCWSTR, wt.LPCWSTR, ctypes.c_int)
    own = psutil.Process()
    for process in psutil.process_iter(["name"]):
        if process.pid == os.getpid() or process.info["name"] != own.name():
            continue
        try:
            if (process.username() == own.username()
                    and os.path.normcase(process.exe()) == os.path.normcase(sys.executable)
                    and available(pipe_name(process.pid), 1)):
                result = launch(None, "runas", str(helper), str(process.pid), str(helper.parent), 0)
                return 0 if result and result > 32 else 5
        except psutil.Error:
            continue
    return 4


def login(action):
    """Return codes for the windowless recorder: 0 OK, 2 off, 3 needs repair."""
    if not getattr(sys, "frozen", False):
        raise OSError("Use the installed HyprTrack recorder.")
    if action == "traffic":
        return request_traffic()
    command = f'"{sys.executable}"'
    if action == "stop":
        stop_recorder()
        return 0
    try:
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, RUN_KEY) as key:
            current = winreg.QueryValueEx(key, RUN_NAME)[0]
    except FileNotFoundError:
        current = None
    matches = isinstance(current, str) and current.casefold() == command.casefold()
    if action == "status":
        active = running()
        if active and matches:
            return 0
        return 3 if active or current is not None else 2
    if action == "resume":
        if matches:
            start_recorder()
        return 0
    if action == "disable":
        if matches:
            with winreg.OpenKey(winreg.HKEY_CURRENT_USER, RUN_KEY, 0, winreg.KEY_SET_VALUE) as key:
                winreg.DeleteValue(key, RUN_NAME)
        stop_recorder()
        return 0
    if action != "enable" or len(command) > 260 or (current is not None and not matches):
        raise OSError("Check the existing startup entry or installation path.")
    with winreg.CreateKeyEx(winreg.HKEY_CURRENT_USER, RUN_KEY, 0, winreg.KEY_SET_VALUE) as key:
        if not matches:
            winreg.SetValueEx(key, RUN_NAME, 0, winreg.REG_SZ, command)
        try:
            start_recorder()
        except OSError:
            if not matches:
                winreg.DeleteValue(key, RUN_NAME)
            raise
    return 0
