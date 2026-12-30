#!/bin/bash
# Run under a disposable Xvfb server with an isolated session bus.
set -euo pipefail
[[ -n ${DISPLAY:-} && -z ${WAYLAND_DISPLAY:-} ]]
export XDG_RUNTIME_DIR=$(mktemp -d)
export HOME="$XDG_RUNTIME_DIR" XDG_SESSION_TYPE=wayland XDG_CURRENT_DESKTOP=niri
export QT_QPA_PLATFORM=wayland LIBGL_ALWAYS_SOFTWARE=1
trap 'kill "${client:-}" "${wm:-}" 2>/dev/null || true; rm -rf -- "$HOME"' EXIT
touch "$HOME/config.kdl"
niri --config "$HOME/config.kdl" &
wm=$!
for i in {1..100}; do
  if compgen -G "$HOME/niri.*.sock" >/dev/null; then break; fi
  kill -0 "$wm"
  sleep .1
done
export NIRI_SOCKET=$(find "$HOME" -name 'niri.*.sock' -print -quit)
test -S "$NIRI_SOCKET"
export WAYLAND_DISPLAY=$(find "$HOME" -name 'wayland-*' -type s -printf '%f' -quit)
kdialog --title HyprTrackFixture --msgbox "Test" &
client=$!
for i in {1..100}; do
  if niri msg -j focused-window | grep -q HyprTrackFixture; then break; fi
  sleep .1
done
python3 collector/hyprtrack-monitor.py --once --db "$HOME/test.db"
python3 -c 'import sqlite3,os; row=sqlite3.connect(os.path.expanduser("~/test.db")).execute("select app_class,window_full from activity_samples").fetchone(); assert "kdialog" in row[0].lower() and "HyprTrackFixture" in row[1],row'
