#!/usr/bin/env bash
# Run only on a disposable Linux runner with a private X server and session bus.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_OS:-} == Linux ]] || exit 2
cd "$(dirname "$0")/../.."
source tauri/scripts/smoke-home.sh
scratch=$(mktemp -d)
trap 'cleanup_smoke_home "$scratch"' EXIT
mkdir -p "$scratch/home" "$scratch/runtime"
chmod 700 "$scratch/runtime"
env -i PATH="/usr/bin:/bin" HOME="$scratch/home" XDG_RUNTIME_DIR="$scratch/runtime" \
    LANG=C.UTF-8 XDG_CURRENT_DESKTOP=GNOME XDG_SESSION_TYPE=x11 GDK_BACKEND=x11 \
    LIBGL_ALWAYS_SOFTWARE=1 WEBKIT_DISABLE_DMABUF_RENDERER=1 APPIMAGE_EXTRACT_AND_RUN=1 \
    xvfb-run -a dbus-run-session -- bash -euo pipefail <<'SMOKE'
installer_log=$(mktemp "$HOME/install.XXXXXX")
bash next/public/install.sh --autostart | tee "$installer_log"
installed_version=$(sed -nE 's/^Verified HyprTrack (v[0-9]+\.[0-9]+\.[0-9]+) at .+$/\1/p' "$installer_log")
[[ $installed_version =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]]
timeout 30 xdotool search --sync --onlyvisible --name 'HyprTrack Desktop' >/dev/null
id=$(xdotool search --onlyvisible --name 'HyprTrack Desktop' |head -1)
xdotool windowfocus "$id"
entry="$HOME/.config/autostart/hyprtrack-recorder.desktop"
desktop-file-validate "$entry"
worker="$HOME/.local/bin/hyprtrack/collector/hyprtrack-monitor.py"
db="${worker%/*}/hyprtrack.db"
test -x "$worker"
# Only the process whose argv contains this throwaway home's full script path.
pids() {
  python3 - "$worker" <<'PY'
from pathlib import Path
import sys
for file in Path('/proc').glob('[0-9]*/cmdline'):
    try:
        argv = file.read_bytes().split(b'\0')
    except OSError:
        continue
    if len(argv) >= 2 and argv[1] == sys.argv[1].encode():
        print(file.parent.name)
PY
}
# A mapped GTK window can change focus while WebKit initializes. In the
# private X server, keep a known client focused until the installed recorder
# commits its observation. Each launch must write its own distinct row.
wait_for_activity() {
  python3 - "$db" "$1" <<'PYX'
from pathlib import Path
from Xlib import X, display
import contextlib, sqlite3, sys, time

db, marker = Path(sys.argv[1]), sys.argv[2]
with contextlib.closing(display.Display()) as session:
    screen = session.screen()
    window = screen.root.create_window(0, 0, 120, 120, 0, screen.root_depth)
    window.set_wm_class("hyprtrack-test", marker)
    window.set_wm_name(marker)
    window.map()
    session.sync()
    deadline = time.monotonic() + 20
    while time.monotonic() < deadline:
        window.set_input_focus(X.RevertToParent, X.CurrentTime)
        session.sync()
        if db.is_file():
            # The recorder may still hold the schema lock on first launch.
            # Stay inside this poll's deadline and surface other SQL errors.
            try:
                with contextlib.closing(sqlite3.connect(db.as_uri() + "?mode=ro", uri=True, timeout=0.2)) as con:
                    if con.execute("SELECT 1 FROM sqlite_master WHERE name='activity_samples'").fetchone() and con.execute(
                        "SELECT 1 FROM activity_samples WHERE app_class=? AND window_full=? LIMIT 1",
                        (marker, marker),
                    ).fetchone():
                        print(f"Recorded {marker} in the installed database")
                        break
            except sqlite3.OperationalError as error:
                # The Ubuntu 22.04 runner uses Python 3.10 without sqlite_errorcode.
                if str(error).partition(":")[0] not in (
                    "database is locked", "database table is locked", "database schema is locked"
                ):
                    raise
        time.sleep(0.2)
    else:
        raise SystemExit(f"No activity from {marker} within 20 seconds")
PYX
}
wait_for_activity HyprTrackInitialLaunch
first=$(pids)
[[ $first =~ ^[0-9]+$ ]]
if flock -n "$db.lock" true; then echo "Recorder lock missing"; exit 1; fi
kill -TERM "$first"
flock -w 10 "$db.lock" true
gio launch "$entry"
wait_for_activity HyprTrackLoginLaunch
second=$(pids)
[[ $second =~ ^[0-9]+$ && $second != "$first" ]]
if flock -n "$db.lock" true; then echo "Recorder lock missing"; exit 1; fi
bash next/public/install.sh --disable-autostart
test ! -e "$entry"
kill -TERM "$second"
flock -w 10 "$db.lock" true
python3 - "$db" <<'PY'
import sqlite3, sys
with sqlite3.connect(sys.argv[1]) as db:
    assert db.execute('PRAGMA integrity_check').fetchone() == ('ok',)
    assert db.execute(
        "SELECT count(DISTINCT app_class) FROM activity_samples "
        "WHERE app_class IN ('HyprTrackInitialLaunch','HyprTrackLoginLaunch') AND ended_at IS NOT NULL"
    ).fetchone()[0] == 2, "both sessions must be saved and closed"
PY
echo "Installed $installed_version, launched saved XDG entry, verified activity and removed login entry."
SMOKE
