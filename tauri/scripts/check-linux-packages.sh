#!/usr/bin/env bash
set -euo pipefail

# Debian and RPM listings format paths differently. Check the installed
# layout, including permissions, without running any package install hooks.
bundle="${1:?Pass the Tauri bundle directory}"
deb=("$bundle"/deb/*.deb)
rpm=("$bundle"/rpm/*.rpm)
if [[ ${#deb[@]} != 1 || ${#rpm[@]} != 1 || ! -f ${deb[0]} || ! -f ${rpm[0]} ]]; then
  echo "Expected one DEB and one RPM in $bundle" >&2
  exit 1
fi

work="$(mktemp -d)"
trap 'rm -rf -- "$work"' EXIT
mkdir "$work/deb" "$work/rpm"
dpkg-deb -x "${deb[0]}" "$work/deb"
bsdtar -xf "${rpm[0]}" -C "$work/rpm"

notice="usr/lib/HyprTrack Desktop/licenses/connect.txt"
for format in deb rpm; do
  root="$work/$format"
  for bin in hyprtrack-desktop hyprtrack-connect; do
    file="$root/usr/bin/$bin"
    if [[ ! -f "$file" || ! -x "$file" || -L "$file" ]]; then
      echo "Missing or invalid executable in $format at /usr/bin/$bin" >&2
      exit 1
    fi
  done
  if [[ ! -f "$root/$notice" || -L "$root/$notice" ]] ||
     ! grep -Fq 'HyprTrack Connect for desktop' "$root/$notice"; then
    echo "Missing connection licenses in $format at /$notice" >&2
    exit 1
  fi
  echo "Verified the desktop app, connection service and notices in $format"
done
cmp "$work/deb/usr/bin/hyprtrack-connect" "$work/rpm/usr/bin/hyprtrack-connect"
cmp "$work/deb/$notice" "$work/rpm/$notice"
