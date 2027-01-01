#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../connect"
export PATH="$(go env GOPATH)/bin:$PATH"
go install golang.org/x/mobile/cmd/{gobind,gomobile}
tags=mesh,direct,ts_omit_logtail,ts_omit_netlog,ts_omit_cachenetmap,ts_omit_portmapper
ldflags='-s -w -buildid='
if [[ -n "${HYPRTRACK_SIGNAL_URL:-}" ]]; then
    [[ "$HYPRTRACK_SIGNAL_URL" =~ ^https://[a-z0-9.-]+$ ]] || exit 1
    ldflags+=" -X github.com/wrestle-R/HyprTrack/android/connect/direct.SignalURL=$HYPRTRACK_SIGNAL_URL"
fi
mkdir -p ../app/libs
gomobile bind -target=android/amd64,android/arm64,android/arm -androidapi 29 -tags="$tags" -ldflags="$ldflags" -o ../app/libs/connect.aar ./mobile
python3 ../ci/native-notices.py ../app/libs/connect.aar
unzip -l ../app/libs/connect.aar | grep -E 'libgojni.so|classes.jar|connect-LICENSE.txt'
