#!/usr/bin/env bash
# CI-only .app. Nothing from this script is published as a release.
set -euo pipefail
cd "$(dirname "$0")/.."
[[ "$(uname -s)" == Darwin ]]
python3 -m PyInstaller --noconfirm --clean --onedir --name hyprtrack-recorder \
  --distpath "$RUNNER_TEMP/recorder" --workpath "$RUNNER_TEMP/build" --specpath "$RUNNER_TEMP" \
  --paths ../collector --add-data "$PWD/../collector/network-schema.sql:." ../collector/hyprtrack-monitor.py
npm run tauri -- build --bundles app
app="src-tauri/target/release/bundle/macos/HyprTrack Desktop.app"
ditto "$RUNNER_TEMP/recorder/hyprtrack-recorder" "$app/Contents/Resources/collector"
codesign --force --deep --sign - "$app"
codesign --verify --deep --strict "$app"
ditto -c -k --keepParent "$app" "$RUNNER_TEMP/HyprTrack.zip"
ditto -x -k "$RUNNER_TEMP/HyprTrack.zip" "$RUNNER_TEMP/Installed Apps"
bash scripts/smoke-mac.sh "$RUNNER_TEMP/Installed Apps/HyprTrack Desktop.app"
