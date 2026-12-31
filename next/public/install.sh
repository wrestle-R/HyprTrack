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

main() {
  umask 077
  [[ $(uname -s) == Linux ]] || die "The Mac build is still in testing. No files changed."
  [[ $(uname -m) == x86_64 ]] || die "This release needs x86_64 Linux."
  [[ $EUID != 0 ]] || die "Run this as your desktop user, without sudo."
  [[ ${HOME:-} == /* && $HOME != *$'\n'* && $HOME != *$'\r'* ]] || die "Invalid home directory."
  local bin="$HOME/.local/bin" auto=false replace=false
  local target="$bin/hyprtrack-desktop.AppImage" recorder="$bin/hyprtrack/collector/hyprtrack-monitor.py"
  local url='https://github.com/wrestle-R/HyprTrack/releases/download/v2.4.0/HyprTrack.Desktop_2.4.0_amd64.AppImage'
  local digest='64168ef394a571a36129fa7110f427f27a7f197794dc23a21ff950faffb9d145'
  python3 -c 'import sys,sqlite3; sys.exit(sys.version_info < (3,10))' || die "Install Python 3.10+ with SQLite."
  local option
  for option in "$@"; do
    case "$option" in
      --autostart) auto=true ;;
      --disable-autostart) login_item disable; return ;;
      --replace) replace=true ;;
      *) die "Options: --autostart, --disable-autostart, --replace" ;;
    esac
  done
  [[ -n ${DISPLAY:-}${WAYLAND_DISPLAY:-} ]] || die "Run this from your graphical desktop."
  for tool in curl sha256sum flock; do command -v "$tool" >/dev/null || die "Install $tool first."; done
  getconf GNU_LIBC_VERSION >/dev/null 2>&1 || die "The AppImage needs glibc."
  mkdir -p "$bin"
  exec 9<"$bin"
  flock -n 9 || die "Another installation is in progress."
  [[ ! -L $target && (! -e $target || -f $target) ]] || die "Preserved the existing path at $target."
  if [[ ! -e $target || $(sha256sum <"$target") != "$digest  -" ]]; then
    if [[ -e $target && $replace != true ]]; then
      die "A different AppImage is installed. Quit it and pass --replace to replace it with v2.4.0."
    fi
    tmp=$(mktemp -d "$bin/.hyprtrack.XXXXXXXX")
    trap 'rm -rf -- "$tmp"' EXIT
    curl --proto '=https' --proto-redir '=https' -fSL --retry 3 --connect-timeout 15 --max-time 600 "$url" -o "$tmp/app"
    [[ $(sha256sum <"$tmp/app") == "$digest  -" ]] || die "Checksum failed. Existing files are unchanged."
    chmod 755 "$tmp/app"
    mv -T -- "$tmp/app" "$target"
  fi
  chmod u+x "$target"
  printf 'Verified HyprTrack v2.4.0 at %s\n' "$target"
  # Close the install lock in both children and never feed a shell pipe to them.
  local state="${XDG_STATE_HOME:-$HOME/.local/state}/hyprtrack"
  mkdir -p "$state"
  if [[ ! -c /dev/fuse || ! -r /dev/fuse || ! -w /dev/fuse ]]; then export APPIMAGE_EXTRACT_AND_RUN=1; fi
  nohup "$target" 9<&- </dev/null >"$state/desktop.log" 2>&1 &
  local pid=$!
  for i in {1..150}; do
    if [[ -x "$recorder" ]]; then break; fi
    kill -0 "$pid" 2>/dev/null || break
    sleep 0.2
  done
  [[ -x "$recorder" ]] || die "The dashboard could not export the recorder. See $state/desktop.log and https://gethyprtrack.vercel.app/docs/collector"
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
