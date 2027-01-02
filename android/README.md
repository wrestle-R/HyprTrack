# HyprTrack for Android

I built [HyprTrack](../README.md) because I wanted to know where my time went on my laptop. Then I wanted to know how much of that time I also spent on my phone.

[Download the Android APK](https://gethyprtrack.vercel.app/android) · [SHA-256 checksum](https://gethyprtrack.vercel.app/androidsum) · [Setup guide](https://gethyprtrack.vercel.app/docs/android)

<img src="guide/dashboard.png" width="286" alt="Today shows 3 hours and 14 minutes of sample screen time, an hourly chart and the apps used most.">

## Track this phone

1. On Android 10 or newer, [check the APK](guide/build.md#check-the-download) and open it. If Android asks, allow installation from the app you used to open the file.
2. Tap **Get started → Allow Usage Access**, select HyprTrack in Android Settings and turn it on. Return and tap **Continue**. Notifications are optional.
3. Tap **Skip for now** on the pairing screen, review your preferences and choose **Finish setup**. Use another app for a few minutes, then tap an hour on **Today**.

Your phone works offline without a HyprTrack account. **Dataflow** shows the Wi-Fi and mobile totals Android reports, which can arrive late. Open **Today → All apps** for Activity. Tap an app to set a daily reminder. You can keep using it after the alert.

Focus starts off. Turn on **Settings → Focus and wellbeing → Enable Focus** to use the timer, even without Usage Access. You can also [add a home screen widget](guide/design.md#home-screen-widgets).

## See both screens

On your computer open **Settings → Devices → Pair a phone** in HyprTrack Desktop. On Android open **Settings → Connected devices** and scan the QR or paste the one-time pairing code. [Confirm on both screens](https://gethyprtrack.vercel.app/docs/connect). Each device keeps its own history. [See what stays offline and how much data sharing uses](guide/connect.md#when-a-device-goes-offline). If you spent an hour on both at once, [Combined](guide/connect.md#read-a-combined-day) counts that hour once when both devices have detailed records.

[Permissions and storage](guide/design.md) · [Pairing and privacy](guide/connect.md) · [Tests and measurements](guide/verification.md) · [Build and signing](guide/build.md)
