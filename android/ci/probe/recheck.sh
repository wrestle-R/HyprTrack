#!/usr/bin/env bash
# Run the same test classes on the exact debug binaries. Preserve evidence
# from earlier tests even if a later instrumentation process stops responding.
set -euo pipefail
[[ "$GITHUB_ACTIONS" == true && "$GITHUB_EVENT_NAME" == workflow_dispatch ]]
[[ "$(adb get-serialno)" == emulator-* ]]
mkdir -p evidence
# am instrument may exit successfully after a process crash. Save just
# runtime errors from the clean emulator before the runner tears it down.
on_exit() {
    local result=$?
    if (( result != 0 )); then
        sleep 5
        adb logcat -b crash -b main -d -s AndroidRuntime:E HTUpgrade:E libc:F DEBUG:F \
            | tail -180 > evidence/runtime-errors.txt || true
    fi
    exit "$result"
}
trap on_exit EXIT
# Compare the built-in 3-button navigation mode on the disposable API
# 37 image. Keep both the launcher and System UI enabled during tests.
if [[ "${TEST_DISPLAY:-}" == phone ]]; then
    [[ "$EXPECTED_API" == 37 && "$(adb shell getprop ro.boot.qemu | tr -d '\r')" == 1 ]]
    adb shell cmd overlay list | grep navbar || true
    adb shell cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.threebutton
    for i in {1..20}; do
        if [[ "$(adb shell settings get secure navigation_mode | tr -d '\r')" == 0 ]]; then break; fi
        sleep 1
    done
    adb shell cmd overlay list | grep -F '[x] com.android.internal.systemui.navbar.threebutton'
    [[ "$(adb shell settings get secure navigation_mode | tr -d '\r')" == 0 ]]
fi
if [[ "$EXPECTED_API" == 37 ]]; then
    # Finish any display reconfiguration before installing the first APK.
    adb shell wm size
    adb shell wm density
    adb shell settings get secure navigation_mode
    sleep 10
    adb shell getprop sys.boot_completed | grep -q 1
    adb shell pidof surfaceflinger
fi
sha256sum packages/debug/*.apk packages/androidTest/debug/*.apk | tee evidence/build.txt
timeout -k 10 780 bash -x ci/emulator-tests.sh
