# HyprTrack

![HyprTrack dashboard with sample activity](assets/dashboard.png)

I built this dashboard because I'd spend all day on my laptop and still have no idea what I spent all that time doing.

It's called **Hypr**Track because it was only supposed to work on Hyprland. Now I'm trying to package it properly for every Linux distro, and the name's stuck. I'm not creative enough to come up with a better one and I don't care enough to try.

## Install on Linux

Run this in a desktop terminal. It installs the dashboard and starts the recorder now and at login. App names and window titles stay on your machine. Leave off `-s -- --autostart` if you'd rather start recording yourself.

```sh
curl -fsSL https://gethyprtrack.vercel.app/install.sh | bash -s -- --autostart
```

You'll need x86_64 Linux with glibc, GTK 3, WebKitGTK 4.1 and Python 3.10+. GNOME and Plasma on Wayland need a [desktop bridge](collector/LINUX.md). Mac builds are still in testing.

[Website](https://gethyprtrack.vercel.app) · [Setup and permissions](https://gethyprtrack.vercel.app/docs/collector) · [Background usage](https://gethyprtrack.vercel.app/docs/performance) · [Release files](https://github.com/wrestle-R/HyprTrack/releases/latest)
