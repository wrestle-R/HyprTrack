#!/bin/sh
# Only the synthetic Linux peer has its ICE candidates restricted. The
# Android build, normal desktop binary and underlying modules stay untouched.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
cd "$here/../../../connect"
out=${1:?supply the output path}
case "${PROBE_PATH:-auto}" in
  auto|local|dashboard|turn) go build -o "$out" "$here/desktop.go" ;;
  peer|relay)
    dir=$(mktemp -d)
    trap 'rm -rf -- "$dir"' EXIT
    sed 's/direct.Start(ctx, o)/direct.ProbeStart(ctx, o)/' "$here/desktop.go" >"$dir/desktop.go"
    python3 - "$here" >"$dir/overlay.json" <<'PY'
import json, pathlib, sys
here = pathlib.Path(sys.argv[1])
dest = here.parents[1] / 'connect/direct/ci_restricted.go'
print(json.dumps({'Replace': {str(dest): str(here / 'restrict.go.txt')}}))
PY
    go build -overlay="$dir/overlay.json" -o "$out" "$dir/desktop.go" ;;
  *) exit 2 ;;
esac
