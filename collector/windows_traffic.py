"""Read aggregate transfer counters from the bundled Windows ETW consumer."""
import ctypes
from pathlib import Path


class _Row(ctypes.Structure):
    _fields_ = [("rx", ctypes.c_uint64), ("tx", ctypes.c_uint64),
                ("name", ctypes.c_wchar * 260)]


def group(rows):
    totals = {}
    for row in rows:
        name = row.name.encode("utf-8", "replace").decode("utf-8")
        if name:
            label = name[:-4] if name.casefold().endswith(".exe") else name
            key = ("windows:" + name.casefold(), label or name, "app")
        else:
            key = ("unknown", "Unattributed", "unknown")
        rx, tx = totals.get(key, (0, 0))
        totals[key] = (rx + row.rx, tx + row.tx)
    return totals


class ProcessTraffic:
    def __init__(self, path=None):
        library = ctypes.CDLL(str(path or Path(__file__).with_name("hyprtrack_traffic.dll")))
        library.ht_start.argtypes = [ctypes.POINTER(ctypes.c_uint32)]
        library.ht_start.restype = ctypes.c_uint32
        library.ht_drain.argtypes = [ctypes.POINTER(_Row), ctypes.c_uint32, ctypes.POINTER(ctypes.c_uint32)]
        library.ht_drain.restype = ctypes.c_int
        library.ht_stop.argtypes = []
        library.ht_stop.restype = None
        self.rows = (_Row * 4097)()
        self.library = library
        stage = ctypes.c_uint32()
        error = library.ht_start(ctypes.byref(stage))
        if error:
            failure = ctypes.WinError(error)
            failure.add_note(f"Windows network trace startup stage {stage.value}")
            raise failure

    def read(self):
        partial = ctypes.c_uint32()
        count = self.library.ht_drain(self.rows, len(self.rows), ctypes.byref(partial))
        if count < 0:
            raise OSError("Windows stopped reporting process traffic.")
        return group(self.rows[:count]), bool(partial.value)

    def close(self):
        self.library.ht_stop()


def pipe_name(pid):
    return rf"\\.\pipe\HyprTrack.Network.{pid}"


class ApprovedTraffic:
    """Recorder side of a session-only, local, one-way stream of aggregates."""

    def __init__(self):
        import os
        from ctypes import wintypes as wt
        self.kernel = k = ctypes.WinDLL("kernel32", use_last_error=True)
        k.CreateNamedPipeW.argtypes = [wt.LPCWSTR, *([wt.DWORD] * 6), wt.LPVOID]
        k.CreateNamedPipeW.restype = wt.HANDLE
        k.ConnectNamedPipe.argtypes = [wt.HANDLE, wt.LPVOID]
        k.PeekNamedPipe.argtypes = [wt.HANDLE, wt.LPVOID, wt.DWORD, wt.LPVOID,
                                   ctypes.POINTER(wt.DWORD), wt.LPVOID]
        k.ReadFile.argtypes = [wt.HANDLE, wt.LPVOID, wt.DWORD, ctypes.POINTER(wt.DWORD), wt.LPVOID]
        k.CloseHandle.argtypes = [wt.HANDLE]
        # Inbound, first instance, nonblocking, reject remote clients.
        self.handle = k.CreateNamedPipeW(pipe_name(os.getpid()), 0x80001, 0x9, 1,
                                         0, 65536, 0, None)
        if self.handle == wt.HANDLE(-1).value:
            raise ctypes.WinError(ctypes.get_last_error())
        self.buffer = bytearray()
        self.connected = self.ready = False

    def read(self):
        import struct
        from ctypes import wintypes as wt
        if not self.connected:
            connected = self.kernel.ConnectNamedPipe(self.handle, None)
            if not connected and ctypes.get_last_error() == 536:  # ERROR_PIPE_LISTENING
                return None
            if not connected and ctypes.get_last_error() != 535:  # ERROR_PIPE_CONNECTED
                raise ctypes.WinError(ctypes.get_last_error())
            self.connected = True
        received = wt.DWORD()
        available = wt.DWORD()
        rows = []
        partial = False
        # Bound each read even if the helper falls behind on a busy PC.
        for _ in range(64):
            if not self.kernel.PeekNamedPipe(self.handle, None, 0, None, ctypes.byref(available), None):
                if not self.ready and ctypes.get_last_error() == 536:
                    self.connected = False
                    return None
                raise OSError("The approved traffic helper stopped.")
            if not available.value:
                break
            chunk = ctypes.create_string_buffer(min(available.value, 65536))
            if not self.kernel.ReadFile(self.handle, chunk, len(chunk), ctypes.byref(received), None):
                raise OSError("Could not read Windows traffic counters.")
            self.buffer.extend(chunk.raw[:received.value])
        offset = 0
        while len(self.buffer) - offset >= 8:
            count, lost = struct.unpack_from("<II", self.buffer, offset)
            if count > 4097 or lost > 1 or (not self.ready and (count or lost)):
                raise OSError("Unexpected Windows traffic counters.")
            end = offset + 8 + count * ctypes.sizeof(_Row)
            if end > len(self.buffer):
                break
            self.ready = True
            partial |= bool(lost)
            rows.extend((_Row * count).from_buffer_copy(self.buffer, offset + 8))
            offset = end
        del self.buffer[:offset]
        if not self.ready:
            return None
        return group(rows), partial

    def close(self):
        self.kernel.CloseHandle(self.handle)
