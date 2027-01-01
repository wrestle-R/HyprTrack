#!/usr/bin/env bash
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_OS:-} == macOS && ${RUNNER_KIND:-} == github-hosted ]]
dmg=$1
app='/Applications/HyprTrack Desktop.app'
plist="$HOME/Library/LaunchAgents/com.hyprtrack.desktop.recorder.plist"
installer="$(dirname "$0")/../../next/public/install.sh"
[[ -w /Applications && ! -e "$app" && ! -L "$app" && ! -e "$plist" ]]

fixtures=$(mktemp -d "$RUNNER_TEMP/hyprtrack-installer.XXXXXX")
trap 'rm -rf "$fixtures"' EXIT
mkdir "$fixtures/bin"
filename=${dmg##*/}
[[ $filename =~ ^HyprTrack[.]Desktop_([0-9]+[.][0-9]+[.][0-9]+)_(aarch64|x64)[.]dmg$ ]]
candidate=${BASH_REMATCH[1]}
export HYPRTRACK_TEST_RELEASE="https://github.com/wrestle-R/HyprTrack/releases/download/macos-v$candidate"
# A Linux-only release can put the build ahead of the public Mac download.
# Exercise the candidate DMG with the same installer and its version check intact.
sed "s/^  version=[0-9.]*$/  version=$candidate/" "$installer" > "$fixtures/install.sh"
installer="$fixtures/install.sh"
(cd "$(dirname "$dmg")" && shasum -a 256 "$filename") > "$fixtures/SHA256SUMS"
printf '%064d  %s\n' 0 "$filename" > "$fixtures/bad-sums"
export HYPRTRACK_TEST_DMG="$dmg"
cat > "$fixtures/bin/curl" <<'SHIM'
#!/usr/bin/env bash
set -eu
output=
source_file=
while (( $# )); do
  case "$1" in
    -o|--output) output=$2; shift ;;
    "$HYPRTRACK_TEST_RELEASE/SHA256SUMS") source_file=$HYPRTRACK_TEST_SUMS ;;
    "$HYPRTRACK_TEST_RELEASE/${HYPRTRACK_TEST_DMG##*/}") source_file=$HYPRTRACK_TEST_DMG ;;
  esac
  shift
done
if [[ -z "$source_file" || ! -f "$source_file" ]]; then
  echo 'Mock download unavailable' >&2
  exit 22
fi
if [[ -z "$output" || "$output" == - ]]; then
  cat "$source_file"
else
  cp "$source_file" "$output"
fi
SHIM
chmod +x "$fixtures/bin/curl"
export PATH="$fixtures/bin:$PATH"
export HYPRTRACK_TEST_SUMS="$fixtures/SHA256SUMS"
unset HYPRTRACK_ALLOW_UNSIGNED_MAC

expect_failure() {
  local scenario=$1
  shift
  echo "Checking installer rejection for $scenario"
  if cat "$installer" | bash -s -- --no-launch "$@"; then
    echo "Install unexpectedly succeeded for $scenario" >&2
    exit 1
  fi
}

expect_failure 'missing unsigned Mac opt-in'
[[ ! -e "$app" && ! -L "$app" ]]
export HYPRTRACK_ALLOW_UNSIGNED_MAC=1

# Put a sentinel at the destination to detect premature replacement.
mkdir "$app"
printf 'existing destination\n' > "$app/sentinel"
cp "$app/sentinel" "$fixtures/sentinel"
export HYPRTRACK_TEST_SUMS="$fixtures/missing-sums"
expect_failure 'missing SHA256SUMS' --replace
cmp "$fixtures/sentinel" "$app/sentinel"
export HYPRTRACK_TEST_SUMS="$fixtures/bad-sums"
expect_failure 'incorrect SHA-256' --replace
cmp "$fixtures/sentinel" "$app/sentinel"
rm "$app/sentinel"
rmdir "$app"

export HYPRTRACK_TEST_SUMS="$fixtures/SHA256SUMS"
cat "$installer" | bash -s -- --no-launch
codesign --verify --deep --strict "$app"
test ! -e "$plist"
test "$("$app/Contents/Resources/collector/hyprtrack-recorder" --login status)" = disabled

expect_failure 'unrequested replacement'
test ! -e "$plist"

bash "$(dirname "$0")/smoke-mac.sh" "$app"
# Check the documented command on upgrade, including Launch Services.
trap 'rm -rf "$fixtures"; "$app/Contents/Resources/collector/hyprtrack-recorder" --login disable' EXIT
cat "$installer" | bash -s -- --autostart --replace
test -f "$plist"
test "$("$app/Contents/Resources/collector/hyprtrack-recorder" --login status)" = enabled
pgrep -f '^/Applications/HyprTrack Desktop[.]app/Contents/MacOS/hyprtrack-desktop( |$)' >/dev/null
echo 'Verified dashboard launch and automatic recording via the installer'
