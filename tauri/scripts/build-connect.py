"""Build the private desktop service for the target used by Tauri."""

import json
import os
from pathlib import Path
import re
import runpy
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[2]
SERVICE = ROOT / "connect"
OUT = ROOT / "tauri/src-tauri/target/connect"
TAGS = "integrated,mesh,direct,ts_omit_logtail,ts_omit_netlog,ts_omit_cachenetmap,ts_omit_portmapper"


def build(triple):
    arch = {"aarch64": "arm64", "x86_64": "amd64"}[triple.split("-")[0]]
    system = next(s for s in ("linux", "darwin", "windows") if s in triple.split("-"))
    signal = os.environ.get("HYPRTRACK_SIGNAL_URL", "")
    if signal and not re.fullmatch(r"https://[a-zA-Z0-9.-]+(:[0-9]+)?/?", signal):
        raise ValueError("Expected an HTTPS signaling origin")
    flags = "-s -w -X github.com/wrestle-R/HyprTrack/android/connect/direct.SignalURL=" + signal
    out = OUT / ("hyprtrack-connect-" + triple + (".exe" if system == "windows" else ""))
    if system == "windows":
        flags += " -H=windowsgui"
    env = dict(os.environ, GOOS=system, GOARCH=arch, CGO_ENABLED="0")
    env.setdefault("GOMAXPROCS", "3")
    OUT.mkdir(exist_ok=True, parents=True)
    subprocess.run(["go", "build", "-mod=readonly", "-trimpath", "-buildvcs=false",
                    "-tags", TAGS, "-ldflags", flags, "-o", out, "."],
                   cwd=SERVICE, env=env, check=True)

    # Inspect the actual linked dependencies. The Android and desktop builds
    # share code, but SQLite, OS keyrings and platform libraries differ.
    info = json.loads(subprocess.check_output(["go", "version", "-m", "-json", out], cwd=SERVICE))
    settings = {item["Key"]: item.get("Value") for item in info["Settings"]}
    if settings["GOOS"] != system or settings["GOARCH"] != arch or "integrated" not in settings["-tags"].split(","):
        raise ValueError("Unexpected connection engine build")
    licensing = runpy.run_path(str(ROOT / "android/ci/native-notices.py"))
    deps = []
    for dep in info["Deps"]:
        if "Replace" in dep:
            if dep["Path"] not in licensing["LOCAL"] or dep["Replace"].get("Version") != "(devel)":
                raise ValueError("Unrecognized replacement in connection engine")
        else:
            deps.append((dep["Path"], dep["Version"]))
    if not deps:
        raise ValueError("Missing connection engine dependencies")
    content = licensing["notices"](info["GoVersion"], sorted(deps))
    (OUT / "NOTICE.txt").write_bytes(content.replace("HyprTrack Connect for Android",
                                                    "HyprTrack Connect for desktop", 1).encode())


if __name__ == "__main__":
    build(sys.argv[1])
