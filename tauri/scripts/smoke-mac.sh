#!/usr/bin/env bash
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_OS:-} == macOS && ${RUNNER_KIND:-} == github-hosted ]]
app=$1
rec="$app/Contents/Resources/collector/hyprtrack-recorder"
db="$HOME/Library/Application Support/com.hyprtrack.desktop/hyprtrack.db"
plist="$HOME/Library/LaunchAgents/com.hyprtrack.desktop.recorder.plist"
job="gui/$(id -u)/com.hyprtrack.desktop.recorder"
test ! -e "$db" && test ! -e "$plist" || exit 1
test -x "$rec"
codesign --verify --deep --strict "$app"
cleanup() {
  "$rec" --login disable || true
  if [[ -n ${desktop:-} ]]; then kill "$desktop" || true; fi
}
trap cleanup EXIT
"$app/Contents/MacOS/hyprtrack-desktop" &
desktop=$!
sleep 5
kill -0 "$desktop"
test -f "$db"
"$rec" --diagnose
test "$("$rec" --login status)" = disabled
test "$("$rec" --login enable)" = enabled
plutil -lint "$plist"
sleep 3
pid() { launchctl print "$job" | awk '/^[[:space:]]*pid = / {print $3}'; }
first=$(pid)
test -n "$first"
test "$("$rec" --login enable)" = enabled
test "$(pid)" = "$first"
sleep 10
ps -p "$first" -o rss=,time=,pcpu=
sqlite3 "$db" 'select state from network_status; select count(*) from activity_samples'
test "$(sqlite3 "$db" 'select state from network_status')" = recording
test "$(sqlite3 "$db" 'select count(*) from activity_samples')" -gt 0
# Unload and bootstrap the saved item, as at the next user login.
launchctl bootout "$job"
sleep 2
launchctl bootstrap "gui/$(id -u)" "$plist"
sleep 5
second=$(pid)
test -n "$second" && test "$first" != "$second"
test "$("$rec" --login status)" = enabled
test "$("$rec" --login disable)" = disabled
test ! -e "$plist"
test "$(sqlite3 "$db" 'pragma integrity_check')" = ok
test "$(sqlite3 "$db" 'select count(*) from activity_samples')" -ge 2
echo 'Dashboard, recorder, network coverage, repeat login and removal passed'
