#!/usr/bin/env bash
# Run the same test classes on the exact debug binaries. Preserve evidence
# from earlier tests even if a later instrumentation process stops responding.
set -euo pipefail
[[ "$GITHUB_ACTIONS" == true && "$GITHUB_EVENT_NAME" == workflow_dispatch ]]
mkdir -p evidence
sha256sum packages/debug/*.apk packages/androidTest/debug/*.apk | tee evidence/build.txt
timeout -k 10 780 bash -x ci/emulator-tests.sh
