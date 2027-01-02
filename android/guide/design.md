# How HyprTrack measures a day

## Tracking on this phone

Android records activity transitions. [UsageStatsManager](https://developer.android.com/reference/android/app/usage/UsageStatsManager#queryEvents(long,long)) keeps a short event history. HyprTrack requests today and the previous two calendar days on first import and rollover. It reads today on later refreshes. A long gap can outlast Android’s retained events. A missing reading is different from a recorded zero.

On Android 15 and newer, HyprTrack [asks Android to filter the events](https://developer.android.com/reference/android/app/usage/UsageEventsQuery.Builder#setEventTypes(int...)) before sending them to the app. Normal tracking needs app transitions, lock state, display changes, startup and shutdown. The optional desktop session comparison only needs display changes, startup and shutdown. Older versions filter the results inside HyprTrack.

The last resumed app owns the interval. A pause, screen lock, display turning off or an orderly shutdown ends it. A second activity in the same package does not imply a context switch. Split screen and picture in picture can make the active window ambiguous. A background audio player does not get screen time for playing music. An idle screen can still count. An abrupt loss of power can leave a gap. Screen wake events are a proxy for pickups. The keyguard being hidden is a proxy for unlocking. Neither measures physically lifting the phone.

Times use absolute milliseconds with exclusive ends. Midnight splits a session. Repeated clock hours share a label. Days retain their recording zone. Comparisons use recorded days, and disclose missing coverage. The device selector requests desktop results in the phone’s time zone. A compacted day from another zone cannot always be moved accurately.

[NetworkStatsManager](https://developer.android.com/reference/android/app/usage/NetworkStatsManager) supplies historical Wi-Fi and mobile counters, including background transfers. Android may group apps by UID, delay counts or withhold a network. Totals can differ from your carrier’s bill. Dataflow never inspects packets or installs a VPN.

## Home screen widgets

Open **Settings → Widgets** or use **Add widget** below a report. Pick a size to preview, choose Detailed or Simple, then adjust the theme and background opacity. Confirm placement in your launcher. If your launcher only lets you add widgets from the home screen, touch and hold an empty space and choose **Widgets → HyprTrack**.

Touch and hold a placed widget to resize it. What fits depends on your launcher’s grid and padding. To change one copy, use the launcher’s edit action or return to **Settings → Widgets** and select that copy. Cancel leaves the previous design in place.

- **Screen time** shows today’s total. Taller layouts add the hourly chart.
- **Daily goal** shows how much of the target you’ve used. Tap it to set the target.
- **Top apps** lists the apps you used most today. A removed app can appear with its initial.
- **Last 7 days** includes today. Only days with readings count toward the average.
- **Pickups** shows the events Android reports. Screen unlocks are a separate count.
- **Data today** uses Android’s historical network counters. A missing transport stays unavailable.
- **Focus** appears when enabled in **Settings → Focus and wellbeing**. The play control starts your last duration. Tap the time to open Focus.

These widgets show only this phone’s readings, even when the app is displaying your desktop. A launcher can see the widget content you place on your home screen. The system picker uses example data. Widgets don’t request lock screen placement. If Android reports a lock screen host, HyprTrack hides the reading.

## What runs with the window closed

Usage Access is needed to import screen time and system data counters. Notification permission is for reminders. Optional notification access counts incoming notifications by package when enabled separately. It does not retain notification text. Camera access is for QR scanning. Connect uses the internet permission for local sockets and the selected remote method. Standalone tracking needs no account or internet.

WorkManager schedules a four-hour reconciliation. A separate persisted JobScheduler check requests a 15-minute interval for active limits and frequent reminders, 30 minutes with widgets or a daily check otherwise. Opening the app refreshes the report. While visible, the app checks for updates once a minute. Network imports are normally spaced at least 15 minutes apart. Manual refresh and day changes also request fresh counters. Android chooses when jobs run.

Focus is off by default. Enable it under **Settings → Focus and wellbeing**. The timer uses elapsed time until reboot and a wall-clock deadline across reboots. Completion alarms are inexact. Completed sessions are credited to their end date. Limits are reminders. There is no Accessibility service, overlay, website blocking or per-site browsing history.

## If tracking falls behind

Unlock the phone after a restart. Open the app, check **Settings → Permissions**, re-enable Usage Access if necessary and refresh. Android [can defer jobs and boot broadcasts](https://developer.android.com/topic/performance/background-optimization) for restricted apps. After force stop, open HyprTrack again. Try the normal battery setting first. Only change restrictions if imports go missing.

| Device | Check if reminders or imports arrive late |
| --- | --- |
| Pixel | Check [app battery usage](https://support.google.com/pixelphone/answer/6090612) and background access. |
| Samsung Galaxy | Check [Sleeping apps and Deep sleeping apps](https://www.samsung.com/ae/support/mobile-devices/how-to-manage-sleeping-apps-to-save-battery-life-on-your-galaxy-device/). |
| Xiaomi and Poco | Check [Background autostart](https://www.mi.com/my/support/faq/details/KA-507608/) and per-app battery protection. |
| OnePlus | Look for Allow background activity in [app battery management](https://service.oneplus.com/content/dam/support/user-manuals/common/OxygenOS_14.0_User_Manual.pdf#page=180). |
| Oppo and Realme | Look for the [app’s battery usage](https://support.oppo.com/en/answer/?aid=2171043) and whether background activity is restricted. |
| Vivo | Check the app’s background power and autostart controls if available. |

Menu names differ by model. These are troubleshooting suggestions. No vendor-specific hardware results are claimed.

## Storage and control

Room keeps this phone’s daily totals, foreground intervals, hourly breakdowns, wake and unlock counts, focus records, network observations and exclusion rules in private SQLite storage. Android backup and device transfer are disabled. Each device keeps its own history. [Connect](connect.md) keeps only pairing settings across launches.

* **Smart storage** keeps three calendar months of app sessions and 30 days of network samples. Daily summaries stay indefinitely.
* **Keep everything** retains all available details and summaries going forward.
* **Privacy mode** removes all history older than three calendar months, including summaries. It requires confirmation. Switching back cannot recover deleted history.

Delete individual sessions or days, exclude an app, or clear the history. A cutoff prevents deleted history from being reimported from the system. Android retains its own logs independently. An explicit export is readable JSON. Store it somewhere private. Import fills missing days. The app cannot erase copies you exported.

## Wrapped

December 30 and 31 use the phone’s local date. Use **Settings → About and updates** for developer preview. Missing days break streaks. The finale lets you hide app names, choose a theme and export either orientation. Sharing creates a temporary PNG for the receiving app. Once saved or shared, that image can outlive the connection.

## Why the screens work this way

[Apple Screen Time](https://support.apple.com/en-ie/guide/iphone/iphbfa595995/ios) and [Android Digital Wellbeing](https://support.google.com/android/answer/9346420) put familiar day totals close to the apps that produced them. Today uses that order. A weekly report has room to show the pattern behind a total. A phone wake and an unlock have different meanings here, so the app explains both.

[Galaxy’s app timers](https://www.samsung.com/us/support/answer/ANS10001357/), [StayFree](https://userguide.stayfreeapps.com/main-functions/limits-on-the-go) and [ScreenZen](https://screenzen.co/) all approach limits differently. HyprTrack puts a reminder on the app’s report. A reminder can arrive late, but it needs no access to control another app. Focus stays out of the navigation until you choose to use it. [ActivityWatch’s local storage model](https://docs.activitywatch.net/en/latest/privacy.html) is useful for understanding the tradeoff with remote views. A disconnect leaves the last completed report in memory with its refresh time. Original records stay on their own devices.

The Android app uses Compose, Room and Flow. The application supplies a single tracking instance to the UI and background jobs. Kotlin handles Android events, permissions, reports and overlap. The desktop companion reads the existing SQLite schema in a read-only snapshot. A common Go engine handles device identity, transport and framing on both sides. This keeps device-specific data collection separate and avoids shipping the desktop webview or its Rust runtime on the phone.
