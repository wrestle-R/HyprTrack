# HyprTrack

Local screen-time and internet usage tracking for Linux.
See where your time goes, which apps use your connection, and how your focus changes through the day. Activity history stays on your machine in SQLite. No account required.

[Download](https://github.com/wrestle-R/HyprTrack/releases/latest) · [Website](https://hyprtrack-delta.vercel.app) · [Handbook](https://hyprtrack-delta.vercel.app/docs)

![HyprTrack dashboard in dark mode](tauri/public/dark_screenshot.png)

Track application usage and window titles, browse activity sessions, and check download and upload totals in Dataflow. A built-in Pomodoro timer helps with focus blocks. Six colour palettes support light, dark, and system appearance.

## Widgets

Today's usage, daily average, internet totals, and live network speed in the Hyprland sidebar.

<img src="assets/widgets.png" alt="HyprTrack sidebar widget with usage totals, live network speed and a seven-day chart, above to-do and music widgets" width="380" />

The screenshot uses generic data. This optional [end-4 sidebar integration](https://github.com/wrestle-R/Linux/tree/main/End-4/sidebar) is maintained separately from the desktop app.

## Pomodoro

![HyprTrack's Pomodoro timer](tauri/public/pomodoro_screenshot.png)

## Get started

Run the x86_64 AppImage once on a glibc Linux desktop with GTK 3 and WebKitGTK 4.1. Install Python 3.10+ and the [integration for your desktop](collector/LINUX.md). Existing Hyprland users can keep their startup command and restart the collector after upgrading.

```sh
cd ~/.local/bin/hyprtrack/collector
./hyprtrack-monitor.py --diagnose
./hyprtrack-monitor.py
```

Hyprland, Sway and niri use their own sockets. X11 needs Python Xlib. Other compatible wlroots sessions use wlrctl. GNOME and Plasma on Wayland need the optional bridges. The diagnostic checks focus without saving a window title. A desktop that hides focus cannot provide screen time.

For optional Dataflow capture, install NetHogs with TCP and UDP support, ACL tools and setcap. Read [the setup script](collector/setup-network.sh) before running `sudo bash ~/.local/bin/hyprtrack/collector/setup-network.sh "$USER"`. It gives a private NetHogs copy elevated capture permissions for your user.

Settings → History lets you keep everything or limit retention. Smart storage keeps three calendar months of screen-time detail, 30 days of network detail and daily totals indefinitely. Privacy mode also deletes older summaries. See the [handbook](https://hyprtrack-delta.vercel.app/docs) for backups and updates.

[MIT license](LICENSE)
