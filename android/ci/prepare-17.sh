#!/usr/bin/env bash
# Hosted Ubuntu's cmdline-tools/latest may be 12.0. Its avdmanager writes
# target=android-0 for major.minor platforms and SurfaceFlinger can crash.
# https://github.com/actions/runner-images/issues/14484
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${EXPECTED_API:-}" == 37 ]]
tools="${ANDROID_HOME:?}/cmdline-tools/22.0/bin"
export ANDROID_AVD_HOME="$HOME/.android/avd"
mkdir -p "$ANDROID_AVD_HOME"
name=hyprtrack37
image='system-images;android-37.2;google_apis_ps16k;x86_64'
[[ ! -e "$ANDROID_AVD_HOME/$name.avd" && ! -e "$ANDROID_AVD_HOME/$name.ini" ]]
"$tools/sdkmanager" --install "$image" >/dev/null
"$tools/avdmanager" create avd -n "$name" -k "$image" --device pixel_6 <<<no
ini="$ANDROID_AVD_HOME/$name.ini"
grep '^target=' "$ini"
grep -Fxq 'target=android-37.2' "$ini"
