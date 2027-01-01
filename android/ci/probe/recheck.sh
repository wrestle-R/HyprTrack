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
        # Give Android time to finish a native crash report.
        sleep 4
        adb logcat -b crash -b main -d -s AndroidRuntime:E HTUpgrade:E libc:F DEBUG:F \
            | tail -180 > evidence/runtime-errors.txt || true
    fi
    exit "$result"
}
trap on_exit EXIT
find packages -type f -name '*.apk' -print0 | sort -z | xargs -0r sha256sum | tee evidence/build.txt
test -s evidence/build.txt
if [[ "${TRACE_EDITS:-false}" == true ]]; then
    # A targeted diagnostic job, separate from the full replay. Keep the
    # failed path visible even if am instrument never forwards a result.
    [[ $(adb shell getprop ro.build.version.sdk | tr -d '\r') == "$EXPECTED_API" ]]
    [[ $EXPECTED_API =~ ^(30|31|32|37)$ ]]
    [[ $(adb shell getprop ro.kernel.qemu | tr -d '\r') == 1 || $(adb shell getprop ro.boot.qemu | tr -d '\r') == 1 ]]
    if [[ $EXPECTED_API == 37 ]]; then
        [[ $(adb shell getconf PAGE_SIZE | tr -d '\r') == 16384 ]]
    fi
    adb install packages/debug/app-debug.apk
    adb install packages/androidTest/debug/app-debug-androidTest.apk
    failed=0
    for target in JourneysTest#firstVisitAndFocus JourneysTest#importedReportAndLimits WidgetHostTest; do
        logfile=evidence/$target.log
        echo "Checking $target"
        if ! timeout -k 10 180 adb shell am instrument -w -e disposable true -e class "app.hyprtrack.$target" \
            app.hyprtrack.test/androidx.test.runner.AndroidJUnitRunner | tr -d '\r' | tee "$logfile" ||
            ! grep -Fxq 'OK (1 test)' "$logfile"; then
            failed=1
            # A stopped process cannot report its own failure. Keep only this
            # app’s lifecycle events from the disposable test environment.
            adb logcat -b events -d -s am_crash am_anr am_kill am_proc_died am_activity_launch_time \
                | grep -F app.hyprtrack | tail -40 | tee "evidence/$target-process.txt" || true
            adb shell pidof app.hyprtrack || true
        fi
        # Only diagnostic events from this disposable, synthetic session.
        adb logcat -d -s HTJourney:I HTWidgetHost:I TestRunner:I AppWidgetHostView:W GlanceAppWidget:W \
            | tail -200 | tee "evidence/$target-trace.txt"
    done
    exit "$failed"
fi
# Match the primary workflow. The test runner bounds each class, reboot,
# broadcast delivery and upgrade separately. A second, shorter suite-wide
# deadline could kill the final 30s of sampling after a successful reboot.
bash -x ci/emulator-tests.sh
