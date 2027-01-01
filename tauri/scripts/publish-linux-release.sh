#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

tag="${RELEASE_TAG:?RELEASE_TAG must name the built release}"
version="${tag#v}"
[[ "$tag" =~ ^v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$ ]]
bundle=src-tauri/target/release/bundle
assets=(
  "$bundle/appimage/HyprTrack.Desktop_${version}_amd64.AppImage"
  "$bundle/appimage/HyprTrack.Desktop_${version}_amd64.AppImage.sig"
  "$bundle/appimage/latest.json"
  "$bundle/deb/HyprTrack.Desktop_${version}_amd64.deb"
  "$bundle/rpm/HyprTrack.Desktop-${version}-1.x86_64.rpm"
  SHA256SUMS
)
for asset in "${assets[@]}"; do test -s "$asset"; done
node --input-type=module - "${assets[@]:0:5}" <<'JS'
import fs from 'node:fs'
import path from 'node:path'
import { createHash } from 'node:crypto'
const lines = fs.readFileSync('SHA256SUMS', 'utf8').trim().split('\n')
if (lines.length !== 5) throw Error('Expected checksums for exactly five final assets')
for (const file of process.argv.slice(2)) {
  const digest = createHash('sha256').update(fs.readFileSync(file)).digest('hex')
  if (!lines.includes(`${digest}  ${path.basename(file)}`)) throw Error(`Checksum mismatch: ${file}`)
}
JS
node scripts/updater-manifest.mjs "$bundle/appimage" "$version" --check
release_dir="$(mktemp -d)"
trap 'rm -rf -- "$release_dir"' EXIT
notes="$release_dir/notes.md"
archive="$release_dir/HyprTrack.Desktop_${version}_linux-x86_64.zip"
python3 -m zipfile -c "$archive" "${assets[@]}"
python3 -m zipfile -t "$archive"
(cd "$release_dir" && sha256sum "$(basename "$archive")" > "$(basename "$archive").sha256")
assets+=("$archive" "$archive.sha256")
RELEASE_NOTES="$notes" node --input-type=module <<'JS'
import fs from 'node:fs'
const version = process.env.RELEASE_TAG.slice(1)
const entry = JSON.parse(fs.readFileSync('src/lib/releases.json', 'utf8')).find(r => r.version === version)
if (!entry) throw Error('Missing release notes')
fs.writeFileSync(process.env.RELEASE_NOTES, [
  entry.title, '', `Release date · ${entry.date}`, '',
  ...entry.highlights.map(s => `- ${s}`), '',
  '## Get started', '',
  'The Linux AppImage, DEB and RPM include phone pairing. Sharing is off until you enable it. Paired phones can read reports while the computer is awake, including when the screen is locked. [How pairing works](https://gethyprtrack.vercel.app/docs/connect)', '',
  'AppImage installations support signed in-app updates. To identify apps in Linux Dataflow, follow the [one-time NetHogs setup](https://github.com/wrestle-R/HyprTrack/blob/main/collector/LINUX.md#optional-network-capture).', '',
  '[Linux install guide](https://gethyprtrack.vercel.app/docs/start) · [Android, Mac and Windows downloads](https://gethyprtrack.vercel.app/releases)', '',
].join('\n'))
JS

node scripts/release-assets.mjs "$tag" "$notes" "${assets[@]}"
