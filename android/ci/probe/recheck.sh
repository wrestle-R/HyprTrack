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
timeout -k 10 780 bash -x ci/emulator-tests.sh
