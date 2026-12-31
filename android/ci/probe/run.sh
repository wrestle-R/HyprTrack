#!/usr/bin/env bash
set -euo pipefail
[[ "$GITHUB_ACTIONS" == true && "$GITHUB_EVENT_NAME" == workflow_dispatch ]]
[[ "$(adb shell getprop ro.boot.qemu | tr -d '\r')" == 1 ]]
# Refuse an existing installation. This must be a fresh runner.
if adb shell pm path app.hyprtrack | grep -q '^package:'; then exit 1; fi
adb install app/build/outputs/apk/debug/app-debug.apk
adb install app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
(
    cd ../connect
    timeout 195 "$RUNNER_TEMP/desktop" "$tmp"
) &
host=$!
for i in {1..40}; do
    if [[ -s "$tmp/scan.png" ]]; then break; fi
    kill -0 "$host"
    sleep 1
done
adb shell -T 'run-as app.hyprtrack sh -c "mkdir -p cache && cat > cache/probe.png"' < "$tmp/scan.png"
rm "$tmp/scan.png"
case "$PROBE_PATH" in
    local) route=local ;;
    auto|peer|turn|relay) route=direct ;;
    *) exit 2 ;;
esac
adb shell am instrument -w -e disposable true -e route "$route" -e class app.hyprtrack.DirectProbe app.hyprtrack.test/androidx.test.runner.AndroidJUnitRunner > "$tmp/out" &
phone=$!
for name in identity measurements; do
    for i in {1..110}; do
        if ! kill -0 "$phone" 2>/dev/null || ! kill -0 "$host" 2>/dev/null; then break; fi
        if adb exec-out run-as app.hyprtrack cat "files/$name" > "$tmp/result" &&
            [[ -s "$tmp/result" ]] && ! grep -q 'No such file' "$tmp/result"; then
            if [[ "$name" == identity ]] && grep -q '^{' "$tmp/result"; then
                mv "$tmp/result" "$tmp/identity"
                break
            elif [[ "$name" == measurements ]] && grep -q '^setup_ms=.*pss_kib=[0-9]' "$tmp/result"; then
                mv "$tmp/result" "$tmp/complete"
                break
            fi
        fi
        sleep 1
    done
done
wait "$phone"
cat "$tmp/out"
grep -q '^OK (1 test)' "$tmp/out"
wait "$host"
cat "$tmp/complete"
echo
