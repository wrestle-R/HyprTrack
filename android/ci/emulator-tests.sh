#!/usr/bin/env bash
set -euo pipefail
adb install packages/debug/app-debug.apk
adb install packages/androidTest/debug/app-debug-androidTest.apk
mkdir -p evidence
run_test() {
    local target="$1"
    adb shell am instrument -w -e disposable true -e class "app.hyprtrack.$target" app.hyprtrack.test/androidx.test.runner.AndroidJUnitRunner |tee "evidence/$target.log"
    grep -Eq '^OK \([1-9][0-9]* tests?\)' "evidence/$target.log"
}
run_test HistoryTest
for name in firstVisitAndFocus importedReportAndLimits sampleSnapshotsAndWidgetLayouts limitsOnlyRemindOnce focusCompletionInBackground measureRefreshesAndPrepareReboot;do
    run_test "JourneysTest#$name"
done
adb logcat -d -s HTMetrics:I |tee evidence/usage.txt
grep -q 'refresh_count=6' evidence/usage.txt
adb shell dumpsys jobscheduler app.hyprtrack >evidence/jobs.txt
# A shell grant can still be pending in AppOps when the emulator restarts.
# Flush the test fixture once, only before reboot. Never regrant on return.
adb shell cmd appops get app.hyprtrack GET_USAGE_STATS | tee evidence/before-boot.txt
grep -i 'allow' evidence/before-boot.txt
adb shell cmd appops write-settings
# Restart the disposable virtual machine without uninstalling or clearing storage.
adb reboot
timeout 150 adb wait-for-device
for i in {1..90}; do
    if adb shell getprop sys.boot_completed | grep -q 1; then break; fi
    sleep 2
done
adb shell getprop sys.boot_completed |grep -q 1
sleep 12
adb shell cmd appops get app.hyprtrack GET_USAGE_STATS | tee evidence/after-boot.txt
grep -i 'allow' evidence/after-boot.txt
adb shell dumpsys alarm |grep 'app.hyprtrack' |tee evidence/reboot-alarms.txt
adb shell dumpsys jobscheduler app.hyprtrack >evidence/reboot-jobs.txt
run_test 'JourneysTest#afterReboot'
