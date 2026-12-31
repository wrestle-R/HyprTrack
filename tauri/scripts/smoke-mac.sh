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
  if [[ -n ${desktop:-} ]]; then kill "$desktop" || true; wait "$desktop" || true; fi
}
trap cleanup EXIT

# Cold launches vary with runner load. Check the actual database and process,
# then require separate evidence of recording from each login.
sql() { sqlite3 -readonly -cmd '.timeout 2000' "$db" "$1"; }
pid() { launchctl print "$job" | awk '/^[[:space:]]*pid = / {print $3}'; }
ready() {
  test -s "$db" && test "$(sql "SELECT count(*) FROM sqlite_master WHERE name='activity_samples'")" = 1
}
recording() {
  test "$(pid)" = "$1" && test "$(sql "SELECT
    (SELECT state FROM network_status) = 'recording'
    AND (SELECT count(*) FROM activity_samples) > $2
    AND (SELECT max(ended_at) FROM network_coverage) > $3")" = 1
}
stopped() { ! kill -0 "$1" 2>/dev/null; }
wait_for() {
  local until_time=$((SECONDS+60))
  echo "Waiting for $1"
  until "$@"; do
    if ! kill -0 "$desktop" || (( SECONDS >= until_time )); then
      echo "Failed waiting for $1" >&2
      ps -p "$desktop" -o pid,state,time,comm || true
      if [[ -s $db ]]; then
        sql 'SELECT state FROM network_status; SELECT count(*) FROM activity_samples; SELECT max(ended_at) FROM network_coverage;' || true
      fi
      exit 1
    fi
    sleep 1
  done
}
echo 'Launching the installed dashboard'
"$app/Contents/MacOS/hyprtrack-desktop" &
desktop=$!
wait_for ready
kill -0 "$desktop"
"$rec" --diagnose
test "$("$rec" --login status)" = disabled
test "$("$rec" --login enable)" = enabled
plutil -lint "$plist"
has_pid() { [[ $(pid) =~ ^[0-9]+$ ]]; }
wait_for has_pid
first=$(pid)
test "$("$rec" --login enable)" = enabled
test "$(pid)" = "$first"
wait_for recording "$first" 0 0
ps -p "$first" -o rss=,time=,pcpu=

# Unload and bootstrap the saved item, as at the next user login.
launchctl bootout "$job"
wait_for stopped "$first"
count=$(sql 'SELECT count(*) FROM activity_samples')
last=$(sql 'SELECT max(ended_at) FROM network_coverage')
launchctl bootstrap "gui/$(id -u)" "$plist"
wait_for has_pid
second=$(pid)
test -n "$second" && test "$first" != "$second"
test "$("$rec" --login status)" = enabled
wait_for recording "$second" "$count" "$last"
bash "$(dirname "$0")/../../next/public/install.sh" --disable-autostart
test "$("$rec" --login status)" = disabled
wait_for stopped "$second"
test ! -e "$plist"
test "$(sql 'pragma integrity_check')" = ok
test "$(sql 'select count(*) from activity_samples')" -ge 2
kill -0 "$desktop"
echo 'Dashboard, recorder, network coverage, repeat login and removal passed'
