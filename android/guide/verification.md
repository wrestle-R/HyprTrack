# Running and measuring HyprTrack on Android

## Build and test

[Android on GitHub Actions](../../.github/workflows/android.yml) runs from this repository when Android files change. Select **Android → Run workflow** for a manual build. The runner installs Android SDK 36 and uses Java 17 and the checked-in Gradle wrapper. It runs unit tests, builds the app and instrumentation packages, shrinks the release build and runs debug and release lint. The manifest check requires the permissions for Usage Access and optional Connect. Broad package visibility, an Accessibility service and a VPN service fail the check.

The same packages run on Android 10, 13, 16 and 17. To cover the intervening versions without rebuilding, select [Emulator diagnostics](../../.github/workflows/android-recheck.yml) on the same branch, supply the Android push run number and choose **additional**. That runs Android 11, 12, 12L, 14 and 15 (API 30, 31, 32, 34 and 35). Each runner saves the checksums of the APKs it received. The Android 17 job uses a wider portrait window and a [16 KB system image](https://developer.android.com/guide/practices/page-sizes). It checks the reported API level and page size before installation, then loads the native Connect library in the optimized app. This tests a wide layout without simulating a hinge or a change of posture. The app targets API 36. Moving to target 37 will require handling [Android 17 local network permission](https://developer.android.com/about/versions/17/behavior-changes-17#local-network-protection-permission).

The packages artifact contains the debug build, its instrumentation package and an **unsigned** optimized APK in `release/`. A separate copy in `ci-only/` uses the disposable runner’s debug certificate to test upgrades. Only sign the original unsigned APK for distribution. The debug and test packages share the release application ID but use a different certificate. Install updates with the same signing key to keep local history.

The emulator suite changes permissions, seeds and clears test history, writes and checks temporary PNGs, starts a timer and reboots the virtual device. Use only on a fresh disposable runner. The runner requests one restart and waits up to four minutes for Android to finish a new boot. It records both boot counts in `boot-count.txt`. Before reopening HyprTrack it verifies Usage Access, the completion alarm and the persisted background job. Android can deliver the boot broadcast after the system reports that startup finished.

After the reboot test, the runner installs the optimized test copy over the debug app without clearing storage. A separate [framework-only driver](../ci/upgrade/) can run without any of the debug app’s Kotlin or AndroidX test classes. It checks that the dashboard appears, the settings and history file survive, Usage Access and the scheduled job remain in place and the Wrapped file provider and native Connect library load. This exercises the shrinker and packaging. The separate signed upgrade on Android 15 checks the distribution certificate.

The [Battery Saver](https://developer.android.com/topic/performance/power/test-power) and [Doze](https://developer.android.com/training/monitoring-device-state/doze-standby) test runs only on a disposable emulator. It checks the reported power modes, closes the dashboard, lets the foreground refresh interval expire and reopens it through the launcher intent. A separate test backgrounds and resumes the same activity three times. A passing test requires an automatic new import, the original focus deadline and a persisted job. It does not measure energy use or promise that Android will run a job during sleep.

## What the measurements cover

The optimized upgrade test records 15 seconds with Today visible and 15 seconds after the activity closes. It waits two seconds before each sample. Usage Access is on. The test keeps the app process alive and reports its CPU time and final PSS, including the instrumentation runner. These quiet intervals cannot measure daily battery drain.

A forced refresh imports Android’s activity events and requests the available network counters. Six consecutive forced refreshes are a stress test. They include the debug app, Compose work and the test runner in one process. A normal background job runs much less often. Memory below uses proportional set size (PSS), which assigns each process a proportional share of shared pages. Database sizes exclude temporary journal files and the operating system’s activity logs.

The signed build measurements use process CPU ticks from the Android emulator and PSS from Android’s memory report. The launcher sample measures a quiet interval between jobs. It cannot estimate energy use over a day. A physical phone with a SIM and normal charging, sleep and manufacturer power settings is needed to measure real battery impact or to compare traffic with carrier totals.

## Android 1.1.0 test builds

The Android 1.1.0 test builds use synthetic activity and have no public release. See the [Android workflow](../../.github/workflows/android.yml) for current results.

On an Android 15 x86_64 emulator the first signed candidate upgraded 1.0 in place, with an identical certificate and a matching installed APK checksum. At the welcome screen the process used 0.10 seconds of CPU over 60.08 seconds, ending at 34.9 MiB PSS. In the background it used 0.09 seconds over 60.12 seconds, ending at 34.2 MiB. Those samples do not measure battery drain or a day of tracking.

### Combined and widgets

The [report tests](https://github.com/wrestle-R/HyprTrack/actions/runs/53010681936) passed on a compact Android 10 phone, Android 13 tablet and Android 16 phone. They check shared minutes, partial network coverage, app names that match across devices, the large-text selector, returning from the launcher and dropping an active report after revocation.

The [live dashboard test](https://github.com/wrestle-R/HyprTrack/actions/runs/53026017442) used the Android app’s regular device selector and a Linux peer with its own SQLite fixture. The phone showed 3h 28m, the computer 23m and Combined 3h 33m. The 18m on both screens counted once. The test verified that Android enabled screen capture protection while viewing remote data. Linux revoked access while the report was visible. The app returned to the original phone history, released capture protection and removed the remote app label from the screen. A search for that label in local files, databases, preferences and decrypted pairing settings found no match.

The widget suite renders all seven designs from local fixtures and checks the launcher host, screen-reader labels and two copies with independent settings. A separate Android 15 Pixel Launcher session exercised all 16 combinations of 1–4 rows and columns on Screen time, canceling an edit, changing a goal, and starting and finishing a Focus session. The reminder arrived about 50 seconds late during one run. Alarms are inexact.

The [Settings pairing test](https://github.com/wrestle-R/HyprTrack/actions/runs/53036678728) skipped pairing during onboarding and returned through Connected devices. It decoded the Linux invitation image and supplied the result at the camera boundary. The test canceled the first confirmation, scanned again, paired, checked both reports and revoked access. The Android and Linux apps used a real local connection. This test can’t measure lens focus or scanning in poor light.

### Android to Linux

Choose **Android to Linux → dashboard** to test the pairing screen. The test checks a known desktop app name against the phone’s own history, files, caches and decrypted pairing settings twice, once with the comparison open and again after revocation. It checks the app’s Android log buffer in memory between two markers. Missing markers fail the run. The Linux peer checks that a request for one day of sessions stays within that day and that its response omits the window title. Only the test result and aggregate timings go into the job log.

The [connection workflow](../../.github/workflows/android-probe.yml) decodes a generated desktop QR image, checks the Android peer’s identity, reads reports both ways, then revokes access. A 22-minute phone history and 23-minute desktop history shared 11 minutes. Both reads returned **34 minutes combined**. The first two replies totaled 532 bytes of JSON. Rechecking unchanged data took 88 bytes. These figures exclude requests, protocol headers and encryption overhead.

| Route | Pairing | Day median / p95 | First combined | Unchanged | Android CPU for 21 day queries |
| --- | ---: | ---: | ---: | ---: | ---: |
| [Local network](https://github.com/wrestle-R/HyprTrack/actions/runs/53009762854) | 1.08 s | 2.89 / 12.89 ms | 10.62 ms | 6.90 ms | 25 ms |
| [Peer WebRTC](https://github.com/wrestle-R/HyprTrack/actions/runs/53012430022) | 5.10 s | 3.87 / 6.34 ms | 8.68 ms | 8.20 ms | 22 ms |
| [TURN WebRTC](https://github.com/wrestle-R/HyprTrack/actions/runs/53007800887) | 12.23 s | 16.23 / 20.02 ms | 49.86 ms | 41.41 ms | 37 ms |
| [Encrypted WebSocket](https://github.com/wrestle-R/HyprTrack/actions/runs/53009012482) | 17.22 s | 27.13 / 35.35 ms | 86.21 ms | 62.98 ms | 42 ms |

Each row used an Android 16 emulator and its Linux host on a fresh GitHub runner. Day timings cover 21 warm requests for a 321-byte report. Combined timings cover one read and one unchanged refresh, including the Android overlap calculation. Pairing excludes camera use and a human approval delay. The local route uses the [emulator’s host alias](https://developer.android.com/studio/run/emulator-networking-address) to reach a loopback listener. Public routes disable that listener. The peer test refuses both relays. The WebSocket case deliberately makes direct ICE candidates unusable. Results can change with radio conditions, network topology and relay location.

A [second local run](https://github.com/wrestle-R/HyprTrack/actions/runs/53021300430) paired in 1.20 seconds. Day median and p95 were 7.51 and 13.91 ms. The first combined read took 17.82 ms and the unchanged refresh 7.66 ms. The reply sizes stayed at 532 and 88 bytes.

### Embedded Tailscale

The [Android 16 test](https://github.com/wrestle-R/HyprTrack/actions/runs/53010356311) ran two embedded tsnet peers in the app process with off-device packets blocked. A local test authority approved synthetic login challenges. The peers paired in 940 ms. Restarting one peer from its Keystore-protected settings restored its identity and connectivity in 1,231 ms. Revocation stopped both directions. The 21 requests each way used 22 ms of process CPU. Median / p95 was 0.51 / 0.76 ms from the phone and 0.39 / 1.34 ms in reverse. Process PSS rose from 56.2 to 86.3 MiB. That includes both peers, the test authority, a relay and instrumentation. The test authority is absent from production builds.

On Linux, run `sh ci/probe/network.sh` from the Android directory. Each case creates a private network namespace without an internet route. It uses embedded tsnet with an isolated test authority and a tiny synthetic request. The suite confirms pairing, restart with the same identity and revocation. In 21 requests per condition, median / p95 was 73.11 / 73.40 ms with 35 ms delay each way and 2 Mbit/s, 191.04 / 191.24 ms with 90 ms and 512 kbit/s, and 73.00 / 73.32 ms under 35 ms delay and a 2% loss model. These samples test reconnection logic and transport, not a real Tailscale account or mobile carrier.

### Database size

The [desktop benchmark](../../connect/reports/benchmark.md) used synthetic databases from 10 MiB to 5 GiB. The current single-day response stayed at 1,167 bytes. At 5 GiB the median query took 9.89 ms and p95 took 10.82 ms. The same test measured 211.07 ms and 216.23 ms for 30 days. Earlier laptop runs missed some latency targets. A year of summaries took 318 ms using Smart storage and 2.49 s with every sample retained. Requesting intervals in shorter date ranges reduced the time to serve 17,263 pairs from 6.02 s to 363 ms before network latency.

### What still needs hardware

Real camera pairing, SIM data, physical foldables, battery use, manufacturer power management, a real tailnet and Wi-Fi to cellular handoff need physical-device verification. The connection tests use synthetic identities. A disconnected report is cleared in the UI. Instrumentation checks the synthetic remote marker against local state, decrypted pairing settings and fixture files up to 8 MiB. This cannot establish what another app, system service or infrastructure provider retains.

## Earlier signed Android 15 build

On an Android 15 x86_64 phone emulator at 1080 × 2400, the optimized 1.0.0 build from [39face7](https://github.com/wrestle-R/HyprTrack/commit/39face792e4ccb161da3545882dda6603cff29ee) had three days of summaries, Usage Access, notifications and two pinned widgets. No focus timer or reminder was active. The process stayed alive throughout both samples. Later changes to Wrapped spacing, motion and labels do not affect these two screens.

| Screen during sample | Elapsed | Process CPU time | Share of one CPU core | PSS at start and end |
| --- | ---: | ---: | ---: | ---: |
| Today open, no touches | 65.22 s | 0.21 s | 0.32% | 43.5 → 40.0 MiB |
| Launcher showing both widgets | 65.13 s | 0.06 s | 0.09% | 39.3 → 39.3 MiB |

These are individual observations, not an upper bound. They exclude Android’s launcher, system services and the host cost of running an emulator. For a repeat measurement, sample the same process before and after each interval, sum user and kernel ticks from /proc/PID/stat, divide by CLK_TCK and compare with elapsed uptime. Use the TOTAL PSS line from Android’s memory report. Discard the sample if the process restarts.

## Earlier 1.0 emulator checks

In [run 52969040865](https://github.com/wrestle-R/HyprTrack/actions/runs/52969040865), all nine instrumentation tests passed on each device. The reported window size is the app’s Android configuration in density independent pixels. Timings are for **all six** forced refreshes. The test database was 40 KiB on each fresh emulator, too small a sample to predict a year of storage.

| Android | App window | CPU time | Elapsed time | Debug PSS |
| --- | --- | ---: | ---: | ---: |
| 10, compact phone | 274 × 415 dp | 39 ms | 49 ms | 108.7 MiB |
| 13, tablet | 960 × 516 dp | 108 ms | 269 ms | 91.8 MiB |
| 16, phone | 411 × 914 dp | 157 ms | 645 ms | 166.9 MiB |

The checks include access denial and revocation, focus with and without activity access, a restart during a focus session, app limits, duplicate alerts, storage retention, widget inflation, navigating the portrait story and replaying it. Each device also saves light and dark snapshots to the photo library, checks both images against the corresponding previews and removes the test files. Pinning and resizing were exercised separately on Android 15. The Android 15 emulator stayed running during tests.
