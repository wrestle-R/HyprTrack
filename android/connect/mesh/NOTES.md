# Embedded Tailscale in HyprTrack

Enable the adapter with the following Go build tags.

```sh
tags=mesh,ts_omit_logtail,ts_omit_netlog,ts_omit_cachenetmap,ts_omit_portmapper
```

Use Go 1.27.4 or newer. Pass `-tags="$tags"` to the desktop Go build and the Android Actions job's `gomobile bind` command. Keep Android cgo enabled and leave `androidbin` available. The host needs internet access. This adapter uses no VPN permission, system daemon, root privileges, TUN device, exit node, system routes or OS DNS configuration changes.

The module pins [Tailscale v1.106.8](https://github.com/tailscale/tailscale/tree/v1.106.8). [tsnet](https://tailscale.com/docs/features/tsnet) embeds the userspace network stack and returns Go streams directly. [libtailscale](https://github.com/tailscale/libtailscale) exposes a C API for non-Go programs. HyprTrack already binds Go to Kotlin, so it uses tsnet directly. The [official Android VPN client](https://github.com/tailscale/tailscale-android/blob/main/libtailscale/interfaces.go) also has its own interface discovery and VPN service integration.

## Operation and trust

- The engine calls `Start` only while the user enables this method. Each installation joins the user's tailnet as a separate device. The app must present the current `AuthURL()` only to its local user. It contains a login challenge. Never log it, add it to the pairing QR or forward it to a peer. Only HTTPS links at `login.tailscale.com` are accepted. The official control URL is fixed. Ambient auth keys, client credentials and federation settings cause startup to fail.
- Both devices must enroll in a tailnet that lets the phone reach the desktop on TCP 47159. Device approval, expiring keys and tailnet access rules still apply. A blank endpoint means the node is not ready. The transport interface has no separate field for pending device approval or startup diagnostics.
- Only the desktop calls `tsnet.Server.Listen`. The phone initiates connections. No Funnel, public application listener, host TCP port, local proxy or web management endpoint is enabled. Tailscale still opens UDP sockets for encrypted peer traffic and uses the coordinator and DERP relays when needed. The coordinator sees normal device metadata, including a hostname with the device role and a short prefix of the certificate fingerprint. The adapter never sends the user's chosen display name as the hostname.
- A QR endpoint such as `ts1-1234` identifies a node in the current network map. It has no IP, port or login credentials. A peer lookup selects only the node's own Tailscale addresses. The adapter calls the pinned [tsnet userspace dialer](https://github.com/tailscale/tailscale/blob/v1.106.8/tsnet/tsnet.go) directly because [UserDial](https://github.com/tailscale/tailscale/blob/v1.106.8/net/tsdial/tsdial.go) can fall back to the host when a peer vanishes. Recheck this internal API on every Tailscale upgrade. The engine still checks pinned TLS and pairing authorization. Removing and re-enrolling a node can change its endpoint.
- The opaque engine snapshot contains private machine and node credentials. Encrypt it, keep it out of backups and never include it in diagnostics. The host owns persistence. The adapter provides an `ipn.StateStore`, discards both tsnet logs, and refuses builds with log upload, network flow logging, network map caching or router port mapping enabled. tsnet also requires a directory. Linux and Android use the existing virtual directory `/proc/self`. Other desktops use a private temporary directory removed on shutdown. Features that require auxiliary persistent files, including Tailnet Lock authority storage, are outside this adapter's support.
- Canceling the start context or closing the transport stops it. `Close` waits for active dials, streams, the listener, status subscription and tsnet shutdown. Stop retains the encrypted credentials for re-enabling. It does not remove a device from the Tailscale account. The host must return promptly from `Save` and `Changed`, and must call `Close` outside those callbacks.

## Android limits

Android app UIDs can be denied `NETLINK_ROUTE` and `/proc/net`. This breaks Go interface enumeration. The Android build imports Tailscale's [androidbin fallback](https://github.com/tailscale/tailscale/blob/v1.106.8/feature/androidbin/androidbin.go). If interface enumeration fails, it uses UDP route selection to infer the active IPv4 and IPv6 source addresses without sending probe packets. With cgo, Android continues to use Bionic DNS.

The fallback models one interface. It cannot describe every simultaneous Wi-Fi, cellular or other VPN path. With no outbound route, startup retries with delays up to 30 seconds. While enabled, the adapter asks the network monitor to refresh every 30 seconds because the standard [Android polling interval](https://github.com/tailscale/tailscale/blob/v1.106.8/net/netmon/polling.go) assumes native connectivity callbacks. Process suspension, battery restrictions or a separate VPN can still delay or prevent reconnection. There is no background service here.

## Reproduce the checks

Run from `connect/mesh` with the tags above. Go's parent-module wildcard skips this nested module.

```sh
go test ./...
go test -race -count=5 -tags="$tags" ./...
go vet -tags="$tags" ./...
go test -tags="$tags" -run '^$' -bench=BenchmarkResumeAndStop -benchmem -benchtime=5x -count=3 .
```

For a Linux host with unprivileged user namespaces, iproute2 and dummy interfaces, add `-exec=./isolated.sh` to the test commands. The wrapper gives the test process its own loopback and simulated network device without any internet route. Module downloads and compilation precede that step.

The tagged suite runs tsnet using Tailscale's test control server and loopback-only STUN and DERP. It completes synthetic login challenges in memory. It checks credential restore, key expiry and reauthentication, a missing route at startup, rejected destinations, stream I/O, cancellation, repeated close and log redaction. The benchmark measures starting from saved credentials through readiness and shutdown, including local test server work. Its allocation counts include the test infrastructure. It does not measure steady-state mobile memory or battery use.

On Linux amd64 with Go 1.27.5 and an Intel i7-1360P, three isolated five-iteration samples took 19.15, 18.51 and 20.62 ms per resume and stop. They allocated 9.81 to 10.53 MB per iteration across the process. These measurements include the simulated control server.

A Linux pass cannot verify an Android binary, a real account, a particular ACL or direct connectivity across NAT. Check the Actions-built app separately for interactive login, restoring the same device after restart, reauthentication, Wi-Fi to cellular handoff, airplane-mode recovery and disabling during a transfer.
