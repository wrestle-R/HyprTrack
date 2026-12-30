#!/bin/bash
# Run on a private session bus with a new home and runtime directory.
set -euo pipefail
[[ -z ${DISPLAY:-} && -z ${WAYLAND_DISPLAY:-} ]]
export XDG_RUNTIME_DIR=$(mktemp -d)
export HOME="$XDG_RUNTIME_DIR" XDG_CURRENT_DESKTOP=KDE XDG_SESSION_TYPE=wayland
export XDG_CONFIG_HOME="$HOME/.config" XDG_DATA_HOME="$HOME/.local/share"
export XDG_CACHE_HOME="$HOME/.cache" XDG_STATE_HOME="$HOME/.local/state"
export QT_QPA_PLATFORM=wayland LIBGL_ALWAYS_SOFTWARE=1 KWIN_COMPOSE=Q
export QT_NO_XDG_DESKTOP_PORTAL=1 PYTHONDONTWRITEBYTECODE=1
unset XDG_SESSION_ID
if command -v dbus-update-activation-environment >/dev/null 2>&1; then
  dbus-update-activation-environment HOME XDG_RUNTIME_DIR XDG_CONFIG_HOME XDG_DATA_HOME XDG_CACHE_HOME XDG_STATE_HOME
fi
trap 'rm -rf -- "$HOME"' EXIT
mkdir -p "$XDG_DATA_HOME/kwin/scripts" "$XDG_CONFIG_HOME" "$HOME/collector"
cp -r collector/bridges/plasma "$XDG_DATA_HOME/kwin/scripts/hyprtrack"
cp collector/hyprtrack-monitor.py collector/linux_focus.py "$HOME/collector/"
printf '[Plugins]\nhyprtrackEnabled=true\n' > "$XDG_CONFIG_HOME/kwinrc"
python3 -B collector/integration/plasma_lock.py
