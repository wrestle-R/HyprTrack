#!/bin/bash
set -euo pipefail
export WLR_BACKENDS=headless WLR_LIBINPUT_NO_DEVICES=1 WLR_RENDERER=pixman
export XDG_RUNTIME_DIR=$(mktemp -d)
export HOME="$XDG_RUNTIME_DIR"
trap 'kill "$wm" 2>/dev/null || true; wait "$wm" || true; rm -rf -- "$XDG_RUNTIME_DIR"' EXIT
printf 'xwayland disable\noutput * resolution 1200x800\n' > "$HOME/config"
sway -c "$HOME/config" &
wm=$!
for i in {1..60}; do
  if compgen -G "$HOME/sway-ipc.*.sock" >/dev/null; then break; fi
  sleep .2
done
export SWAYSOCK=$(find "$HOME" -name 'sway-ipc.*.sock' -print -quit)
test -S "$SWAYSOCK"
swaymsg exec 'foot --app-id=hyprtrack-ci --title=Fixture sleep 60'
for i in {1..60}; do
  if swaymsg -t get_tree | grep -q hyprtrack-ci; then break; fi
  sleep .2
done
python3 collector/hyprtrack-monitor.py --diagnose
python3 collector/hyprtrack-monitor.py --once --db "$HOME/temp.db"
python3 -c 'import sqlite3,os; assert sqlite3.connect(os.path.expanduser("~/temp.db")).execute("select app_class from activity_samples").fetchone()==("hyprtrack-ci",)'
# A second window ensures the wlroots fallback filters inactive clients.
export WAYLAND_DISPLAY=$(find "$HOME" -name 'wayland-*' -type s -printf '%f' -quit)
swaymsg exec 'foot --app-id=second --title="Second: Fixture" sleep 60'
for i in {1..60}; do
  if [[ $(wlrctl toplevel list state:active) == "second: Second: Fixture" ]]; then break; fi
  sleep .2
done
unset SWAYSOCK
python3 collector/hyprtrack-monitor.py --once --db "$HOME/wlr.db"
python3 -c 'import sqlite3,os; assert sqlite3.connect(os.path.expanduser("~/wlr.db")).execute("select app_class, window_full from activity_samples").fetchone()==("second","Second: Fixture")'
