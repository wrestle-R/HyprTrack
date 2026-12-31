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
probe=DirectProbe
case "$PROBE_PATH" in
    dashboard) route=local; probe=DashboardProbe ;;
    local) route=local ;;
    auto|peer|turn|relay) route=direct ;;
    *) exit 2 ;;
esac
adb shell am instrument -w -e disposable true -e route "$route" -e class "app.hyprtrack.$probe" app.hyprtrack.test/androidx.test.runner.AndroidJUnitRunner > "$tmp/out" &
phone=$!
for name in identity measurements; do
    for i in {1..110}; do
        if ! kill -0 "$phone" 2>/dev/null || ! kill -0 "$host" 2>/dev/null; then break; fi
        if adb exec-out run-as app.hyprtrack cat "files/$name" > "$tmp/result" &&
            [[ -s "$tmp/result" ]] && ! grep -q 'No such file' "$tmp/result"; then
            if [[ "$name" == identity ]] && grep -q '^{' "$tmp/result"; then
                mv "$tmp/result" "$tmp/identity"
                break
            elif [[ "$name" == measurements ]] && {
                if [[ "$PROBE_PATH" == dashboard ]]; then
                    grep -Eq '^dashboard=verified( [a-z_]+=[0-9]+)*$' "$tmp/result"
                else
                    grep -Eq '^setup_ms=[0-9]+( [a-z0-9_]+=[0-9]+)*$' "$tmp/result" && grep -q ' pss_kib=' "$tmp/result"
                fi
            }; then
                mv "$tmp/result" "$tmp/complete"
                break
            fi
        fi
        sleep 1
    done
done
wait "$phone"
# Only log the result and test-code locations. Identity, QR data and any
# untrusted peer text must stay on the ephemeral runner even on failure.
if ! grep -Fq 'OK (1 test)' "$tmp/out"; then
    grep -Eo '(DashboardProbe|DirectProbe)\.kt:[0-9]+' "$tmp/out" | head -20 || true
    echo "The $probe check failed" >&2
    exit 1
fi
echo 'OK (1 test)'
wait "$host"
if [[ "$PROBE_PATH" == dashboard ]]; then
    # Only the disposable app's UID. Consume logcat in memory and fail closed
    # if either endpoint of the measured interval has left the log buffer.
    uid=$(adb shell run-as app.hyprtrack id -u | tr -d '\r')
    [[ "$uid" =~ ^[0-9]+$ && "$uid" -ge 10000 ]]
    adb logcat -d --uid="$uid" -v brief | awk '
        /HTPrivacy.*Begin pairing check/ { started=1 }
        /HTPrivacy.*Finished revocation check/ && started { finished=1 }
        /DeskEditor|never transmit/ { leaked=1 }
        END { if (!finished || leaked) exit 1 }'
    echo 'Verified app logs and storage through revocation, one day of desktop sessions, no window titles in replies'
fi
cat "$tmp/complete"
echo
