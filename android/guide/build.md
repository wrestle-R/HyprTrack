# Android builds and updates

HyprTrack for Android 1.2.0 uses version code 3 and package ID `app.hyprtrack`. One APK covers ARM64, ARMv7 and x86-64 on Android 10 or newer. The app targets API 36. The [Android app](../), [desktop 2.5.0](../../README.md) and [optional Connect 2.5.0 companion](../../connect/OPERATIONS.md) share this repository. Each has its own release files.

## Check the download

Download the [APK](https://gethyprtrack.vercel.app/android) and its [SHA-256 checksum](https://gethyprtrack.vercel.app/androidsum) from the same release. For [android-v1.2.0](https://github.com/wrestle-R/HyprTrack/releases/tag/android-v1.2.0), put both files in one folder and run this there on Linux.

```sh
sha256sum -c HyprTrack-1.2.0.apk.sha256
```

Look for `HyprTrack-1.2.0.apk: OK`. On a Mac use `shasum -a 256 HyprTrack-1.2.0.apk` or on Windows use `Get-FileHash .\HyprTrack-1.2.0.apk -Algorithm SHA256` in PowerShell. Compare the full digest with the one in the checksum file. Stop if they differ.

Open the APK and follow the [Android setup guide](https://gethyprtrack.vercel.app/docs/android). If Android asks to install from this source, you can turn that permission off again after setup.

## Update in place

Check **Settings → About and updates** for the installed version and build number. Before updating, use **Settings → Data export and import → Export history** and keep the readable JSON somewhere private.

Open the new APK over the existing installation. Version 1.2.0 has a higher code than 1.0.0 and 1.1.0. Android checks the signing identity when you upgrade. If installation fails, check the version and signer before retrying. **Uninstalling deletes the app's local data.** After the update, check your earlier days and **Settings → Permissions**.

## Build in Actions

Use the [Android workflow](../../.github/workflows/android.yml) on your fork. It builds the native library on a cache miss, runs Kotlin tests, builds the debug and optimized APKs, checks lint and permissions and exercises disposable emulators. [Android Connect](../../.github/workflows/android-native.yml) tests the adapters and Worker. [Desktop Connect](../../.github/workflows/connect.yml) builds the optional companion.

Set the public repository variable `HYPRTRACK_SIGNAL_URL` to your approved HTTPS Worker origin for Direct internet. Use the same value for both builds. Leave it empty for local connections and embedded Tailscale only. The native build and Gradle both read this variable. Keep provider credentials out of both clients. See [how the connection works](connect.md#away-from-home).

The runner uses Java 17, Python 3, the [pinned Go version](../connect/go.mod) and the checked-in Gradle wrapper. The native build reads the linked modules for all three architectures and bundles their licenses in `assets/connect-LICENSE.txt`. The Android workflow checks that the same file reaches the optimized APK.

Run these commands from `android/` to build both the native library and the app.

```sh
sdkmanager 'platforms;android-36' 'build-tools;36.0.0' 'ndk;28.2.13676358'
ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358" ci/native.sh
./gradlew testDebugUnitTest assembleDebug assembleDebugAndroidTest
./gradlew assembleRelease lintDebug lintRelease
```

Use disposable emulators for the [instrumentation checks](verification.md#build-and-test). The tests write and erase history, change permissions, exercise notifications and reboot the device. The separate [walkthrough](../../.github/workflows/android-walkthrough.yml) uses `app.hyprtrack.walkthrough` with sample records and no Usage Access or internet permission. Keep it out of distribution packages.

## Sign a verified candidate

Check the exact commit and its required jobs. Verify the downloaded `packages` ZIP against its Actions artifact digest. Extract it outside the checkout. Use `release/app-release-unsigned.apk`. The `ci-only/` copy uses a temporary debug certificate for upgrade tests.

From `android/` at that revision, set `ANDROID_HOME` to the SDK location. Pass paths to the unsigned APK, private keystore and password file. Replace `alias` with the signing alias.

```sh
ci/sign.sh /path/to/release/app-release-unsigned.apk /path/to/keystore alias /path/to/password-file
cd artifacts
sha256sum -c HyprTrack-1.2.0.apk.sha256
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --verbose --print-certs HyprTrack-1.2.0.apk
```

The [signing script](../ci/sign.sh) checks the package, version, build number, debug flag and alignment. It signs locally, verifies the signature and writes a checksum. Keep the original keystore backed up privately. Compare the signing certificate with a trusted prior APK, then test the exact signed file for an in-place upgrade and permission recovery.

The Android release under `android-v1.2.0` takes only `HyprTrack-1.2.0.apk` and `HyprTrack-1.2.0.apk.sha256`. Keep Connect archives under `connect-v2.5.0` and leave the Linux desktop updater's latest release unchanged. Signing does not publish either release.
