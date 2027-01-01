#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"
node --test "$ROOT_DIR/scripts/release-assets.check.mjs"
# Catch API and Rust mismatches before a runner starts bundling or signing.
node --input-type=module <<'CHECK'
import fs from 'node:fs'
import assert from 'node:assert/strict'
const npm = JSON.parse(fs.readFileSync("package-lock.json", "utf8")).packages
const cargo = fs.readFileSync("src-tauri/Cargo.lock", "utf8")
for (const [js, rust] of [["api", "tauri"], ["plugin-opener", "tauri-plugin-opener"]]) {
  const version = npm["node_modules/@tauri-apps/" + js]?.version
  const locked = cargo.split("[[package]]").find(block => block.trimStart().startsWith('name = "' + rust + '"'))
  const minor = locked?.match(/version = "(\d+\.\d+)\./)?.[1]
  assert.ok(minor && version?.startsWith(minor + "."), "Update @tauri-apps/" + js + " to match " + rust + " " + minor)
}
CHECK
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT
VERSION="$(node -e 'const fs=require("fs"); console.log(JSON.parse(fs.readFileSync("src-tauri/tauri.conf.json","utf8")).version)')"
EXPECTED_APPIMAGE="HyprTrack.Desktop_${VERSION}_amd64.AppImage"

if [[ ! "$VERSION" =~ ^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$ ]]; then
  echo "Unexpected release AppImage name: $EXPECTED_APPIMAGE"
  exit 1
fi

if ! grep -Fq 'LDAI_RUNTIME_FILE' "$ROOT_DIR/scripts/build-linux-release.sh"; then
  echo "Release builder does not provide an offline AppImage runtime fallback"
  exit 1
fi

APPDIR="$TMP_DIR/HyprTrack Desktop.AppDir"
mkdir -p \
  "$APPDIR/usr/bin" \
  "$APPDIR/apprun-hooks" \
  "$APPDIR/usr/share/applications" \
  "$APPDIR/usr/share/icons/hicolor/128x128/apps"

cat > "$APPDIR/AppRun" <<'APP_RUN'
#!/usr/bin/env bash
source "$(dirname "$0")/apprun-hooks/linuxdeploy-plugin-gtk.sh"
exec "$(dirname "$0")/AppRun.wrapped" "$@"
APP_RUN
chmod +x "$APPDIR/AppRun"

cat > "$APPDIR/usr/bin/hyprtrack-desktop" <<'APP_BIN'
#!/usr/bin/env bash
if [[ ${1:-} == --print-library-path ]]; then
  printf '%s\n' "$LD_LIBRARY_PATH"
else
  echo hyprtrack
fi
APP_BIN
chmod +x "$APPDIR/usr/bin/hyprtrack-desktop"

cat > "$APPDIR/usr/share/applications/HyprTrack Desktop.desktop" <<'DESKTOP'
[Desktop Entry]
Name=HyprTrack Desktop
Exec=hyprtrack-desktop
Icon=hyprtrack-desktop
Type=Application
Categories=Utility;
DESKTOP
printf 'png' > "$APPDIR/usr/share/icons/hicolor/128x128/apps/hyprtrack-desktop.png"

"$ROOT_DIR/scripts/build-linux-release.sh" --patch-appdir "$APPDIR"

system_libs="/usr/lib/x86_64-linux-gnu:/usr/lib64:/usr/lib"
extra_libs="$TMP_DIR/extra libs:/opt/lib"
if [[ "$(env -u LD_LIBRARY_PATH "$APPDIR/AppRun" --print-library-path)" != "$system_libs" ||
      "$(LD_LIBRARY_PATH="$extra_libs" "$APPDIR/AppRun" --print-library-path)" != "$system_libs:$extra_libs" ]]; then
  echo "AppRun must prefer system WebKitGTK on Debian, Fedora and Arch before inherited library paths"
  exit 1
fi

if grep -Fq 'linuxdeploy-plugin-gtk.sh' "$APPDIR/AppRun"; then
  echo "AppRun still sources the linuxdeploy GTK hook"
  exit 1
fi

if ! "$APPDIR/AppRun" --version >/dev/null 2>&1; then
  echo "Patched AppRun is not executable"
  exit 1
fi

if [[ ! -f "$APPDIR/hyprtrack-desktop.png" ]]; then
  echo "Root AppImage icon was not staged"
  exit 1
fi

ICON="usr/share/icons/hicolor/128x128/apps/hyprtrack-desktop.png"
ROOT_ICON="$APPDIR/hyprtrack-desktop.png"
ln -sf "$ICON" "$ROOT_ICON"
"$ROOT_DIR/scripts/build-linux-release.sh" --patch-appdir "$APPDIR"

if [[ ! -L "$ROOT_ICON" || ! "$ROOT_ICON" -ef "$APPDIR/$ICON" ]]; then
  echo "Existing AppImage icon symlink did not survive repacking"
  exit 1
fi
