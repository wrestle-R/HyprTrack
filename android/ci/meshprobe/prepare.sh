#!/usr/bin/env bash
# Run instead of ci/native.sh and the normal Gradle build for this job.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${GITHUB_EVENT_NAME:-} == workflow_dispatch ]]
cd "${GITHUB_WORKSPACE:?}"
work="${RUNNER_TEMP:?}/hyprtrack-meshprobe"
mkdir "$work"
git archive HEAD:android | tar -x -C "$work"
cd "$work"
cp ci/meshprobe/control.go.txt connect/mesh/ci_probe.go
cp ci/meshprobe/mobile.go.txt connect/mobile/ci_probe.go
cp ci/meshprobe/MeshProbe.kt app/src/androidTest/java/app/hyprtrack/
mkdir -p app/libs
unset HYPRTRACK_SIGNAL_URL
(
    cd connect
    export PATH="$(go env GOPATH)/bin:$PATH"
    # Only the private copy needs testcontrol's extra indirect dependencies.
    tags=meshprobe,ts_omit_logtail,ts_omit_netlog,ts_omit_cachenetmap,ts_omit_portmapper,ts_omit_captiveportal
    go list -mod=mod -tags="$tags" -deps ./mobile >/dev/null
    go install golang.org/x/mobile/cmd/{gobind,gomobile}
    gomobile bind -target=android/amd64 -androidapi 29 -tags="$tags" -ldflags='-s -w -buildid=' \
        -o ../app/libs/connect.aar ./mobile
)
./gradlew assembleDebug assembleDebugAndroidTest
