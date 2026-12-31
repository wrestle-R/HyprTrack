# Build and distribution

HyprTrack targets Android 10 (API 29) and later. A single package covers arm64-v8a, armeabi-v7a and x86_64. The package ID is `app.hyprtrack`. Version 1.1.0 has version code 2 so a signed installation of the original Android 1.0 can upgrade with the original certificate. Desktop version numbers are independent. Run the commands below in `android/` inside the HyprTrack checkout.

## Build in Actions

Use [Android](../../.github/workflows/android.yml) on your fork. It builds the native library when necessary, then runs Kotlin tests, packages the app, checks lint and permissions and exercises disposable Android emulators. [Connect](../../.github/workflows/android-native.yml) separately tests the adapters and Worker. The optional [walkthrough](../../.github/workflows/android-walkthrough.yml) uses a different package ID, test records and no Usage Access or internet permission. Never distribute that fixture as the app.

Set the public repository **variable** `HYPRTRACK_SIGNAL_URL` to your authorized HTTPS Worker origin to enable Direct internet. Set it identically for the companion build. Leave it empty for a build with only LAN and embedded Tailscale. No Cloudflare API token belongs in a client, source tree or build variable. The official builds use the origin documented in [Connect](connect.md).

The source build uses Java 17, SDK 36 with build tools 36.0.0, NDK 28.2.13676358, the Go version from [connect/go.mod](../connect/go.mod) and the Gradle wrapper. The runner executes the equivalent of

```sh
sdkmanager 'platforms;android-36' 'build-tools;36.0.0' 'ndk;28.2.13676358'
ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358" ci/native.sh
./gradlew testDebugUnitTest assembleDebug assembleDebugAndroidTest
./gradlew assembleRelease lintDebug lintRelease
```

Only run the instrumentation workflow on a disposable emulator. It seeds and erases records, changes permissions, exercises notifications and reboots the device. No personal history or signing credentials belong on a runner.

## Sign a verified candidate

Check the exact commit and all jobs first. Verify the downloaded `packages` ZIP against its Actions artifact digest. In a checkout of the same source revision, extract it outside the source tree and use the optimized unsigned APK. Set `ANDROID_HOME` to the SDK. Pass paths to the signing key and a private password file.

```sh
ci/sign.sh /path/to/release/app-release-unsigned.apk /path/to/keystore alias /path/to/password-file
cd artifacts
sha256sum -c HyprTrack-1.1.0.apk.sha256
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --verbose --print-certs HyprTrack-1.1.0.apk
```

The script checks the package, version, non-debuggable flag and alignment, signs locally, checks the signature, and writes a checksum. It never uploads the key or publishes a release. Keep the keystore backed up privately. Verify the signer against an independently trusted prior APK before upgrading. Android will reject updates with a different certificate. Do not uninstall to get around that check.

## Distribution checklist

Test the signed candidate on a device, including upgrade and permission recovery. Keep the final APK and its SHA-256 together. After separate publication approval, attach those exact files to a dedicated Android release in this repository with an `android-v` tag and point the website at that release. Do not change the desktop release or invent a new version for a failed build.
