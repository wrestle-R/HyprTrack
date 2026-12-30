"""Read the focused Wayland client. Never use a background window as fallback."""
import json
import os
import socket
import struct
import subprocess


def _request(path, query, *, sway=False):
    if not path:
        raise OSError("Missing compositor socket. Start HyprTrack from your desktop session.")
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as client:
        client.settimeout(1)
        client.connect(path)
        client.sendall(query)
        with client.makefile("rb") as stream:
            limit = 16 * 1024 * 1024
            if sway:
                header = stream.read(14)
                if len(header) != 14 or header[:6] != b"i3-ipc":
                    raise OSError("Invalid Sway IPC reply")
                size, kind = struct.unpack("=II", header[6:])
                if kind != 4 or size > limit:
                    raise OSError("Unexpected Sway tree response")
                data = stream.read(size)
                if len(data) != size:
                    raise OSError("Incomplete Sway tree")
            else:
                data = stream.readline(limit)
            return json.loads(data)


def _sway():
    pending = [_request(os.getenv("SWAYSOCK"), b"i3-ipc" + struct.pack("=II", 0, 4), sway=True)]
    while pending:
        node = pending.pop()
        pending.extend(node.get("nodes", []))
        pending.extend(node.get("floating_nodes", []))
        if node.get("focused"):
            app = node.get("app_id") or (node.get("window_properties") or {}).get("class")
            if app:
                return str(node["id"]), app, node.get("name") or ""
    return None


def _niri():
    response = _request(os.getenv("NIRI_SOCKET"), b'"FocusedWindow"\n')
    window = response["Ok"]["FocusedWindow"]
    if window and window.get("app_id"):
        return str(window["id"]), window["app_id"], window.get("title") or ""
    return None


def _wlroots():
    try:
        result = subprocess.run(["wlrctl", "toplevel", "list", "state:active"],
                                capture_output=True, timeout=2, check=True)
    except subprocess.SubprocessError as exc:
        raise OSError("wlrctl needs the foreign toplevel management protocol") from exc
    rows = result.stdout.decode("utf-8", "replace").splitlines()
    if len(rows) != 1:
        return None
    app, sep, title = rows[0].partition(": ")
    return (app, app, title) if app and sep else None


def read_focus(backend):
    try:
        value = {"sway": _sway, "niri": _niri, "wlroots": _wlroots}[backend]()
        if value and not all(isinstance(field, str) for field in value):
            raise ValueError()
        return value
    except (ValueError, KeyError, TypeError, AttributeError, RecursionError) as exc:
        raise OSError(f"Malformed {backend} window data") from exc
