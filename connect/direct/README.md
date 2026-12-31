# Direct internet

This Go module supplies the optional Direct transport for HyprTrack Connect. It returns ordered byte streams to the [Connect engine](../engine), which verifies device certificates over TLS 1.3 and owns QR approval, reconnect and revocation.

The mobile build includes the adapter with the `direct` build tag, or `mesh,direct` for both remote adapters. Set the same public origin for each build using the Go linker argument below. Replace the example origin with the approved Worker origin.

```sh
-ldflags '-X github.com/wrestle-R/HyprTrack-Android/connect/direct.SignalURL=https://signaling.example.invalid'
```

Without an HTTPS origin, `Start` returns `ErrUnconfigured` before accessing the network. Enabling the transport opens a desktop listener over WSS. The phone dials on demand and has no background signaling listener. A QR carries a public room key as its remote address. It cannot select a server URL. The engine stores the desktop's signing seed through its secure settings callback.

## Connection order

1. The engine tries the LAN first. A remote dial needs the active QR nonce or a saved per-pair secret derived from the pinned TLS session. Plain `Dial` is disabled.
2. Both devices derive a room-specific Ed25519 signing key and a separate AES-GCM signaling key with HKDF-SHA256. The Worker verifies a fresh signed challenge. The desktop checks the guest key against the current set of invites and authorized devices. Both peers contribute random nonces to bind encrypted SDP to this session and direction.
3. Pion gathers ICE candidates using Cloudflare STUN. The peers negotiate a reliable ordered WebRTC DataChannel over DTLS. The adapter fragments writes at 16 KiB and preserves unread bytes for TLS.
4. If authenticated ICE negotiation fails, a second signed exchange requests a relay. The included Worker returns a bounded WebSocket tunnel. Each end checks a fresh encrypted proof from the other before giving the stream to the engine. The engine still requires pinned TLS. A disposable test broker also exercises relay-only ICE with Pion TURN.

The direct connection budget is 15 seconds within a 40-second overall dial timeout. A failed signature, invalid SDP envelope or rejected credential stops the dial. Cancellation closes pending requests. Established streams belong to the transport until the engine closes them or disables the mode.

## Checks

From this directory, `go test ./...` exercises validation, expiry-related session binding, tampering and relay URL restrictions. Run the [local signaling and network tests](../../signaling/README.md) for the full path through workerd, TLS, the Connect engine and a disposable TURN server. The tests use loopback and synthetic data. They do not establish connectivity on a carrier network or measure device battery impact.
