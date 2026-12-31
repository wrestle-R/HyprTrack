# Running and measuring HyprTrack on Android

## Build and test

[Android on GitHub Actions](../../.github/workflows/android.yml) runs from this repository when Android files change. Select **Android → Run workflow** for a manual build. The runner installs Android SDK 36 and uses Java 17 and the checked-in Gradle wrapper. It runs unit tests, builds the app and instrumentation packages, shrinks the release build and runs debug and release lint. The manifest check requires the permissions for Usage Access and optional Connect. Broad package visibility, an Accessibility service and a VPN service fail the check.

The packages artifact contains the debug build, its instrumentation package and an **unsigned** optimized APK. The debug package is only for disposable test devices. It shares the release application ID but uses a different certificate. Install updates with the same signing key to keep local history. The signing key is never included in the repository or the app.

The emulator suite changes permissions, seeds and clears test history, writes and checks temporary PNGs, starts a timer and reboots the virtual device. Use only on a fresh disposable runner. The boot test checks the clock’s boot count, confirms Usage Access survived, and looks for both the completion alarm and the persisted background job before reopening HyprTrack. Android can deliver the boot broadcast after the system reports that startup finished.

## What the measurements cover

A forced refresh imports Android’s activity events and requests the available network counters. Six consecutive forced refreshes are a stress test. They include the debug app, Compose work and the test runner in one process. A normal background job runs much less often. Memory below uses proportional set size (PSS), which assigns each process a proportional share of shared pages. Database sizes exclude temporary journal files and the operating system’s activity logs.

The signed build measurements use process CPU ticks from the Android emulator and PSS from Android’s memory report. The launcher sample measures a quiet interval between jobs. It cannot estimate energy use over a day. A physical phone with a SIM and normal charging, sleep and manufacturer power settings is needed to measure real battery impact or to compare traffic with carrier totals.

## Android 1.1.0 test builds

The Android 1.1.0 test builds use synthetic activity and have no public release. See the [Android workflow](../../.github/workflows/android.yml) for current results.

On an Android 15 x86_64 emulator the first signed candidate upgraded 1.0 in place, with an identical certificate and a matching installed APK checksum. At the welcome screen the process used 0.10 seconds of CPU over 60.08 seconds, ending at 34.9 MiB PSS. In the background it used 0.09 seconds over 60.12 seconds, ending at 34.2 MiB. Those samples do not measure battery drain or a day of tracking.

### Android to Linux

The [manual test](../../.github/workflows/android-probe.yml) uses a fresh Android 16 emulator and a Linux companion with its LAN listener disabled. It decodes a synthetic desktop QR image, checks the phone identity, reads reports both ways and verifies revocation. The Linux peer can restrict its ICE candidates to force the encrypted Worker relay. Android runs its ordinary transport in both cases.

The following two runs used commit [ed9d04f](https://github.com/wrestle-R/HyprTrack/commit/ed9d04f64e2c287a7c7e6e383dfd77b2c212c150). Both read the phone report on Linux, retrieved desktop sessions on Android and confirmed revocation.

| Route | Setup including approval | Median | p95 | Android CPU for 21 requests |
| --- | ---: | ---: | ---: | ---: |
| [TURN WebRTC](https://github.com/wrestle-R/HyprTrack/actions/runs/52995135429) | 12.14 s | 16.80 ms | 19.81 ms | 44 ms |
| [Encrypted Worker fallback](https://github.com/wrestle-R/HyprTrack/actions/runs/52995139677) | 17.69 s | 99.76 ms | 104.67 ms | 51 ms |

Each test made 21 warm requests for a 304-byte day report. Both peers ran on the same GitHub runner and used the public relay infrastructure. Setup excludes camera scanning and time spent waiting for a person to approve pairing. A mobile carrier, different physical devices or a different relay location can change the result.

### Embedded Tailscale

On Linux, run `sh ci/probe/network.sh` from the Android directory. Each case creates a private network namespace without an internet route. It uses embedded tsnet with an isolated test authority and a tiny synthetic request. The suite confirms pairing, restart with the same identity and revocation. In 21 requests per condition, median / p95 was 73.11 / 73.40 ms with 35 ms delay each way and 2 Mbit/s, 191.04 / 191.24 ms with 90 ms and 512 kbit/s, and 73.00 / 73.32 ms under 35 ms delay and a 2% loss model. These samples test reconnection logic and transport, not a real Tailscale account or mobile carrier.

### Database size

The [desktop benchmark](../../connect/reports/benchmark.md) used synthetic databases from 10 MiB to 5 GiB. The single-day dashboard response stayed at 1,150 bytes. On 5 GiB the median query took 13.52 ms and p95 took 18.07 ms. The 100 MiB repeat missed the 50 ms target at p95. The benchmark includes both runs and the slower monthly queries.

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
