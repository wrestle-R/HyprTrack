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
