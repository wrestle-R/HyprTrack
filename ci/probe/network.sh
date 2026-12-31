#!/bin/sh
# Linux only. No credentials, route to the host, or effects on host interfaces.
set -eu
cd "$(dirname "$0")/../../connect/mesh"
temp=$(mktemp -d)
trap 'rm -rf -- "$temp"' EXIT
tags=mesh,ts_omit_logtail,ts_omit_netlog,ts_omit_cachenetmap,ts_omit_portmapper
go test -tags="$tags" -c -o "$temp/mesh.test" .
for network in baseline mobile slow loss; do
  echo "Path $network"
  unshare --user --map-root-user --net sh -ec '
    ip link set lo up
    ip link add sim0 type dummy
    ip addr add 192.0.2.2/24 dev sim0
    ip link set sim0 up
    case "$1" in
      mobile) tc qdisc add dev lo root netem delay 35ms rate 2mbit ;;
      slow) tc qdisc add dev lo root netem delay 90ms rate 512kbit ;;
      loss) tc qdisc add dev lo root netem delay 35ms loss 2% rate 2mbit seed 725 ;;
    esac
    tc qdisc show dev lo
    exec "$2" -test.run="^TestPairedReportsOverEmbeddedNetwork$" -test.timeout=120s -test.v
  ' sh "$network" "$temp/mesh.test"
done
