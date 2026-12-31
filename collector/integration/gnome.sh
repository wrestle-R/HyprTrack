#!/bin/bash
# A private GNOME Shell instance on the runner. No user settings or display.
set -euo pipefail
[[ -z ${DISPLAY:-} && -z ${WAYLAND_DISPLAY:-} ]]
export XDG_RUNTIME_DIR=$(mktemp -d)
export HOME="$XDG_RUNTIME_DIR" XDG_CURRENT_DESKTOP=GNOME XDG_SESSION_TYPE=wayland
export XDG_DATA_HOME="$HOME/.local/share" XDG_CONFIG_HOME="$HOME/.config" XDG_CACHE_HOME="$HOME/.cache"
export GSETTINGS_BACKEND=keyfile LIBGL_ALWAYS_SOFTWARE=1
cleanup() {
  # The compositor writes to its private home while it exits.
  for pid in "${client:-}" "${wm:-}"; do
    if [[ -n "$pid" ]]; then
      kill "$pid" 2>/dev/null || true
      wait "$pid" 2>/dev/null || true
    fi
  done
  rm -rf -- "$HOME"
}
trap cleanup EXIT
dir="$XDG_DATA_HOME/gnome-shell/extensions"
mkdir -p "$dir"
cp -r collector/bridges/gnome "$dir/focus@hyprtrack.local"
gsettings set org.gnome.shell enabled-extensions "['focus@hyprtrack.local']"
gsettings set org.gnome.shell welcome-dialog-last-shown-version '99.0'
gnome-shell --headless --wayland --no-x11 --virtual-monitor 1280x720 &
wm=$!
for i in {1..100}; do
  if compgen -G "$HOME/wayland-*" >/dev/null; then break; fi
  kill -0 "$wm"
  sleep .2
done
export WAYLAND_DISPLAY=$(find "$HOME" -name 'wayland-*' -type s -printf '%f' -quit)
test -n "$WAYLAND_DISPLAY"
foot --app-id=hyprtrack-ci --title=Fixture sleep 50 &
client=$!
/usr/bin/python3 collector/hyprtrack-monitor.py --once --db "$HOME/test.db"
/usr/bin/python3 -c 'import sqlite3,os; row=sqlite3.connect(os.path.expanduser("~/test.db")).execute("select app_class,window_full from activity_samples").fetchone(); assert row==("hyprtrack-ci","Fixture"),row'
