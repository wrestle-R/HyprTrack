# Running and measuring HyprTrack on Android

## Build and test

[Android on GitHub Actions](../../.github/workflows/android.yml) runs from this repository when Android files change. Select **Android → Run workflow** for a manual build. The runner installs Android SDK 36 and uses Java 17 and the checked-in Gradle wrapper. It runs unit tests, builds the app and instrumentation packages, shrinks the release build and runs debug and release lint. The manifest check requires the permissions for Usage Access and optional Connect. Broad package visibility, an Accessibility service and a VPN service fail the check.

The same packages run on Android 10, 13, 16 and 17. To cover the intervening versions without rebuilding, select [Emulator diagnostics](../../.github/workflows/android-recheck.yml) on the same branch, supply the Android push run number and choose **additional**. That runs Android 11, 12, 12L, 14 and 15 (API 30, 31, 32, 34 and 35). Each runner saves the checksums of the APKs it received. The Android 17 job uses a wider portrait window and a [16 KB system image](https://developer.android.com/guide/practices/page-sizes). It checks the reported API level and page size before installation, then loads the native Connect library in the optimized app. This tests a wide layout without simulating a hinge or a change of posture. The app targets API 36. Moving to target 37 will require handling [Android 17 local network permission](https://developer.android.com/about/versions/17/behavior-changes-17#local-network-protection-permission).

The packages artifact contains the debug build, its instrumentation package and an **unsigned** optimized APK in `release/`. A separate copy in `ci-only/` uses the disposable runner’s debug certificate to test upgrades. Only sign the original unsigned APK for distribution. The debug and test packages share the release application ID but use a different certificate. Install updates with the same signing key to keep local history.

The emulator suite changes permissions, seeds and clears test history, writes and checks temporary PNGs, starts a timer and reboots the virtual device. Use only on a fresh disposable runner. The runner requests one restart and waits up to four minutes for Android to finish a new boot. It records both boot counts in `boot-count.txt`. It allows up to four more minutes for Android to deliver the boot broadcast. Before reopening HyprTrack it verifies Usage Access, the completion alarm and the persisted background job. Android can deliver the boot broadcast after the system reports that startup finished.

After the reboot test, the runner installs the optimized test copy over the debug app without clearing storage. A separate [framework-only driver](../ci/upgrade/) can run without any of the debug app’s Kotlin or AndroidX test classes. It checks that the dashboard appears, the settings and history file survive, Usage Access and the scheduled job remain in place and the Wrapped file provider and native Connect library load. This exercises the shrinker and packaging. The separate signed upgrade on Android 15 checks the distribution certificate.

The [Battery Saver](https://developer.android.com/topic/performance/power/test-power) and [Doze](https://developer.android.com/training/monitoring-device-state/doze-standby) test runs only on a disposable emulator. It checks the reported power modes, closes the dashboard, lets the foreground refresh interval expire and reopens it through the launcher intent. A separate test backgrounds and resumes the same activity three times. A passing test requires an automatic new import, the original focus deadline and a persisted job. It does not measure energy use or promise that Android will run a job during sleep.

## What the measurements cover

The optimized upgrade test records 15 seconds with Today visible and 15 seconds after the activity closes. It waits two seconds before each sample. Usage Access is on. The test keeps the app process alive and reports its CPU time and final PSS, including the instrumentation runner. These quiet intervals cannot measure daily battery drain.

A forced refresh imports Android’s activity events and requests the available network counters. Six consecutive forced refreshes are a stress test. They include the debug app, Compose work and the test runner in one process. A normal background job runs much less often. Memory below uses proportional set size (PSS), which assigns each process a proportional share of shared pages. Database sizes exclude temporary journal files and the operating system’s activity logs.

The signed build measurements use process CPU ticks from the Android emulator and PSS from Android’s memory report. The launcher sample measures a quiet interval between jobs. It cannot estimate energy use over a day. A physical phone with a SIM and normal charging, sleep and manufacturer power settings is needed to measure real battery impact or to compare traffic with carrier totals.

## Android 1.3.0

[The build](https://github.com/wrestle-R/HyprTrack/actions/runs/53130191507) and [five more Android versions](https://github.com/wrestle-R/HyprTrack/actions/runs/53130771710) ran the same APKs from [`6e1eeb184`](https://github.com/wrestle-R/HyprTrack/commit/6e1eeb18421dd7836522d3b969d1f1d5cf115f7f). All 79 JVM tests passed. Each of nine emulators ran 100 instrumentation tests, including the four-tab navigation, Settings, app labels, deletion and cancellation, widgets, reboot, Doze and the optimized upgrade. Android lint reported no errors and 92 warnings in each variant.

An earlier Android 14 emulator lost dialog focus before three Back actions. Both the release run and a [second Android 14 emulator](https://github.com/wrestle-R/HyprTrack/actions/runs/53132143234) passed all 100 checks, including cancellation and deletion. The repeat used the same five APKs.

[The Android tag build](https://github.com/wrestle-R/HyprTrack/actions/runs/53136665885) needed two retries. Gradle couldn’t resolve the Kotlin symbol processing plugin on the first runner. On the second attempt the Android 10 emulator’s display service stopped during an import test. A fresh emulator ran all 100 tests with the same APKs and passed the reboot and upgrade checks.

In a separate [Android check on the Linux tag](https://github.com/wrestle-R/HyprTrack/actions/runs/53134590846), Android 17 stopped the test process for low memory. That job also passed all 100 tests, reboot and upgrade on a fresh emulator with the original packages from its run.

### An in-place upgrade

I signed the optimized APK from [run 53130191507](https://github.com/wrestle-R/HyprTrack/actions/runs/53130191507). All 1,124 original entries matched the signed APK. The tag rebuilt the same commit. Only the three Go libraries differed between builds. Their compiler, flags and dependencies matched. The builds used different temporary paths. On ARM64 and x86-64 the differences were confined to the Go line table. On 32-bit ARM the table grew by eight bytes and the code moved by eight bytes. Use the [published checksum](https://gethyprtrack.vercel.app/androidsum) to verify the download.

I installed the signed APK over 1.2.0 on an Android 15 x86-64 emulator. The signing certificate matched and the installed APK had the published SHA-256. I skipped pairing and kept the existing Usage Access permission. Each row covers one quiet interval with no input.

| View | Elapsed | CPU time | One core | Starting PSS | Ending PSS |
| --- | ---: | ---: | ---: | ---: | ---: |
| Today visible | 66.13 s | 0.48 s | 0.726% | 39.5 MiB | 50.3 MiB |
| Launcher visible | 66.10 s | 0.03 s | 0.045% | 43.0 MiB | 40.4 MiB |

### Today with tracking on

These 15-second samples use the optimized test build, generated history and Usage Access. CPU includes the test driver. Closed means the activity closed while the process stayed alive.

| Android | App area | Today CPU | Today PSS | Closed CPU | Closed PSS |
| --- | ---: | ---: | ---: | ---: | ---: |
| 10 | 274 × 415 dp | 97 ms | 45.4 MiB | 0 ms | 44.8 MiB |
| 11 | 411 × 842 dp | 13 ms | 33.3 MiB | 0 ms | 32.5 MiB |
| 12 | 411 × 842 dp | 132 ms | 34.8 MiB | 19 ms | 35.9 MiB |
| 12L | 600 × 876 dp | 88 ms | 39.4 MiB | 1 ms | 37.8 MiB |
| 13 | 960 × 516 dp | 106 ms | 33.3 MiB | 2 ms | 30.8 MiB |
| 14 | 411 × 842 dp | 83 ms | 31.2 MiB | 0 ms | 31.4 MiB |
| 15 | 411 × 914 dp | 36 ms | 34.1 MiB | 1 ms | 28.5 MiB |
| 16 | 411 × 914 dp | 34 ms | 94.7 MiB | 1 ms | 26.1 MiB |
| 17 | 701 × 841 dp | 0 ms | 119.4 MiB | 1 ms | 32.0 MiB |

### One report across two devices

[The dashboard check](https://github.com/wrestle-R/HyprTrack/actions/runs/53130223764) paired from Settings and verified that 208 phone minutes and 23 desktop minutes with 18 minutes in common gave 213 minutes of combined time. It also exercised cancellation, the privacy screen, a 32-day report and removal of remote detail on disconnect. The test decoded a real invitation image at the scanner boundary.

| Route | Setup | Day median | Day p95 | Combined | Unchanged |
| --- | ---: | ---: | ---: | ---: | ---: |
| [Local network](https://github.com/wrestle-R/HyprTrack/actions/runs/53130223903) | 0.60 s | 2.62 ms | 5.40 ms | 25.86 ms | 12.32 ms |
| [Direct WebRTC](https://github.com/wrestle-R/HyprTrack/actions/runs/53130228542) | 5.45 s | 2.54 ms | 5.51 ms | 16.03 ms | 10.75 ms |
| [TURN relay](https://github.com/wrestle-R/HyprTrack/actions/runs/53130232419) | 12.67 s | 14.12 ms | 16.27 ms | 37.68 ms | 34.93 ms |
| [WebSocket relay](https://github.com/wrestle-R/HyprTrack/actions/runs/53130228316) | 16.81 s | 12.53 ms | 17.20 ms | 42.16 ms | 24.98 ms |

Each Android to Linux test used 21 warm requests after pairing. The daily JSON reply was 321 bytes. The last two columns show individual requests with a 532-byte reply and an 88-byte reply. Sizes exclude transport overhead. The local route stayed on the GitHub runner. Actual internet latency depends on the network and relay location.

[Embedded Tailscale](https://github.com/wrestle-R/HyprTrack/actions/runs/53130228695) restored a paired identity in an isolated Android test network. The first reconnect took 356 ms. Across 21 messages in each direction, requests from the phone took 0.27 ms at the median and 0.79 ms at p95. This uses a test authority inside the emulator.

A physical QR scan, real Tailscale login, manufacturer battery management, daily power use and carrier billing still need hardware or personal-account tests.

## Android 1.2.0

[The build](https://github.com/wrestle-R/HyprTrack/actions/runs/53108549892) and [five additional Android versions](https://github.com/wrestle-R/HyprTrack/actions/runs/53109243794) used the same APKs from [`84a2d6323`](https://github.com/wrestle-R/HyprTrack/commit/84a2d63232cc3b5c34f34f176c0c3b30fdc76eab). All 74 JVM tests passed. Each of nine emulators passed 96 instrumentation tests. These cover Android 10 through 17, including 12L, phone and tablet layouts, reboot, migration and an upgrade to the optimized build. The runners use generated history and a disposable signing key.

Android lint reported zero errors and 91 warnings per build. Of those, 42 suggest Kotlin extensions and 22 concern attributes that older Android versions ignore. Others cover dependency versions, targeting API 36, preference writes and Compose parameter order. The tracker writes its timer and retention preferences on an I/O dispatcher.

### The APK you install

The signed APK upgraded 1.1.0 in place on an Android 15 x86-64 emulator. Its SHA-256 matched the installed file. Both versions use the same signing certificate. Setup was still on the welcome screen. These samples measure the app process at rest before onboarding and after returning to the launcher.

| View | Elapsed | CPU time | One core | Starting PSS | Ending PSS |
| --- | ---: | ---: | ---: | ---: | ---: |
| Welcome visible | 65.11 s | 0.24 s | 0.37% | 31.9 MiB | 45.4 MiB |
| Launcher visible | 65.13 s | 0.15 s | 0.23% | 38.0 MiB | 38.1 MiB |

CPU is the app’s share of one core. PSS counts its share of memory, including shared pages. These short samples exclude the launcher, the Android system and the computer running the emulator. They do not measure a day of background jobs or battery drain. Physical battery life, manufacturer restrictions, SIM accounting, camera autofocus, hinge positions and Wi-Fi to cellular handoffs still need hardware tests.

### With tracking enabled

On each emulator the optimized test build displayed Today with generated history and Usage Access. The runner sampled the app process for 15 seconds with Today open and for 15 seconds after closing the activity. The test driver runs in the same process.

| Android | App area (dp) | Today CPU | Today PSS | Closed CPU | Closed PSS |
| --- | ---: | ---: | ---: | ---: | ---: |
| 10 | 274 × 415 dp | 18 ms | 42.8 MiB | 0 ms | 42.8 MiB |
| 11 | 411 × 842 dp | 10 ms | 32.6 MiB | 1 ms | 32.6 MiB |
| 12 | 411 × 842 dp | 13 ms | 40.1 MiB | 0 ms | 40.4 MiB |
| 12L | 600 × 876 dp | 1 ms | 43.3 MiB | 23 ms | 49.7 MiB |
| 13 | 960 × 516 dp | 11 ms | 65.8 MiB | 1 ms | 29.5 MiB |
| 14 | 411 × 842 dp | 9 ms | 64.7 MiB | 18 ms | 32.6 MiB |
| 15 | 411 × 914 dp | 36 ms | 33.8 MiB | 6 ms | 28.2 MiB |
| 16 | 411 × 914 dp | 9 ms | 99.4 MiB | 1 ms | 28.4 MiB |
| 17 | 701 × 841 dp | 7 ms | 111.2 MiB | 1 ms | 31.6 MiB |

### Two copies of the same widget

The [Android 14 launcher test](https://github.com/wrestle-R/HyprTrack/actions/runs/53109406449) checked two copies of Goal with different appearances. It changed the target, removed it, then made two more changes in quick succession. It ran three times on a clean setup and three times after the other widget tests.

All 48 checks matched the requested reading, theme and opacity. The median wait after each check began was 49 ms. The longest was 242 ms. The test checks the copies one after the other, so the second can already be ready. These times cover what the test host observed. They exclude the time a real launcher takes to draw a frame.

### Pairing and combined time

The [paired dashboard test](https://github.com/wrestle-R/HyprTrack/actions/runs/53108565643) used 208 minutes on the phone and 23 minutes on Linux, with 18 minutes on both. It verified a combined total of 213 minutes. It also checked skipping pairing, cancelling a request, pairing later from Settings, protected screen capture, the 32-day report and removal of the open remote detail after disconnect. It decoded a real invitation image at the scanner boundary. No personal activity or camera was involved.

| Android to Linux | Setup | Day median | Day p95 | First combined | Unchanged |
| --- | ---: | ---: | ---: | ---: | ---: |
| [Local network](https://github.com/wrestle-R/HyprTrack/actions/runs/53108568921) | 0.81 s | 1.58 ms | 2.07 ms | 17.31 ms | 5.94 ms |
| [TURN](https://github.com/wrestle-R/HyprTrack/actions/runs/53108583361) | 11.89 s | 6.94 ms | 13.26 ms | 27.86 ms | 32.95 ms |
| [Peer WebRTC](https://github.com/wrestle-R/HyprTrack/actions/runs/53108572326) | 4.92 s | 3.13 ms | 4.91 ms | 29.75 ms | 10.71 ms |
| [WebSocket](https://github.com/wrestle-R/HyprTrack/actions/runs/53108576029) | 17.18 s | 12.73 ms | 28.90 ms | 34.39 ms | 25.85 ms |

Each run measured setup separately, then took 21 readings of a 321-byte daily reply. The two combined columns each show a single request. Combined used 532 bytes of JSON initially and 88 bytes when unchanged. Those sizes exclude transport overhead. Local traffic stayed on the runner. The other tests required their named routes, so these timings describe the lab network.

[Embedded Tailscale](https://github.com/wrestle-R/HyprTrack/actions/runs/53108579586) ran two nodes in one emulator, with a private test authority and off-device traffic blocked. It restored the same identity three times and checked requests in both directions after each restart. The first reconnect took 144 ms. With 21 small messages each way, phone requests took 1.57 ms at the median and 3.01 ms at p95. This tests the embedded implementation. It does not measure a personal tailnet or browser sign-in.

### Slow connections and reconnects

The [Linux test](../ci/probe/network.sh) ran two embedded nodes in a private network with no internet route. It added the listed delay in each direction and timed 21 small requests per run.

| Simulated link | Median | p95 |
| --- | ---: | ---: |
| No added delay | 0.35 ms | 0.70 ms |
| 35 ms · 2 Mbit/s | 73.38 ms | 73.58 ms |
| 90 ms · 512 kbit/s | 191.36 ms | 191.88 ms |
| 35 ms · 2 Mbit/s · 2% loss | 73.51 ms | 73.81 ms |

In all four runs the restarted phone node rejoined with the original identity and read a fresh report. The test revoked its access and verified the next request failed. The sample report marker was absent from both saved settings files. These checks use a local test authority and generated histories.

### Larger desktop histories

The [scale tests](../../connect/reports/benchmark.md) measured Linux queries before network transfer, with two Go workers. Each database held generated usage and network history. The smallest covered 11 days, so its 30-day query has less data to read. A one-day JSON reply stayed at 1,167 bytes.

| Database target | Day median | Day p95 | 30-day median | 30-day p95 |
| --- | ---: | ---: | ---: | ---: |
| 10 MiB | 10.79 ms | 11.16 ms | 90.03 ms | 93.33 ms |
| 100 MiB | 10.54 ms | 11.09 ms | 253.61 ms | 260.63 ms |
| 500 MiB | 11.69 ms | 12.72 ms | 257.72 ms | 279.63 ms |
| 1 GiB | 11.57 ms | 12.78 ms | 264.12 ms | 279.27 ms |
| 5 GiB | 11.21 ms | 11.76 ms | 272.63 ms | 285.32 ms |

Each row uses 21 requests after the first read. One full year of Wrapped summaries took 1,402 ms with Keep everything and 199 ms after Smart storage compacted the same history. The computer prepared 12 pages in each test.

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

### Embedded Tailscale (older versions)

Android 1.4.0 uses the [system VPN through Local network](connect.md#away-from-home). The figures below measure the retired embedded client. For current dashboard transfers, see [encrypted report sizes](connect.md#how-much-data-does-sharing-use).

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
