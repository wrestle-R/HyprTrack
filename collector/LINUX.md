# Record screen time on Linux

Open HyprTrack Desktop once. It installs the collector and bridges under
`~/.local/bin/hyprtrack/collector`. The dashboard and recorder run separately.
Upgrading on Hyprland? Keep your existing startup command and restart the
collector after opening the new app.

The desktop packages target x86_64 glibc Linux with GTK 3 and WebKitGTK 4.1.
The collector runs on Python 3.10+ and needs SQLite. Its Alpine tests cover
the collector only. Reports and daily rollovers use India time (UTC+05:30).

## Choose your integration

| Backend | Detection | Requirements |
| --- | --- | --- |
| `hyprland` | `HYPRLAND_INSTANCE_SIGNATURE` or `hyprland` in `XDG_CURRENT_DESKTOP` | Hyprland Unix sockets (no extra Python package) |
| `x11` | `XDG_SESSION_TYPE=x11`, or `DISPLAY` outside Wayland | Python Xlib (`python3-xlib` / `python-xlib`) |
| `sway` | `SWAYSOCK` | Sway IPC socket (no extra Python package) |
| `niri` | `NIRI_SOCKET` or `niri` in `XDG_CURRENT_DESKTOP` | niri Unix socket (no extra Python package) |
| `gnome` | Wayland + `gnome` in `XDG_CURRENT_DESKTOP` | PyGObject (`python3-gi` / `python-gobject`) + opt-in GNOME extension |
| `plasma` | Wayland + `kde`/`plasma` in `XDG_CURRENT_DESKTOP` | PyGObject (`python3-gi` / `python-gobject`) + opt-in KWin script |
| `wlroots` | Other Wayland sessions | `wlrctl` and compositor support for foreign toplevel management |
| `network` | No graphical session detected | Network monitoring only (no focus or lock checks) |

Install the matching dependencies first. The collector chooses a backend
automatically. To override its choice, pass e.g. `--backend sway`. A Wayland
session with XWayland still needs a native focus source. Desktops that hide
focus can use `--backend network` for Dataflow alone.

## GNOME Shell on Wayland

The optional extension declares GNOME Shell versions 45 through 51. The runner
fixture targets GNOME 46. Copy the extension after each upgrade.

```sh
dest="${XDG_DATA_HOME:-$HOME/.local/share}/gnome-shell/extensions/focus@hyprtrack.local"
mkdir -p "$dest"
cp -R ~/.local/bin/hyprtrack/collector/bridges/gnome/. "$dest/"
```

Sign out and back in. Run `gnome-extensions enable focus@hyprtrack.local`.
Use `gnome-extensions disable focus@hyprtrack.local` to stop sending focus.

## Plasma 6 on Wayland

Install or refresh the KWin script.

```sh
dest="${XDG_DATA_HOME:-$HOME/.local/share}/kwin/scripts/hyprtrack"
mkdir -p "$dest"
cp -R ~/.local/bin/hyprtrack/collector/bridges/plasma/. "$dest/"
```

Enable **HyprTrack Focus** in System Settings → Window Management → KWin Scripts.
Toggle it off and on after updating. Turn it off to stop sharing focus. The
script needs an unlocked response from Plasma’s ScreenSaver service.

Both opt-in bridges send the active app and title to the collector over the
local session bus. Use them only in a trusted session.

## Verify before recording

Run these commands in a terminal on your desktop. Stop any running GNOME or
Plasma collector first because only one process can receive the bridge calls.

```sh
cd ~/.local/bin/hyprtrack/collector
./hyprtrack-monitor.py --diagnose
```

The diagnostic prints the backend and checks focus without printing a window
title or writing history. A bridge can take up to ten seconds to respond.
When it says `Focus available.`, run `./hyprtrack-monitor.py`. Stop with Ctrl+C.
The default database is `hyprtrack.db` beside the script.

## Start at login

The [installer](https://gethyprtrack.vercel.app/install.sh) with `--autostart`
starts the recorder now and on subsequent graphical logins. It uses your
standard Hyprland, Sway or niri config, or the XDG file
`~/.config/autostart/hyprtrack-recorder.desktop`. No root privileges are
needed. Check [login and permissions](https://gethyprtrack.vercel.app/docs/collector)
for removal and bridge setup. See [measured background usage](https://gethyprtrack.vercel.app/docs/performance)
for the cost of leaving the recorder running.

For manual setup, choose one method. Start the recorder inside the session so it inherits the
compositor socket. Replace `/home/YOUR_USERNAME` with your actual home path.

**Hyprland** with hyprland.conf

```ini
exec-once = $HOME/.local/bin/hyprtrack/collector/hyprtrack-monitor.py
```

**Sway** in ~/.config/sway/config

```text
exec ~/.local/bin/hyprtrack/collector/hyprtrack-monitor.py
```

**niri** in ~/.config/niri/config.kdl

```kdl
spawn-at-startup "/home/YOUR_USERNAME/.local/bin/hyprtrack/collector/hyprtrack-monitor.py"
```

**GNOME, Plasma and other XDG desktops** in
`~/.config/autostart/hyprtrack-collector.desktop`

```ini
[Desktop Entry]
Type=Application
Name=HyprTrack Collector
Exec=/home/YOUR_USERNAME/.local/bin/hyprtrack/collector/hyprtrack-monitor.py
```

## Locking and history

Hyprland uses native lock and window events. Older builds may lack a lock
query. Other desktops check logind when available. PyGObject avoids running
loginctl on each check. GNOME also clears focus when its extension stops.
If your locker neither reports a lock nor clears focus, the last app can
keep accruing time. Check this on your desktop before relying on lock detection.
Short focus changes between samples can be missed. Use Settings → History to
review retention before recording.

## Optional network capture

Install NetHogs with TCP and UDP support (`-C`), `setfacl` and `setcap`.
The filesystem must support ACLs and file capabilities. Inspect the exported
setup script before granting privileges.

```sh
sudo bash ~/.local/bin/hyprtrack/collector/setup-network.sh "$USER"
```

The script gives your user access to a root-owned copy at
`/usr/local/libexec/hyprtrack/nethogs`. It grants the copy network capture,
process inspection and filesystem read capabilities. Keep the dashboard and
collector unprivileged. Repeat setup after upgrading NetHogs. To revoke
capture, stop the collector, remove that private copy and restart the collector.
