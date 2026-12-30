"""Run in a private Xvfb instance. No real window data or user database."""
from pathlib import Path
import os
import sqlite3
import subprocess
import sys
import tempfile
import time
from Xlib import X, Xatom, display

root = Path(__file__).resolve().parents[1]
d = display.Display()
screen = d.screen()
w = screen.root.create_window(0, 0, 120, 120, 0, screen.root_depth)
w.set_wm_class("writer", "Writer")
w.set_wm_name("Legacy title")
w.map()
active = d.intern_atom("_NET_ACTIVE_WINDOW")
screen.root.change_property(active, Xatom.WINDOW, 32, [w.id])
d.sync()
with tempfile.TemporaryDirectory() as folder:
    db = Path(folder)/"test.db"
    command = [sys.executable, str(root/"hyprtrack-monitor.py"), "--db", str(db)]
    env = dict(os.environ, XDG_SESSION_TYPE="x11", HOME=folder)
    subprocess.run(command+["--diagnose"], check=True, env=env)
    assert not db.exists()
    subprocess.run(command+["--once"], check=True, env=env)
    p = subprocess.Popen(command, env=env)
    try:
        def wait(query):
            for _ in range(80):
                assert p.poll() is None
                with sqlite3.connect(db) as conn:
                    if conn.execute(query).fetchone():
                        return
                time.sleep(.1)
            raise AssertionError(query)
        wait("SELECT 1 FROM activity_samples WHERE app_class='Writer' AND window_full='Legacy title' AND window_address IS NOT NULL")
        w.change_property(d.intern_atom("_NET_WM_NAME"), d.intern_atom("UTF8_STRING"), 8, "नमस्ते".encode())
        d.sync()
        wait("SELECT 1 FROM activity_samples WHERE window_full='नमस्ते'")
        screen.root.change_property(active, Xatom.WINDOW, 32, [0])
        d.sync()
        wait("SELECT 1 FROM activity_samples WHERE window_full='नमस्ते' AND ended_at IS NOT NULL")
        child = w.create_window(0, 0, 15, 15, 0, screen.root_depth)
        child.map()
        w.change_property(d.intern_atom("_NET_WM_NAME"), d.intern_atom("UTF8_STRING"), 8, b"Parent")
        child.set_input_focus(X.RevertToParent, X.CurrentTime)
        screen.root.delete_property(active)
        d.sync()
        wait("SELECT 1 FROM activity_samples WHERE app_class='Writer' AND window_full='Parent'")
    finally:
        p.terminate()
        assert p.wait(timeout=15) == 0
