#!/usr/bin/env bash
# Run only on a disposable Linux runner with a private X server and session bus.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_OS:-} == Linux ]] || exit 2
cd "$(dirname "$0")/../.."
scratch=$(mktemp -d)
cleanup() {
  # The session bus exits before the document portal releases its FUSE mount.
  # Never descend into the mount. Surface a persistent leak as a failed check.
  for delay in 0.1 0.2 0.5 1 2 3; do
    if ! mountpoint -q "$scratch/runtime/doc" &&
       rm -rf --one-file-system -- "$scratch" 2>/dev/null; then
      return
    fi
    sleep "$delay"
  done
  rm -rf --one-file-system -- "$scratch"
}
trap cleanup EXIT
mkdir -p "$scratch/home" "$scratch/runtime"
chmod 700 "$scratch/runtime"
env -i PATH="/usr/bin:/bin" HOME="$scratch/home" XDG_RUNTIME_DIR="$scratch/runtime" \
    LANG=C.UTF-8 XDG_CURRENT_DESKTOP=GNOME XDG_SESSION_TYPE=x11 GDK_BACKEND=x11 \
    LIBGL_ALWAYS_SOFTWARE=1 WEBKIT_DISABLE_DMABUF_RENDERER=1 APPIMAGE_EXTRACT_AND_RUN=1 \
    xvfb-run -a dbus-run-session -- bash -euo pipefail <<'SMOKE'
bash next/public/install.sh --autostart
timeout 30 xdotool search --sync --onlyvisible --name 'HyprTrack Desktop' >/dev/null
id=$(xdotool search --onlyvisible --name 'HyprTrack Desktop' |head -1)
xdotool windowfocus "$id"
sleep 1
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
first=$(pids)
[[ $first =~ ^[0-9]+$ ]]
if flock -n "$db.lock" true; then echo "Recorder lock missing"; exit 1; fi
kill -TERM "$first"
flock -w 10 "$db.lock" true
gio launch "$entry"
sleep 3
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
    assert db.execute('SELECT count(*) FROM activity_samples').fetchone()[0] > 0
PY
echo "Installed v2.4.0, launched saved XDG entry, verified activity and removed login entry."
SMOKE
