#!/usr/bin/env bash
# Build and test the architecture-specific DMG on GitHub-hosted runners.
set -euo pipefail
cd "$(dirname "$0")/.."
[[ "$(uname -s)" == Darwin ]]
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_OS:-} == macOS && ${RUNNER_KIND:-} == github-hosted ]]
version=$(node -p 'require("./src-tauri/tauri.conf.json").version')
published=$(node --experimental-strip-types --input-type=module -e '
  import { MAC_VERSION } from "../next/lib/site.ts"
  console.log(MAC_VERSION)
')
installer_version=$(sed -n 's/^  version=\([0-9.]*\)$/\1/p' ../next/public/install.sh)
if [[ ! "$published" =~ ^[0-9]+[.][0-9]+[.][0-9]+$ || "$installer_version" != "$published" ]]; then
  echo "The Mac installer requests ${installer_version:-an unknown version}. The site offers $published." >&2
  exit 1
fi
python3 -m PyInstaller --noconfirm --clean --onedir --name hyprtrack-recorder \
  --distpath "$RUNNER_TEMP/recorder" --workpath "$RUNNER_TEMP/build" --specpath "$RUNNER_TEMP" \
  --paths ../collector --add-data "$PWD/../collector/network-schema.sql:." ../collector/hyprtrack-monitor.py
npm run tauri -- build --bundles app
app="src-tauri/target/release/bundle/macos/HyprTrack Desktop.app"
ditto "$RUNNER_TEMP/recorder/hyprtrack-recorder" "$app/Contents/Resources/collector"
codesign --force --deep --sign - "$app"
codesign --verify --deep --strict "$app"
case "$(uname -m)" in
  arm64) arch=aarch64 ;;
  x86_64) arch=x64 ;;
  *) echo 'Unsupported macOS runner architecture' >&2; exit 1 ;;
esac
staging=$(mktemp -d "$RUNNER_TEMP/hyprtrack-dmg.XXXXXX")
ditto "$app" "$staging/HyprTrack Desktop.app"
ln -s /Applications "$staging/Applications"
artifacts="$RUNNER_TEMP/hyprtrack-artifacts"
mkdir -p "$artifacts"
dmg="$artifacts/HyprTrack.Desktop_${version}_${arch}.dmg"
hdiutil create -volname 'HyprTrack Desktop' -srcfolder "$staging" -format UDZO "$dmg"
hdiutil verify "$dmg"
lipo "$app/Contents/MacOS/hyprtrack-desktop" -verify_arch "$(uname -m)"
lipo "$app/Contents/MacOS/hyprtrack-connect" -verify_arch "$(uname -m)"
test -s "$app/Contents/Resources/licenses/connect.txt"
lipo "$app/Contents/Resources/collector/hyprtrack-recorder" -verify_arch "$(uname -m)"
bash scripts/smoke-mac-installer.sh "$dmg"
