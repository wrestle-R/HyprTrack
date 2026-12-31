# How HyprTrack works

## What a minute means

Android records activity transitions even when the dashboard is closed. With Usage Access, HyprTrack reads those transitions from [UsageStatsManager](https://developer.android.com/reference/android/app/usage/UsageStatsManager#queryEvents(long,long)). The system keeps only a few days of events. The first import requests today and the preceding two calendar days. An empty report can mean missing history.

The most recently resumed app gets the time until it pauses, another app takes its place, the screen locks or Android shuts down. Two windows never receive the same minute. In split screen, the latest resume is an approximation of attention. Opening the same app in a different activity does not count as a switch. Long stretches of inactivity with the display awake can still count. A crash or an abrupt power loss can leave an incomplete interval.

Calendar days follow the phone's time zone. A session crossing midnight contributes to both days. The two occurrences of a repeated hour share a label. When travelling, earlier summaries keep their recorded dates. The 7 and 30 day averages use calendar days, including days without readings.

## What a byte means

[NetworkStatsManager](https://developer.android.com/reference/android/app/usage/NetworkStatsManager) reports Wi-Fi and mobile data usage where the OS permits it. The query includes foreground and background traffic. Each UID contributes once per bucket. Android can hide packages, group processes under a shared ID, delay updates or withhold a whole transport. These totals can differ from a carrier bill. HyprTrack never reads packets, websites, SIM identifiers or network addresses.

## Lifecycle

A persisted Android job reconciles daily summaries and the last recorded day after restart. Opening the app refreshes the report. The dashboard refreshes once a minute while visible. Routine network imports are spaced at least 15 minutes apart except at a date or time zone change. Pulling a fresh report with the refresh button also requests network totals. With no widgets or limits the job requests a four-hour interval. A widget brings that down to 30 minutes and a daily limit to 15 minutes. Android decides when to run it. The job is cancelled when neither Usage Access nor an active focus timer needs it.

Focus sessions store a deadline and use the monotonic clock until a reboot. After a reboot the wall clock supplies the remaining time. A one-shot inexact alarm requests a completion check. Battery saving can delay notifications. Identical completion attempts cannot add a session twice. Completed sessions count toward the day they finish. Cancelling a session discards it.

After a restart, unlock the device. A force stop, disabling background work, revoking usage access or aggressive manufacturer restrictions can prevent automatic imports. Open HyprTrack again to resume. A long interruption can exceed Android's event retention window.

## Privacy and storage

The APK has no internet permission, advertising libraries or remote analytics. Its internal SQLite database stores calendar days, foreground milliseconds by package, 24 hourly totals per day, app switches, longest stretches, focus session totals and traffic counters. It never writes raw usage transitions, activity class names, window contents or notification text from other apps.

Smart storage folds network identities into daily totals after 90 days. Keep all summaries preserves the existing detail. Last 3 months permanently removes older history after explicit confirmation. Switching back cannot recover discarded rows. Clearing local history also sets an import boundary, so reopening the dashboard cannot simply reconstruct the erased period from Android. The OS retains its own records independently. Backups and device transfer are disabled in the manifest and extraction rules.

## Optional sync later

The LocalHistory boundary returns calendar summaries independently of Android's collectors. No sync service, network client, account or pairing key exists in this app. If sync is added, make it a separate opt-in adapter. Pair devices explicitly, use an established authenticated encrypted transport and protect device credentials with Android Keystore. Send only approved aggregates with their source device, time zone, date, schema version and revision. Replace a previously synced revision instead of summing duplicates. Keep devices separate for overlapping minutes. Respect deletion boundaries, propagate removals and let the user revoke a device. Keep package identities out of sync by default.

## Wrapped

Open Wrapped in Settings to see a portrait story about the current year. The year menu appears when other years have saved activity. The story uses one set of numbers from start to finish, even if a new import runs while you watch. Typical use is the median of days with screen time. A streak needs consecutive calendar days. Missing days break the streak. Peak hour adds time within the same local hour across days.

Use the arrows or swipe to change chapters. Tap the center to pause. With system animations off, the story waits for you to advance. The share icon opens the preview directly. Save PNG writes a 1080 × 1600 image under Pictures/HyprTrack. Share opens Android’s chooser. A saved or shared copy is outside HyprTrack’s history controls. Clearing local history does not remove copies you saved to Pictures or sent elsewhere.
