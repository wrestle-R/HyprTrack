#!/usr/bin/env bash
# Run the same test classes on the exact debug binaries. Preserve evidence
# from earlier tests even if a later instrumentation process stops responding.
set -euo pipefail
[[ "$GITHUB_ACTIONS" == true && "$GITHUB_EVENT_NAME" == workflow_dispatch ]]
mkdir -p evidence
sha256sum packages/debug/*.apk packages/androidTest/debug/*.apk | tee evidence/build.txt
adb() {
    if [[ "$1 ${2:-}" != 'shell am' ]]; then command adb "$@"; return; fi
    if [[ -s evidence/memory.txt ]]; then exit 124; fi
    echo "Starting ${10} at $(date -u +%T)" >> evidence/timings.txt
    if timeout -k 10 100 "$(type -P adb)" "$@"; then
        echo "Finished ${10} at $(date -u +%T)" >> evidence/timings.txt
    else
        echo "Stalled ${10} at $(date -u +%T)" >> evidence/timings.txt
        timeout 5 "$(type -P adb)" shell dumpsys meminfo app.hyprtrack > evidence/memory.txt || true
        timeout 8 "$(type -P adb)" logcat -d -s TestRunner ActivityManager AndroidRuntime | tail -100 >evidence/instrumentation.txt || true
        exit 124
    fi
}
export -f adb
timeout -k 10 780 bash -x ci/emulator-tests.sh
