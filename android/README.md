# HyprTrack for Android

I built [HyprTrack](https://github.com/wrestle-R/HyprTrack) because I wanted to know where my time went on my laptop. Then I wanted to know how much of that time I also spent on my phone.

<img src="guide/dashboard.png" width="286" alt="HyprTrack on Android showing an hourly chart and the apps used most today, with synthetic activity">

HyprTrack works offline. Your phone keeps its history, your laptop keeps its own, and neither needs a HyprTrack account. Pair them if you want to see both. An hour spent using the two together counts once when both have detailed records.

## Get started

There’s no public Android release yet. Use a signed test APK or [build from source](guide/build.md). Verify the checksum, then open the APK on Android 10 or newer. Android may ask you to allow installation from that app.

Choose **Allow Usage Access**, enable HyprTrack in Android Settings and come back. Tap **Skip for now** on the pairing screen to use just your phone. You can also skip Usage Access and try the focus timer from **Settings → Focus and wellbeing**.

Tap a bar to inspect an hour. Open **Activity** to set an app reminder. **Dataflow** shows the Wi-Fi and mobile totals Android reports, which can arrive late. Limits remind you. They don’t block apps.

Open **Settings → Widgets** to preview a [home screen widget](guide/design.md#home-screen-widgets). You can give two copies different layouts and colors.

To add a laptop later, open **Settings → Connected devices** and scan the QR code from the [desktop companion](guide/connect.md). The regular desktop installer doesn’t include it yet. When the laptop is online, tap **Combined** above the report to see [where your time overlaps](guide/connect.md#read-a-combined-day).

[Permissions and storage](guide/design.md) · [Pairing and privacy](guide/connect.md) · [Tests and performance](guide/verification.md) · [Build and signing](guide/build.md)
