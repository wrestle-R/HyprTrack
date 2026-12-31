# Direct internet

This Go module supplies the optional Direct transport for HyprTrack Connect. It returns ordered byte streams to the [Connect engine](../engine), which verifies device certificates over TLS 1.3 and owns QR approval, reconnect and revocation.

The mobile build includes the adapter with the `direct` build tag, or `mesh,direct` for both remote adapters. Set the same public origin for each build using the Go linker argument below. Replace the example origin with the approved Worker origin.

```sh
-ldflags '-X github.com/wrestle-R/HyprTrack/android/connect/direct.SignalURL=https://signaling.example.invalid'
```

Without an HTTPS origin, `Start` returns `ErrUnconfigured` before accessing the network. Enabling the transport opens a desktop listener over WSS. The phone dials on demand and has no background signaling listener. A QR carries a public room key as its remote address. It cannot select a server URL. The engine stores the desktop's signing seed through its secure settings callback.

## Connection order

1. The engine tries the LAN first. A remote dial needs the active QR nonce or a saved per-pair secret derived from the pinned TLS session. Plain `Dial` is disabled.
2. Both devices derive a room-specific Ed25519 signing key and a separate AES-GCM signaling key with HKDF-SHA256. The Worker verifies a fresh signed challenge. The desktop checks the guest key against the current set of invites and authorized devices. Both peers contribute random nonces to bind encrypted SDP to this session and direction.
3. When both peers and the Worker support TURN, the phone signs a fresh `turn` request. The Worker checks the host approval and reserves one pair of short-lived credentials. The ICE policy on both peers requires relay candidates. The client only accepts the configured Cloudflare addresses.
4. Older clients, unavailable TURN, quota refusal or a failed relay ICE negotiation use direct WebRTC with Cloudflare STUN. After a completed offer and answer, a failed direct ICE check allows one fresh `relay` request for a bounded WebSocket tunnel. Each end must verify a new encrypted proof. All three routes carry the same pinned TLS session protocol.

The phone allows 12 seconds for TURN and 15 seconds for direct ICE within a 40-second dial timeout. Invalid proof, rejection or a failed certificate check ends the attempt. Cancellation closes pending requests. The engine shuts down established streams when it disables the mode.

## Checks

From this directory, `go test ./...` exercises validation, expiry-related session binding, tampering and relay URL restrictions. Run the [local signaling and network tests](../../signaling/README.md) for the full path through workerd, TLS, the Connect engine and a disposable TURN server. The tests use loopback and synthetic data. They do not establish connectivity on a carrier network or measure device battery impact.
