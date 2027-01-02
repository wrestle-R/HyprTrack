#!/usr/bin/env bash
# curl -fsSL https://gethyprtrack.vercel.app/install.sh | bash -s -- --autostart
# The last line calls main, so an incomplete download cannot start installation.
set -euo pipefail

die() { printf 'HyprTrack: %s\n' "$*" >&2; exit 1; }

login_item() {
  python3 - "$1" "$recorder" <<'PY'
import os, stat, sys, tempfile
from pathlib import Path

action, recorder = sys.argv[1:]
home = Path.home()
config = Path(os.environ.get('XDG_CONFIG_HOME') or home / '.config')
if not config.is_absolute():
    sys.exit('XDG_CONFIG_HOME must be absolute.')
desktop = os.environ.get('XDG_CURRENT_DESKTOP', '').lower().split(':')
xdg = config / 'autostart/hyprtrack-recorder.desktop'
hypr = config / 'hypr'
entries = {
    hypr / 'hyprland.lua': ('--', 'hl.on("hyprland.start", function ()\n    hl.exec_cmd("$HOME/.local/bin/hyprtrack/collector/hyprtrack-monitor.py")\nend)'),
    hypr / 'hyprland.conf': ('#', 'exec-once = "$HOME/.local/bin/hyprtrack/collector/hyprtrack-monitor.py"'),
    config / 'sway/config': ('#', 'exec "$HOME/.local/bin/hyprtrack/collector/hyprtrack-monitor.py"'),
    config / 'niri/config.kdl': ('//', r'spawn-at-startup "sh" "-c" "exec \"$HOME/.local/bin/hyprtrack/collector/hyprtrack-monitor.py\""'),
}
def block(path):
    marker, command = entries[path]
    return f'\n{marker} HyprTrack login\n{command}\n{marker} End HyprTrack login\n'

def replace(path, value, old):
    if path.is_symlink():
        sys.exit(f'{path} is a symlink. Add the command manually. See /docs/collector.')
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as temp:
        temp.write(value.encode())
    try:
        if old is not None:
            if path.read_bytes() != old.encode():
                sys.exit(f'{path} changed. Retry installation.')
            os.chmod(temp.name, stat.S_IMODE(path.stat().st_mode))
            os.replace(temp.name, path)
        else:
            os.link(temp.name, path)
    finally:
        Path(temp.name).unlink(missing_ok=True)

escaped = recorder.replace('%','%%')
for ch in ('\\','"', '$','`'):
    escaped = escaped.replace(ch, '\\'+ch)
escaped = escaped.replace('\\','\\\\')
entry = f'[Desktop Entry]\nType=Application\nName=HyprTrack recorder\nExec="{escaped}"\nTerminal=false\n'
if action == "disable":
    if xdg.is_file() and not xdg.is_symlink() and xdg.read_bytes() == entry.encode():
        xdg.unlink()
    for path in entries:
        if path.is_file() and not path.is_symlink():
            old = path.read_bytes().decode()
            if block(path) in old:
                replace(path, old.replace(block(path), ''), old)
    print('Removed installer-managed login entries. Manual startup commands were left alone.')
    sys.exit()

target = xdg
if os.environ.get('HYPRLAND_INSTANCE_SIGNATURE') or 'hyprland' in desktop:
    target = hypr / ('hyprland.lua' if (hypr/'hyprland.lua').exists() else 'hyprland.conf')
elif os.environ.get('SWAYSOCK') or 'sway' in desktop:
    target = config / 'sway/config'
elif os.environ.get('NIRI_SOCKET') or 'niri' in desktop:
    target = config / 'niri/config.kdl'

if target == xdg:
    if xdg.exists():
        if xdg.read_bytes() != entry.encode():
            sys.exit(f'Preserved your existing {xdg}. Check its startup command.')
    else:
        replace(xdg, entry, None)
else:
    if not target.is_file():
        sys.exit(f'No standard config at {target}. Add {recorder} to your startup commands.')
    old = target.read_bytes().decode()
    paths = [target]
    if target.parent == hypr:
        paths.extend(p for p in hypr.rglob('*') if p.suffix in ('.conf','.lua') and p.is_file())
    if any('hyprtrack-monitor.py' in line for path in paths
           for line in path.read_text(errors='replace').splitlines()
           if not line.lstrip().startswith(('#','--','//'))):
        print('Existing collector command found. Kept your startup configuration.')
        sys.exit()
    if 'HyprTrack login' in old:
        sys.exit(f'Check your edited login entry in {target}.')
    replace(target, old + block(target), old)
print('Recorder login entry:', target)
PY
}

# macOS ships its own release, independent of the Linux updater.
# Use the system Bash 3.2 and tools bundled with macOS.
mac_install() (
  version=2.7.0
  name='HyprTrack Desktop.app'
  release="https://github.com/wrestle-R/HyprTrack/releases/download/macos-v$version"
  launch=true
  auto=initial
  replace=false
  disable=false
  for option in "$@"; do
    case "$option" in
      --autostart) auto=true ;;
      --no-autostart) auto=false ;;
      --disable-autostart) disable=true ;;
      --replace) replace=true ;;
      --no-launch) launch=false ;;
      *) die "Options: --autostart, --no-autostart, --disable-autostart, --replace, --no-launch" ;;
    esac
  done

  parent=/Applications
  if [[ -e "$HOME/Applications/$name" || -L "$HOME/Applications/$name" ]]; then
    parent="$HOME/Applications"
  elif [[ ! -w /Applications && ! -e "/Applications/$name" ]]; then
    parent="$HOME/Applications"
  fi
  destination="$parent/$name"
  recorder="$destination/Contents/Resources/collector/hyprtrack-recorder"
  [[ ! -L "$destination" ]] || die "Preserved the linked app at $destination."
  bundle_id() {
    /usr/libexec/PlistBuddy -c 'Print :CFBundleIdentifier' "$1/Contents/Info.plist"
  }
  if [[ $disable == true ]]; then
    [[ $auto == initial && $replace == false ]] || die "Use --disable-autostart on its own."
    [[ -x "$recorder" && $(bundle_id "$destination") == com.hyprtrack.desktop ]] || die "Open the installed app and turn off Record at login in Settings."
    codesign --verify --deep --strict "$destination"
    "$recorder" --login disable
    return
  fi
  [[ ${HYPRTRACK_ALLOW_UNSIGNED_MAC:-0} == 1 ]] ||
    die "The Mac build has no Apple Developer ID or notarization. No files changed. Review https://gethyprtrack.vercel.app/docs/mac before opting in with HYPRTRACK_ALLOW_UNSIGNED_MAC=1."
  case "$(uname -m)" in
    arm64) arch=aarch64 ;;
    x86_64)
      arch=x64
      # An Apple Silicon Mac can report x86_64 inside a translated shell.
      if [[ $(/usr/sbin/sysctl -n hw.optional.arm64 2>/dev/null || true) == 1 ]]; then arch=aarch64; fi ;;
    *) die "HyprTrack requires an Intel or Apple Silicon Mac." ;;
  esac
  os=$(sw_vers -productVersion)
  [[ ${os%%.*} -ge 13 ]] || die "HyprTrack requires macOS 13 or newer."
  if [[ -e "$destination" && $replace != true ]]; then
    die "Preserved $destination. To update, stop recording, quit the app and add --replace."
  fi

  if [[ $auto == initial && $launch == true && ! -e "$destination" ]]; then
    auto=true
  fi
  asset="HyprTrack.Desktop_${version}_${arch}.dmg"
  work=$(mktemp -d "${TMPDIR:-/tmp}/hyprtrack.XXXXXXXX")
  mount="$work/disk"
  mounted=false
  stage=
  lock=
  cleanup_mac() {
    if [[ $mounted == true ]]; then
      hdiutil detach "$mount" >/dev/null || { printf 'Eject the HyprTrack disk at %s.\n' "$mount" >&2; return 1; }
    fi
    rm -rf -- "$work"
    if [[ -n "$stage" ]]; then
      if [[ -e "$stage/previous.app" ]]; then
        if [[ -e "$destination" ]] || ! mv "$stage/previous.app" "$destination"; then
          printf 'Previous app kept at %s/previous.app\n' "$stage" >&2
          return 1
        fi
      fi
      rm -rf -- "$stage"
    fi
    if [[ -n "$lock" ]]; then rmdir "$lock"; fi
  }
  trap cleanup_mac EXIT
  trap 'exit 1' HUP INT TERM
  printf 'Downloading HyprTrack for macOS (%s). This build is not notarized by Apple.\n' "$arch"
  for file in SHA256SUMS "$asset"; do
    curl --proto '=https' --proto-redir '=https' -fsSL --retry 3 --connect-timeout 15 --max-time 600 "$release/$file" --output "$work/$file"
  done
  expected=$(awk -v file="$asset" '$2 == file { print $1 }' "$work/SHA256SUMS")
  actual=$(shasum -a 256 < "$work/$asset" | awk '{print $1}')
  [[ -n "$expected" && "$expected" == "$actual" ]] || die "Checksum failed. Your existing app is unchanged."
  mkdir "$mount"
  hdiutil attach -nobrowse -readonly -mountpoint "$mount" "$work/$asset" </dev/null >/dev/null
  mounted=true
  [[ -d "$mount/$name" && ! -L "$mount/$name" ]] || die "Expected $name in the verified disk image."
  mkdir -p "$parent"
  mkdir "$parent/.hyprtrack-install" || die "Cannot lock $parent. Check for another installation or missing write access."
  lock="$parent/.hyprtrack-install"
  stage=$(mktemp -d "$parent/.hyprtrack.XXXXXXXX")
  app="$stage/$name"
  ditto "$mount/$name" "$app"
  hdiutil detach "$mount" >/dev/null
  mounted=false
  codesign --verify --deep --strict "$app"
  info="$app/Contents/Info.plist"
  [[ $(bundle_id "$app") == com.hyprtrack.desktop &&
     $(/usr/libexec/PlistBuddy -c 'Print :CFBundleShortVersionString' "$info") == "$version" &&
     -x "$app/Contents/MacOS/hyprtrack-desktop" && -x "$app/Contents/Resources/collector/hyprtrack-recorder" ]] ||
    die "Unexpected app in the disk image. Your existing app is unchanged."
  cpu=arm64
  if [[ $arch == x64 ]]; then cpu=x86_64; fi
  for executable in "$app/Contents/MacOS/hyprtrack-desktop" "$app/Contents/Resources/collector/hyprtrack-recorder"; do
    [[ $(file -b "$executable") == *"$cpu"* ]] || die "The app does not match this Mac’s processor."
  done
  if ! spctl --assess --type execute "$app" >/dev/null 2>&1; then
    printf 'macOS may ask you to approve the first launch. See https://gethyprtrack.vercel.app/docs/mac\n'
  fi
  if [[ -e "$destination" || -L "$destination" ]]; then
    [[ $replace == true && ! -L "$destination" &&
       $(bundle_id "$destination" 2>/dev/null) == com.hyprtrack.desktop ]] ||
      die "Preserved the existing item at $destination."
    if launchctl print "gui/$(id -u)/com.hyprtrack.desktop.recorder" >/dev/null 2>&1 ||
       pgrep -f '^/.*/HyprTrack Desktop[.]app/Contents/MacOS/hyprtrack-desktop( |$)' >/dev/null; then
      die "Stop recording in Settings, then quit HyprTrack before updating."
    fi
    mv "$destination" "$stage/previous.app"
  fi
  mv "$app" "$destination"
  if [[ -e "$stage/previous.app" ]]; then rm -rf -- "$stage/previous.app"; fi
  printf 'Installed HyprTrack v%s at %s.\n' "$version" "$destination"
  if [[ $launch == true ]]; then
    open "$destination" || die "Open $destination in Finder and follow https://gethyprtrack.vercel.app/docs/mac."
  fi
  if [[ $auto == true ]]; then
    "$recorder" --login enable || die "Open HyprTrack, then choose Settings > General > Record at login."
  else
    printf 'To record automatically, open Settings > General > Record at login.\n'
  fi
)

main() {
  umask 077
  [[ $EUID != 0 ]] || die "Run this as your desktop user, without sudo."
  [[ ${HOME:-} == /* && $HOME != *$'\n'* && $HOME != *$'\r'* ]] || die "Invalid home directory."
  case "$(uname -s)" in
    Darwin) mac_install "$@"; return ;;
    Linux) [[ $(uname -m) == x86_64 ]] || die "This release needs x86_64 Linux." ;;
    *) die "Use a supported Linux or macOS desktop." ;;
  esac
  local bin="$HOME/.local/bin" auto=initial replace=false
  local target="$bin/hyprtrack-desktop.AppImage" recorder="$bin/hyprtrack/collector/hyprtrack-monitor.py"
  local url='https://github.com/wrestle-R/HyprTrack/releases/download/v2.7.0/HyprTrack.Desktop_2.7.0_amd64.AppImage'
  local digest='ac48701dc99862c5bf5874ab230c2e2afd505bc3d2dc5f52b8a3598eb6fc19d6'
  python3 -c 'import sys,sqlite3; sys.exit(sys.version_info < (3,10))' || die "Install Python 3.10+ with SQLite."
  local option
  for option in "$@"; do
    case "$option" in
      --autostart) auto=true ;;
      --no-autostart) auto=false ;;
      --disable-autostart) login_item disable; return ;;
      --replace) replace=true ;;
      *) die "Options: --autostart, --no-autostart, --disable-autostart, --replace" ;;
    esac
  done
  [[ -n ${DISPLAY:-}${WAYLAND_DISPLAY:-} ]] || die "Run this from your graphical desktop."
  for tool in curl sha256sum flock; do command -v "$tool" >/dev/null || die "Install $tool first."; done
  getconf GNU_LIBC_VERSION >/dev/null 2>&1 || die "The AppImage needs glibc."
  mkdir -p "$bin"
  exec 9<"$bin"
  flock -n 9 || die "Another installation is in progress."
  [[ ! -L $target && (! -e $target || -f $target) ]] || die "Preserved the existing path at $target."
  if [[ $auto == initial && ! -e "$target" && ! -e "$recorder" ]]; then
    auto=true
  fi
  local reused=true
  if [[ ! -e $target || $(sha256sum <"$target") != "$digest  -" ]]; then
    if [[ -e $target && $replace != true ]]; then
      die "A different AppImage is installed. Quit it and pass --replace to replace it with v2.7.0."
    fi
    tmp=$(mktemp -d "$bin/.hyprtrack.XXXXXXXX")
    trap 'rm -rf -- "$tmp"' EXIT
    curl --proto '=https' --proto-redir '=https' -fSL --retry 3 --connect-timeout 15 --max-time 600 "$url" -o "$tmp/app"
    [[ $(sha256sum <"$tmp/app") == "$digest  -" ]] || die "Checksum failed. Existing files are unchanged."
    chmod 755 "$tmp/app"
    mv -T -- "$tmp/app" "$target"
    reused=false
  fi
  chmod u+x "$target"
  printf 'Verified HyprTrack v2.7.0 at %s\n' "$target"
  # Close the install lock in both children and never feed a shell pipe to them.
  local state="${XDG_STATE_HOME:-$HOME/.local/state}/hyprtrack"
  mkdir -p "$state"
  if [[ ! -c /dev/fuse || ! -r /dev/fuse || ! -w /dev/fuse ]]; then export APPIMAGE_EXTRACT_AND_RUN=1; fi
  # An older executable can exist before the dashboard finishes replacing
  # its Python modules. Wait for this launch to confirm the entire export.
  local log="$state/desktop.log"
  : >"$log"
  nohup "$target" 9<&- </dev/null >>"$log" 2>&1 &
  local pid=$!
  local marker='HyprTrack collector script is available at '
  for i in {1..150}; do
    kill -0 "$pid" 2>/dev/null || break
    grep -Fq "$marker" "$log" && break
    sleep 0.2
  done
  local ready=false
  if grep -Fq "$marker" "$log"; then
    ready=true
  elif [[ $reused == true ]] && ! kill -0 "$pid" 2>/dev/null && wait "$pid"; then
    # A second launch of the same installed app can just focus its window.
    ready=true
  fi
  [[ $ready == true && -x "$recorder" ]] || die "The dashboard could not export the recorder. Quit HyprTrack and retry. See $log and https://gethyprtrack.vercel.app/docs/collector"
  if [[ "$auto" == true ]]; then
    login_item enable
    nohup "$recorder" 9<&- </dev/null >>"$state/recorder.log" 2>&1 &
    local worker=$!
    sleep 1
    if ! kill -0 "$worker" 2>/dev/null && ! python3 - "${recorder%/*}/hyprtrack.db.lock" <<'PYLOCK'
import fcntl, sys
try:
    with open(sys.argv[1], 'rb') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
except BlockingIOError:
    sys.exit(0)
except OSError:
    pass
sys.exit(1)
PYLOCK
    then
      die "Check $state/recorder.log for startup errors."
    fi
    printf 'Check recording in the dashboard. GNOME and Plasma Wayland need the optional bridge.\n'
  else
    printf 'To start recording manually, run %s\n' "$recorder"
  fi
  printf 'Setup and permissions: https://gethyprtrack.vercel.app/docs/collector\n'
}

main "$@"
