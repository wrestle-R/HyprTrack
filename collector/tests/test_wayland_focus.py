import json
import os
import socket
import struct
import sys
import tempfile
import threading
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import wayland_focus


def _sway_frame(payload: bytes, kind: int = 4, size: int | None = None) -> bytes:
    if size is None:
        size = len(payload)
    return b"i3-ipc" + struct.pack("=II", size, kind) + payload


class WaylandFocusTests(unittest.TestCase):
    def _serve(self, respond):
        tmpdir = tempfile.TemporaryDirectory()
        self.addCleanup(tmpdir.cleanup)
        path = os.path.join(tmpdir.name, "ipc.sock")
        server = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        server.bind(path)
        server.listen(1)
        received = []

        def handle():
            try:
                conn, _ = server.accept()
            except OSError:
                return
            with conn:
                conn.settimeout(1)
                try:
                    received.append(conn.recv(1024))
                    respond(conn)
                except OSError:
                    pass

        thread = threading.Thread(target=handle, daemon=True)
        thread.start()
        self.addCleanup(lambda: (server.close(), thread.join(timeout=1)))
        return path, received

    def test_sway_focus_and_xwayland_fallback(self):
        tree = {
            "id": 1,
            "nodes": [
                {"id": 10, "app_id": "background", "name": "Ignore", "focused": False},
                {"id": 42, "app_id": "foot", "name": "Shell", "focused": True},
            ],
            "floating_nodes": [],
        }
        path, received = self._serve(lambda c: c.sendall(_sway_frame(json.dumps(tree).encode())))
        with patch.dict(os.environ, {"SWAYSOCK": path}, clear=True):
            self.assertEqual(wayland_focus.read_focus("sway"), ("42", "foot", "Shell"))
        self.assertEqual(received, [b"i3-ipc" + struct.pack("=II", 0, 4)])

        xwayland_tree = {
            "id": 1,
            "nodes": [{"id": 10, "app_id": "background", "name": "Ignore", "focused": False}],
            "floating_nodes": [
                {"id": 77, "app_id": None, "window_properties": {"class": "XTerm"}, "name": None, "focused": True},
            ],
        }
        path, _ = self._serve(lambda c: c.sendall(_sway_frame(json.dumps(xwayland_tree).encode())))
        with patch.dict(os.environ, {"SWAYSOCK": path}, clear=True):
            self.assertEqual(wayland_focus.read_focus("sway"), ("77", "XTerm", ""))

    def test_sway_empty_focus(self):
        trees = [
            {"id": 1, "nodes": [{"id": 10, "app_id": "bg", "name": "Bg", "focused": False}]},
            {"id": 1, "nodes": [{"id": 11, "app_id": None, "window_properties": {}, "focused": True}]},
        ]
        for tree in trees:
            path, _ = self._serve(lambda c, t=tree: c.sendall(_sway_frame(json.dumps(t).encode())))
            with patch.dict(os.environ, {"SWAYSOCK": path}, clear=True):
                self.assertIsNone(wayland_focus.read_focus("sway"))

    def test_sway_malformed_data(self):
        cases = [
            b"bad",
            _sway_frame(b"{}", kind=2),
            _sway_frame(b"", size=16 * 1024 * 1024 + 1),
            _sway_frame(b"{}", size=10),
            _sway_frame(b"{not-json"),
            _sway_frame(json.dumps({"id": 1, "app_id": "foot", "name": 123, "focused": True}).encode()),
        ]
        for raw in cases:
            with self.subTest(raw=raw[:20]):
                path, _ = self._serve(lambda c, data=raw: c.sendall(data))
                with patch.dict(os.environ, {"SWAYSOCK": path}, clear=True):
                    with self.assertRaises(OSError):
                        wayland_focus.read_focus("sway")

    def test_niri_focus_and_empty(self):
        ok = {"Ok": {"FocusedWindow": {"id": 7, "app_id": "org.gnome.TextEditor", "title": "notes.md"}}}
        path, received = self._serve(lambda c: c.sendall((json.dumps(ok) + "\n").encode()))
        with patch.dict(os.environ, {"NIRI_SOCKET": path}, clear=True):
            self.assertEqual(wayland_focus.read_focus("niri"), ("7", "org.gnome.TextEditor", "notes.md"))
        self.assertEqual(received, [b'"FocusedWindow"\n'])

        for response in [
            {"Ok": {"FocusedWindow": None}},
            {"Ok": {"FocusedWindow": {"id": 8, "app_id": "", "title": "Untitled"}}},
        ]:
            path, _ = self._serve(lambda c, r=response: c.sendall((json.dumps(r) + "\n").encode()))
            with patch.dict(os.environ, {"NIRI_SOCKET": path}, clear=True):
                self.assertIsNone(wayland_focus.read_focus("niri"))

    def test_niri_malformed_data(self):
        cases = [
            b"not-json\n",
            b"[]\n",
            b'{"Err":"unavailable"}\n',
            b'{"Ok":{"FocusedWindow":{"app_id":"foot"}}}\n',
            b'{"Ok":{"FocusedWindow":{"id":1,"app_id":99}}}\n',
        ]
        for raw in cases:
            with self.subTest(raw=raw):
                path, _ = self._serve(lambda c, data=raw: c.sendall(data))
                with patch.dict(os.environ, {"NIRI_SOCKET": path}, clear=True):
                    with self.assertRaises(OSError):
                        wayland_focus.read_focus("niri")

    def test_missing_sockets(self):
        with patch.dict(os.environ, {}, clear=True):
            for backend in ("sway", "niri"):
                with self.assertRaisesRegex(OSError, "Missing compositor socket"):
                    wayland_focus.read_focus(backend)

        with tempfile.TemporaryDirectory() as tmpdir:
            missing = os.path.join(tmpdir, "does-not-exist.sock")
            for backend, var in (("sway", "SWAYSOCK"), ("niri", "NIRI_SOCKET")):
                with patch.dict(os.environ, {var: missing}, clear=True):
                    with self.assertRaises(OSError):
                        wayland_focus.read_focus(backend)
