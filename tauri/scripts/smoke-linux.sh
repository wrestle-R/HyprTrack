#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 1 ]]; then
  echo "Usage: bash $0 /path/to/hyprtrack-desktop" >&2
  exit 2
fi

if [[ ! -x "$1" ]]; then
  echo "Executable not found or not executable: $1" >&2
  exit 1
fi

for cmd in xvfb-run dbus-run-session xdotool timeout cmp readlink; do
  if ! command -v "$cmd" >/dev/null 2>&1; then
    echo "Required command not found: $cmd" >&2
    exit 1
  fi
done

app_bin="$(readlink -f -- "$1")"
script_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
collector_src="$(cd -- "$script_dir/../../collector" && pwd)"

source "$script_dir/smoke-home.sh"
temp="$(mktemp -d)"
trap 'cleanup_smoke_home "$temp"' EXIT

home_dir="$temp/home"
runtime_dir="$temp/runtime"
mkdir -p \
  "$home_dir/.config" \
  "$home_dir/.local/share" \
  "$home_dir/.local/state" \
  "$home_dir/.cache" \
  "$runtime_dir"
chmod 0700 "$runtime_dir"

# Clear inherited session variables so Xvfb, DBus, HOME, and XDG stay isolated
# and no StatusNotifierWatcher/Hyprland session is available to create a tray.
env -i \
  PATH="${PATH:-/usr/local/bin:/usr/bin:/bin}" \
  LANG=C.UTF-8 \
  HOME="$home_dir" \
  XDG_CONFIG_HOME="$home_dir/.config" \
  XDG_DATA_HOME="$home_dir/.local/share" \
  XDG_STATE_HOME="$home_dir/.local/state" \
  XDG_CACHE_HOME="$home_dir/.cache" \
  XDG_RUNTIME_DIR="$runtime_dir" \
  XDG_SESSION_TYPE=x11 \
  GDK_BACKEND=x11 \
  APPIMAGE_EXTRACT_AND_RUN=1 \
  WEBKIT_DISABLE_DMABUF_RENDERER=1 \
  LIBGL_ALWAYS_SOFTWARE=1 \
  xvfb-run -a -s '-screen 0 1440x960x24' dbus-run-session -- \
  bash -euo pipefail -c '
    app_bin="$1"
    collector_src="$2"

    test -n "${DBUS_SESSION_BUS_ADDRESS:-}"
    test -z "${HYPRLAND_INSTANCE_SIGNATURE:-}"

    "$app_bin" &
    pid=$!
    cleanup() {
      if kill -0 "$pid" 2>/dev/null; then
        kill "$pid" 2>/dev/null || true
        wait "$pid" 2>/dev/null || true
      fi
    }
    trap cleanup EXIT

    timeout 25 xdotool search --sync --onlyvisible --name "HyprTrack Desktop" >/dev/null
    sleep 3
    test ! -e "$XDG_CONFIG_HOME/HyprTrackConnect"

    collector_dir="$HOME/.local/bin/hyprtrack/collector"
    for rel in \
      hyprtrack-monitor.py hyprtrack_network.py network-schema.sql setup-network.sh \
      bridges/gnome/metadata.json bridges/plasma/metadata.json \
      linux_focus.py \
      wayland_focus.py \
      bridges/gnome/extension.js \
      bridges/plasma/contents/code/main.js; do
      test -f "$collector_dir/$rel"
      cmp "$collector_src/$rel" "$collector_dir/$rel"
    done

    test -x "$collector_dir/hyprtrack-monitor.py"
    "$collector_dir/hyprtrack-monitor.py" --help >/dev/null
    # AppImage login must load the embedded engine without opening a second
    # window or starting sharing for someone who has never paired a phone.
    timeout 15 "$app_bin" --connect-login
    test -f "$XDG_CONFIG_HOME/HyprTrackConnect/service.lock"
    test ! -e "$XDG_CONFIG_HOME/HyprTrackConnect/port"
    test ! -e "$XDG_CONFIG_HOME/HyprTrackConnect/devices.enc"
    kill -0 "$pid"
    echo "Window and installed collector checks passed."
  ' _ "$app_bin" "$collector_src"
