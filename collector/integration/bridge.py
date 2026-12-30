"""Exercise the collector on an isolated session bus."""
import subprocess
import sys
import time
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from linux_focus import Bridge
with_bus = Bridge()
try:
    for fields in [("abc", "Terminal", "Test"), ("", "", "")]:
        p = subprocess.Popen(["gdbus", "call", "--session", "--dest", with_bus.name,
            "--object-path", with_bus.path, "--method", with_bus.name+".Focus", *fields])
        for _ in range(100):
            with_bus.read()
            if p.poll() is not None:
                break
            time.sleep(.03)
        assert p.wait(timeout=2)==0
        assert with_bus.read()==(fields if fields[1] else None)
finally:
    with_bus.close()
