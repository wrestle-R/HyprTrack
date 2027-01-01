#!/usr/bin/env bash
set -euo pipefail
# Older system images identify the emulator with ro.kernel.qemu. Check
# before installing anything or changing any of the disposable device's state.
if [[ "${GITHUB_ACTIONS:-}" != true || "$(adb get-serialno)" != emulator-* ]]; then
    echo "The Android suite requires a disposable Actions emulator" >&2
    exit 1
fi
if [[ "$(adb shell getprop ro.boot.qemu | tr -d '\r')" != 1 &&
      "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" != 1 ]]; then
    echo "Android did not identify itself as an emulator" >&2
    exit 1
fi
mkdir -p evidence
api=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
pages=$(adb shell getconf PAGE_SIZE | tr -d '\r')
echo "api=$api page_bytes=$pages" | tee evidence/runtime.txt
[[ "$api" == "${EXPECTED_API:?Missing expected Android API}" ]]
if [[ "$api" == 37 ]]; then
    [[ "$pages" == 16384 ]] || { echo "Expected a 16 KB system image" >&2; exit 1; }
fi
adb install packages/debug/app-debug.apk
adb install packages/androidTest/debug/app-debug-androidTest.apk

# Android can report success before it finishes stopping the instrumented
# process. The next method needs its own process. Never replay a failed test.
await_test_exit() {
    timeout -k 2 10 adb shell '
        command -v pidof >/dev/null || exit 1
        previous=$(pidof app.hyprtrack)
        [ -n "$previous" ] || exit 0
        n=0
        while [ "$n" -lt 50 ]; do
            sleep 0.1
            [ "$(pidof app.hyprtrack)" = "$previous" ] || exit 0
            n=$((n+1))
        done
        exit 1'
}

test_diagnostics() {
    local target="$1"
    timeout -k 2 10 adb logcat -b crash -b main -d -s AndroidRuntime:E libc:F DEBUG:F HTJourney:I HTWidgetHost:I \
        AppWidgetHostView:W GlanceAppWidget:W | tail -180 > "evidence/$target-error.log" || true
    if [[ "$target" == WidgetHostTest ]]; then
        # Glance can log a stack per removed placement. Capture the affected
        # host's state separately so those stacks cannot hide the first fault.
        timeout -k 2 10 adb logcat -b main -d -s HTWidgetHost:I GlanceAppWidget:W |
            grep -E 'HTWidgetHost|No app widget info for|Launcher update interrupted' |
            tail -160 >evidence/widget-host-state.log || true
    fi
    # Keep exception types, process events and OS exit reasons only. A crash
    # before JUnit starts can leave the instrumentation output empty.
    {
        timeout -k 2 10 adb logcat -d -v raw -s TestRunner:E ComposeInternal:E \
            | grep -Eo '([a-zA-Z0-9_$]+\.)+[a-zA-Z0-9_$]+(Exception|Error)' | tail -12 || true
        timeout -k 2 10 adb logcat -d -b events -s am_crash am_kill am_anr am_proc_died am_proc_start \
            | grep -F 'app.hyprtrack,' | grep -Eo 'am_(crash|kill|anr|proc_died|proc_start)[[:space:]]*: \[[0-9]+,[0-9]+' \
            | tail -12 || true
        if [[ "$api" -ge 30 ]]; then
            timeout -k 2 10 adb shell dumpsys activity exit-info app.hyprtrack \
                | grep -Eo '(pid|status|reason|subreason)=[0-9]+( \([ A-Z_0-9-]+\))?' | head -24 || true
        fi
    } > "evidence/$target-process.txt"
}

run_test() {
    local target="$1" limit=180
    # This suite binds five placements across three providers and opens
    # the real editor three times. Each UI expectation has its own deadline.
    if [[ "$target" == WidgetHostTest ]]; then limit=300; fi
    echo "Running $target"
    # am instrument can exit 0 when the test process dies. Preserve crash
    # diagnostics before another test clears them or the runner exits.
    if ! timeout -k 10 "$limit" adb shell am instrument -w -e disposable true -e class "app.hyprtrack.$target" \
        app.hyprtrack.test/androidx.test.runner.AndroidJUnitRunner | tr -d '\r' | tee "evidence/$target.log" ||
        ! grep -Eq '^OK \([1-9][0-9]* tests?\)$' "evidence/$target.log"; then
        test_diagnostics "$target"
        echo "Instrumentation did not pass for $target" >&2
        return 1
    fi
    if ! await_test_exit; then
        test_diagnostics "$target"
        echo "Test process did not exit cleanly after $target" >&2
        return 1
    fi
}
run_test HistoryTest
run_test LedgerV2Test
failed=0
run_test WrappedPosterTest || failed=1
run_test WrappedPreviewTest || failed=1
mkdir -p evidence/story
adb exec-out run-as app.hyprtrack tar -cf - files/story |
    tar -xf - -C evidence/story --strip-components=2 || failed=1
test "$(wc -l < evidence/story/calendar.csv)" -eq 25 || failed=1
for name in 365-landscape 365-portrait phone desktop-time combined hidden-landscape preparing retry; do
    test -s "evidence/story/$name.png" || failed=1
done
run_test ConnectTest || failed=1
run_test DesktopTimelineTest || failed=1
run_test WidgetArtTest || failed=1
run_test WidgetSpeechTest || failed=1
run_test WidgetRenderTest || failed=1
mkdir -p evidence/widgets
adb exec-out run-as app.hyprtrack tar -cf - files/widget-evidence |
    tar -xf - -C evidence/widgets --strip-components=2 || failed=1
for kind in screen goal apps week pickups network focus; do
    test -s "evidence/widgets/picker-$kind.png" || failed=1
    test -s "evidence/widgets/picker-$kind-day.png" || failed=1
done
grep -q '^kind=mixed ' evidence/widgets/measurements.txt || failed=1
run_test WidgetHostTest || failed=1
# Capture the two widget checks before later journeys rotate the log buffer.
adb logcat -d -v raw -s HTMetrics:I | tr -d '\r' |
    grep -Ex 'widget_restore_cycles=3|widget_republished=2|widget_provider_reset=2 hidden=1' |
    tee evidence/widget-host.txt || failed=1
grep -Fxq 'widget_restore_cycles=3' evidence/widget-host.txt || failed=1
grep -Fxq 'widget_republished=2' evidence/widget-host.txt || failed=1
if [[ "$api" == 32 ]]; then
    grep -Fxq 'widget_provider_reset=2 hidden=1' evidence/widget-host.txt || failed=1
fi
run_test DeviceTabsTest || failed=1
mkdir -p evidence/navigation
adb exec-out run-as app.hyprtrack tar -cf - files/navigation |
    tar -xf - -C evidence/navigation --strip-components=2 || failed=1
for layout in bar rail; do
    for size in 1x 2x; do
        test -s "evidence/navigation/$layout-$size.png" || failed=1
    done
    if cmp -s "evidence/navigation/$layout-1x.png" "evidence/navigation/$layout-2x.png"; then
        echo "The $layout did not respond to double text size" >&2
        failed=1
    fi
done
run_test CombinedDataflowTest || failed=1
run_test ReportInteractionTest || failed=1
run_test SettingsUiTest || failed=1
run_test SettingsIndexUiTest || failed=1
run_test CombinedDashboardTest || failed=1
mkdir -p evidence/combined
adb exec-out run-as app.hyprtrack tar -cf - files/combined |
    tar -xf - -C evidence/combined --strip-components=2 || failed=1
for title in overview hour details unavailable; do
    test -s "evidence/combined/$title.png" || failed=1
    test -s "evidence/combined/$title-dark.png" || failed=1
done
for name in firstVisitAndFocus importedReportAndLimits settingsAndRetention sampleSnapshotsAndWidgetLayouts limitsOnlyRemindOnce focusCompletionInBackground wrappedStoryAndReplay syntheticScreenshots;do
    run_test "JourneysTest#$name" || failed=1
done
mkdir -p evidence/screens
adb exec-out run-as app.hyprtrack tar -cf - files/evidence | tar -xf - -C evidence/screens --strip-components=2 || failed=1
# The accessibility tree can advance while the scroll layer still displays
# the previous page. Reject missing pages and pixel-identical screenshots.
for page in 01-welcome 02-permissions 03-skip-pairing 04-setup-options 05-tracking-off \
    06-today 06-today-dark 07-week 08-insights 09-dataflow 10-activity 10b-timeline 11-app-details \
    12-settings 12-settings-dark 13-connected-devices 13-connected-devices-dark \
    14-appearance 14b-widgets 15-retention 15b-privacy \
    15c-export-import 16-wellbeing 17-app-limits 18-focus 19-wrapped 20-wrapped-time \
    21-wrapped-summary 22-wrapped-landscape; do
    if [[ ! -s evidence/screens/$page.png ]]; then
        echo "Missing screenshot for $page" >&2
        failed=1
    fi
done
sha256sum evidence/screens/*.png | awk '
    seen[$1] { print "Identical screenshots:", seen[$1], $2; problem=1 }
    { seen[$1]=$2 }
    END { exit problem }
' || failed=1
run_test LiveReportTest || failed=1
run_test 'JourneysTest#recoverFromBatterySaverAndDoze'
run_test "JourneysTest#measureRefreshesAndPrepareReboot"
adb logcat -d -s HTMetrics:I |tee evidence/usage.txt
grep -q 'refresh_count=6' evidence/usage.txt
adb shell dumpsys jobscheduler app.hyprtrack >evidence/jobs.txt
# A shell grant can still be pending in AppOps when the emulator restarts.
# Flush the test fixture once, only before reboot. Never regrant on return.
adb shell cmd appops get app.hyprtrack GET_USAGE_STATS | tee evidence/before-boot.txt
grep -i 'allow' evidence/before-boot.txt
adb shell cmd appops write-settings
# A transport can remain open across reboot, or vanish before acknowledging
# it. Issue one restart, then require a completed boot with a higher count.
boot_count() {
    timeout -k 2 10 adb shell settings get global boot_count | tr -d '\r'
}
before=$(boot_count)
[[ "$before" =~ ^[0-9]+$ ]]
echo "Restarting the test emulator from boot $before"
timeout -k 3 30 adb reboot || echo "Reboot was not acknowledged. Checking the boot counter."
deadline=$((SECONDS + 240))
while :; do
    if timeout -k 2 10 adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' | grep -Fxq 1 &&
        after=$(boot_count 2>/dev/null) && [[ "$after" =~ ^[0-9]+$ ]] && (( after > before )); then
        echo "before=$before after=$after" | tee evidence/boot-count.txt
        break
    fi
    if (( SECONDS >= deadline )); then
        echo "No completed boot after $before within four minutes" >&2
        timeout -k 2 10 adb devices -l || true
        exit 1
    fi
    sleep 2
done
timeout -k 3 20 adb shell cmd appops get app.hyprtrack GET_USAGE_STATS | tee evidence/after-boot.txt
grep -i 'allow' evidence/after-boot.txt
# sys.boot_completed reports the OS startup, not delivery to each app.
# On API 29 two 60s SystemUI broadcast timeouts can precede our receiver.
# Allow delivery before checking both registrations. Never open the app,
# grant permissions or send another broadcast to help it pass.
delivery_start=$SECONDS
while :; do
    timeout -k 3 20 adb shell dumpsys alarm | grep -F 'app.hyprtrack' >evidence/reboot-alarms.txt || true
    timeout -k 3 20 adb shell dumpsys jobscheduler app.hyprtrack >evidence/reboot-jobs.txt
    if grep -Fq 'app.hyprtrack.COMPLETE' evidence/reboot-alarms.txt && grep -q 'app.hyprtrack/.RefreshJob' evidence/reboot-jobs.txt; then
        echo "Found restored alarm and job after $((SECONDS - delivery_start)) seconds"
        break
    fi
    if (( SECONDS - delivery_start >= 240 )); then
        echo "Alarm or job still missing four minutes after OS startup" >&2
        break
    fi
    sleep 2
done
cat evidence/reboot-alarms.txt
grep -F 'app.hyprtrack' evidence/reboot-jobs.txt | head -10 || true
adb shell dumpsys package app.hyprtrack | grep -E 'User 0:|BOOT_COMPLETED|FinishReceiver' || true
adb logcat -d -b system |grep -E 'app.hyprtrack|BOOT_COMPLETED' |tail -25 || true
grep -Fq 'app.hyprtrack.COMPLETE' evidence/reboot-alarms.txt
grep -q 'app.hyprtrack/.RefreshJob' evidence/reboot-jobs.txt
run_test 'JourneysTest#afterReboot'
# Keep the reboot fixture and app permissions. Diagnostic replays of older
# builds predate the CI-only optimized APK and run their original debug suite.
if [[ "${GITHUB_WORKFLOW:-}" = "Android" || -f packages/ci-only/upgrade-test.apk ]]; then
    adb install -r packages/ci-only/upgrade-test.apk
    # The debug AndroidX runner expects Kotlin symbols that R8 can remove.
    # Use a framework-only driver with no shared runtime dependencies.
    adb install packages/ci-only/upgrade-driver.apk
    runner=app.hyprtrack.upgrade/app.hyprtrack.upgrade.OptimizedUpgrade
    adb shell pm list instrumentation app.hyprtrack | grep -F "app.hyprtrack.upgrade/" | grep -F ".OptimizedUpgrade"
    if ! timeout -k 10 100 adb shell am instrument -w -e disposable true "$runner" \
        | tr -d '\r' | tee evidence/OptimizedUpgrade.log ||
        ! grep -Fxq 'INSTRUMENTATION_RESULT: upgrade=passed' evidence/OptimizedUpgrade.log ||
        ! grep -Fxq 'INSTRUMENTATION_CODE: -1' evidence/OptimizedUpgrade.log; then
        adb logcat -d -s HTUpgrade:E AndroidRuntime:E | tail -100 > evidence/OptimizedUpgrade-error.log
        exit 1
    fi
    adb logcat -d -s HTMetrics:I | grep 'optimized=' | tee evidence/optimized.txt
    grep -Fq 'optimized=dashboard' evidence/optimized.txt
    grep -Fq 'optimized=closed' evidence/optimized.txt
fi
exit "$failed"
