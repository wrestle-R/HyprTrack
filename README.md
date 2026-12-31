# HyprTrack

Screen time for every desktop.

![HyprTrack dashboard with sample activity](assets/dashboard.png)

[Try the dashboard](https://gethyprtrack.vercel.app/demo) with a year of sample data.

I built this dashboard because I'd spend all day on my laptop and still have no idea what I spent all that time doing.

It's called **Hypr**Track because it was only supposed to work on Hyprland. Now I'm trying to get it working on every desktop. The name stuck. I'm not creative enough to come up with a better one and I don't care enough to try.

**[Linux](https://gethyprtrack.vercel.app/releases)** is available on x86_64. **[Mac](https://gethyprtrack.vercel.app/docs/mac)** runs on Apple Silicon and Intel. **[Windows](https://gethyprtrack.vercel.app/windows)** is available for x64 PCs.

## Install on Linux

Run this in a desktop terminal. It installs the dashboard and starts the recorder now and at login. App names and window titles stay on your machine. Leave off `-s -- --autostart` if you'd rather start recording yourself.

```sh
curl -fsSL https://gethyprtrack.vercel.app/install.sh | bash -s -- --autostart
```

You'll need x86_64 Linux with glibc, GTK 3, WebKitGTK 4.1 and Python 3.10+. GNOME and Plasma on Wayland need a [desktop bridge](collector/LINUX.md).

## Install on Mac

This build has no Apple Developer ID or notarization. [Read the Mac setup notes](https://gethyprtrack.vercel.app/docs/mac) before opting in. The same script picks the right build for your Mac, checks the download and starts recording now and at login.

```sh
curl -fsSL https://gethyprtrack.vercel.app/install.sh | HYPRTRACK_ALLOW_UNSIGNED_MAC=1 bash -s -- --autostart
```

## Install on Windows

[Download the Windows installer (.exe)](https://gethyprtrack.vercel.app/windows) or use the [PowerShell command](https://gethyprtrack.vercel.app/docs/windows). The installer is unsigned. Open HyprTrack from Start and turn on **Settings → General → Record at login** when you’re ready. For app downloads and uploads, open **Dataflow → Enable per-app usage** and approve the network helper for this recorder session. Without approval you’ll still see adapter totals.

[Android app](android/) · [Website](https://gethyprtrack.vercel.app) · [Setup and permissions](https://gethyprtrack.vercel.app/docs/collector) · [Background usage](https://gethyprtrack.vercel.app/docs/performance) · [Release files](https://gethyprtrack.vercel.app/releases)
