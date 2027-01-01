#!/usr/bin/env bash
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${GITHUB_EVENT_NAME:-} == workflow_dispatch ]]
cd "${RUNNER_TEMP:?}/hyprtrack-meshprobe/app/build/outputs/apk"
[[ "$(adb shell getprop ro.boot.qemu | tr -d '\r')" == 1 ]]
if adb shell pm path app.hyprtrack | grep -q '^package:'; then exit 1; fi
adb install debug/app-debug.apk
adb install androidTest/debug/app-debug-androidTest.apk

# adbd can drop the acknowledgement during a restart. Issue each change
# once, then check the effective shell UID on a fresh connection.
switch_adbd() {
    local action=$1 expected=$2 attempt
    timeout -k 2 15 adb "$action" >/dev/null ||
        echo "adb $action did not acknowledge the restart. Checking shell UID." >&2
    for ((attempt=0; attempt<15; attempt++)); do
        if timeout -k 1 3 adb shell id -u 2>/dev/null | tr -d '\r' | grep -Fxq "$expected"; then
            return 0
        fi
        sleep 1
    done
    echo "adb $action did not reach shell UID $expected" >&2
    return 1
}

# Keep Android's routes for real interface discovery, but drop off-device
# packets. Only the firewall setup needs a userdebug image. Run the test
# as the app, with an unprivileged adb shell.
firewall() {
    local rc=0
    switch_adbd root 0 || return 1
    adb shell "iptables -w $1 OUTPUT ! -o lo -j DROP && ip6tables -w $1 OUTPUT ! -o lo -j DROP" || rc=$?
    switch_adbd unroot 2000 || return 1
    return "$rc"
}
trap 'firewall -D' EXIT
firewall -I
[[ "$(adb shell id -u | tr -d '\r')" == 2000 ]]

# Never echo raw instrumentation errors or logcat. A failed test leaves
# just the name of its last step in the app's private directory.
if ! timeout -k 10 210 adb shell am instrument -w -e disposable true -e class app.hyprtrack.MeshProbe \
    app.hyprtrack.test/androidx.test.runner.AndroidJUnitRunner 2>&1 | tr -d '\r' | grep -Ex 'OK \(1 test\)'; then
    adb exec-out run-as app.hyprtrack cat files/meshprobe | grep -Ex 'stage=(start|desktop|phone|invite|pair|traffic|restore-[0-2]-(close|storage|open|identity|online|reauth|nodes|forward|reverse)|revoke)' || true
    exit 1
fi
adb exec-out run-as app.hyprtrack cat files/meshprobe | grep -Ex \
    'setup_ms=[0-9]+ resume_ms=[0-9]+ n_per_direction=21 phone_median_us=[0-9]+ phone_p95_us=[0-9]+ desktop_median_us=[0-9]+ desktop_p95_us=[0-9]+ cpu_ms=[0-9]+ baseline_pss_kib=[0-9]+ active_pss_kib=[0-9]+'
