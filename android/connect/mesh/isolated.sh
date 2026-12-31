#!/bin/sh
# Optional Linux go test -exec wrapper. All device changes stay in a fresh,
# short-lived network namespace with no route to the host or the Internet.
set -eu
exec unshare --user --map-root-user --net sh -ec '
    ip link set lo up
    ip link add sim0 type dummy
    ip addr add 192.0.2.2/24 dev sim0
    ip link set sim0 up
    exec "$@"
' sh "$@"
