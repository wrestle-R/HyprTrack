"""CI on a Windows runner. Attribute a known download to the requesting process."""
import os
from pathlib import Path
import sys
import time
import urllib.request

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "collector"))
from windows_traffic import ApprovedTraffic, ProcessTraffic

path = Path(sys.argv[1]).resolve()
standard = len(sys.argv) > 2
if standard:
    sys.stdout = sys.stderr = open("trace.log", "w", buffering=1)
    try:
        ProcessTraffic(path).close()
    except OSError as error:
        assert error.winerror == 5
    else:
        raise AssertionError("Expected Windows access denial for an ordinary user")
    traffic = ApprovedTraffic()
    assert traffic.read() is None
    print("Waiting for approved helper")
    for _ in range(100):
        if traffic.read() is not None:
            break
        time.sleep(0.1)
    else:
        raise AssertionError("Helper did not connect")
else:
    traffic = ProcessTraffic(path)
try:
    # The runner's other applications are not part of this assertion.
    tag = sys.argv[2] if standard else os.environ['GITHUB_SHA']
    url = f"https://raw.githubusercontent.com/wrestle-R/HyprTrack/{tag}/assets/dashboard.png"
    totals = [0, 0]
    traffic.read()
    with urllib.request.urlopen(url, timeout=20) as response:
        data = response.read()
    assert data == Path("dashboard.png" if standard else "assets/dashboard.png").read_bytes()
    for _ in range(10):
        time.sleep(1)
        rows, lost = traffic.read()
        assert not lost, "ETW reported incomplete traffic"
        for (key, label, scope), (rx, tx) in rows.items():
            if key == "windows:python.exe" and scope == "app":
                totals[0] += rx
                totals[1] += tx
        if totals[0] >= len(data) and totals[1] > 0:
            break
    print("Download payload, python receive and send bytes:", len(data), *totals)
    assert len(data) <= totals[0] < len(data) * 1.5 and totals[1] > 0, "Wrong process totals"
finally:
    traffic.close()
# Stop must release the ETW session immediately, including during updates.
if not standard:
    ProcessTraffic(path).close()
