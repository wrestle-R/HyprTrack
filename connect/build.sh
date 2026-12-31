#!/bin/sh
# Run from any directory. Builds only. Never installs, logs in or starts a node.
set -eu
cd "$(dirname "$0")"
tags=mesh,direct,ts_omit_logtail,ts_omit_netlog,ts_omit_cachenetmap,ts_omit_portmapper
export CGO_ENABLED=0
export GOMAXPROCS="${GOMAXPROCS:-3}"
signal="${HYPRTRACK_SIGNAL_URL:-}"
case "$signal" in
  '') ;;
  https://*) printf '%s\n' "$signal" | grep -Eq '^https://[a-zA-Z0-9.-]+(:[0-9]+)?/?$' && ! printf '%s' "$signal" | grep -q '[[:space:]]' || exit 2 ;;
  *) echo 'Expected an HTTPS signaling origin.' >&2; exit 2 ;;
esac
if [ "$#" -eq 0 ]; then set -- "$(go env GOOS)/$(go env GOARCH)"; fi
for target do
  case "$target" in
    linux/amd64|linux/arm64|darwin/amd64|darwin/arm64|windows/amd64|windows/arm64) ;;
    *) echo "Unsupported target $target" >&2; exit 2 ;;
  esac
  export GOOS="${target%/*}" GOARCH="${target#*/}"
  out="dist/$GOOS-$GOARCH/hyprtrack-connect"
  flags="-s -w -X github.com/wrestle-R/HyprTrack/android/connect/direct.SignalURL=$signal"
  if [ "$GOOS" = windows ]; then
    out="$out.exe"
    flags="$flags -H=windowsgui"
  fi
  echo "Building $out"
  go build -mod=readonly -trimpath -buildvcs=false -tags "$tags" -ldflags "$flags" -o "$out" .
done
