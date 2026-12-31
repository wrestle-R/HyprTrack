#!/usr/bin/env bash
# Local distribution signing. No upload. The password is read by apksigner.
set -euo pipefail
: "${ANDROID_HOME:?Set ANDROID_HOME to an SDK with build tools 36.0.0}"
if [ "$#" != 4 ]; then
  echo "usage: $0 unsigned.apk keystore alias password-file" >&2
  exit 2
fi
sdk="$ANDROID_HOME/build-tools/36.0.0"
apk=$(realpath "$1")
key=$(realpath "$2")
aliasName=$3
pass=$(realpath "$4")
cd "$(dirname "$0")/.."
version=$(sed -n 's/^ *versionName = "\([0-9.]*\)".*/\1/p' app/build.gradle.kts)
code=$(sed -n 's/^ *versionCode = \([0-9]*\).*/\1/p' app/build.gradle.kts)
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ && "$code" =~ ^[1-9][0-9]*$ ]]
meta=$("$sdk/aapt" dump badging "$apk")
[[ "$meta" == "package: name='app.hyprtrack' versionCode='$code' versionName='$version'"* ]]
if grep -q application-debuggable <<<"$meta"; then echo 'Refusing debug APK' >&2; exit 1; fi
"$sdk/zipalign" -c -P 16 4 "$apk"
mkdir -p artifacts
out=HyprTrack-$version.apk
cd artifacts
if [ -e "$out" ]; then echo 'Move the previous signed candidate before signing another.' >&2; exit 1; fi
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
"$sdk/apksigner" sign --ks "$key" --ks-key-alias "$aliasName" --ks-pass "file:$pass" --out "$tmp/$out" "$apk"
"$sdk/apksigner" verify --print-certs "$tmp/$out"
"$sdk/zipalign" -c -P 16 4 "$tmp/$out"
mv "$tmp/$out" "$out"
sha256sum "$out" | tee "$out.sha256"
sha256sum -c "$out.sha256"
