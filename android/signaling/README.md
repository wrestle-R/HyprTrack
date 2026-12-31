# HyprTrack signaling

[worker.mjs](worker.mjs) is the complete Worker. It authenticates signaling and coordinates [Direct internet](../connect/direct/README.md). If direct ICE fails, a separate pair of WebSockets in the same Durable Object can carry the engine's encrypted stream. There is no account service or analytics endpoint.

## Run the local tests

Use Node 22.19 or later, Go 1.27.4 or later and a C compiler for Go's race detector on a supported host. From the repository root, run

```sh
cd signaling
npm ci --no-audit --no-fund
npm test
npm run test:peers
```

The last command runs `go test -race -count=1 -tags integration ./...` in `connect/direct`. The tests launch and dispose of workerd on loopback. They disable outbound Worker requests, Cloudflare metadata lookup, external STUN and LAN discovery. Dependency installation may need the package registries. No Cloudflare account, environment file, Android build or real data is needed.

The Worker tests exercise signed challenge replay, expiry, hibernation, malformed frames, quotas, relay admission and backpressure. The Go tests inspect actual selected ICE pairs. They try a direct path, block direct candidates to force local TURN and repeat with the normal Worker fallback. The TURN test passes random credentials over stdin to a test-only Worker subclass. It expires them after a minute, permits only loopback peers and checks for a synthetic plaintext marker in TURN traffic. Engine tests exercise the certificate pin, desktop approval, queries in both directions, restoration after restarting the phone client and revocation.

## Provisioning contract

Deployment is separate from these tests. Use a **Workers Free** account with hard free-plan limits. Verify the plan and available quotas before enabling a public route. The Worker cannot inspect the account's billing plan. A paid account can incur charges even with application rate limits. [Workers limits](https://developers.cloudflare.com/workers/platform/limits/) and [Durable Objects pricing](https://developers.cloudflare.com/durable-objects/platform/pricing/) describe the separate allowances. Quota exhaustion can interrupt connections.

[wrangler.jsonc](wrangler.jsonc) defines the configuration and disables public routes, preview URLs and Worker observability by default. A separately authorized operator needs the following configuration.

- Use a module Worker with compatibility date `2026-06-01`. The sole ES module is `worker.mjs`, exporting the default fetch handler and named class `Room`. Check the upload artifact with `node --check worker.mjs`. No transpilation, bundle step, dependencies, tests or secret files belong in the upload. For a multipart upload set `main_module` to `worker.mjs` and send that one file as `application/javascript+module`.
- Bind `ROOMS` to a SQLite-backed Durable Object class named `Room`. The first migration adds it under `new_sqlite_classes` at tag `v1`. Preserve the existing namespace on subsequent versions. The implementation uses WebSocket hibernation attachments and an expiry alarm. It writes no application rows.
- Bind `UPGRADES` to the [Workers Rate Limiting API](https://developers.cloudflare.com/workers/runtime-apis/bindings/rate-limit/) with a dedicated namespace, configured as `61001`, limit 60 per 60 seconds. Check namespace availability in the target account. Missing bindings fail closed. There are no required secrets.
- Expose WSS on the approved HTTPS origin at `/v1` only after authorization. Use the same origin in both clients. The Worker expects Cloudflare's connecting-IP header and accepts native WebSocket upgrades only. Keep content logging, tracing and request capture disabled.

## Privacy and limits

The Worker can see IP addresses, room and per-room guest public keys, connection timing, message sizes, transport choice and encrypted signaling. A room key can link sessions for the same desktop. Cloudflare STUN sees the source address and port. Direct peers learn each other's ICE candidates. A relay can observe timing and encrypted traffic volume. Provider infrastructure may retain network metadata independently of application settings.

The Worker stores no analytics, private device keys or QR nonces. Only active socket state and rate counters survive hibernation. A 10-second signing challenge is single use. Signaling sessions expire after 25 seconds, and the desktop renews its listener after an hour. A completed direct offer and answer permits one fallback attempt within 40 seconds. Each listener accepts up to 120 control frames per minute. A pair can start eight approved exchanges per minute, including at most two fallback attempts. The Worker caps each room at 12 sockets and checks upgrade rates per IP and room at the edge. Edge rate counters are approximate. Resource limits reduce abuse but cannot prevent a distributed client from exhausting a free quota.

The WebSocket fallback signs a fresh desktop attachment and proves possession of the device-only secret in both directions. Pinned application TLS remains mandatory. Each direction allows four unacknowledged 16 KiB chunks, 8 MiB of payload and 2,048 total frames including acknowledgments. Each tunnel lasts at most five minutes. Hitting a limit closes the stream and the engine can reconnect. No payload is written to storage or logs.

## Managed TURN stays disabled

[Cloudflare Realtime pricing](https://developers.cloudflare.com/realtime/sfu/platform/pricing/) lists a shared monthly allowance of 1,000 GB across SFU and TURN, then $0.05 per GB of egress. The [TURN FAQ](https://developers.cloudflare.com/realtime/turn/faq/) describes free STUN and the traffic counted for TURN. Short leases and rate limits cannot bound billed bytes.

The checked-in policy refuses managed TURN even if credentials exist. There is no configuration switch to bypass it. Only reconsider this after verifying a provider-enforced zero-cost stop for the entire account. The dormant broker implementation follows [Cloudflare's credential API](https://developers.cloudflare.com/realtime/turn/generate-credentials/). It would require encrypted Worker secrets named `TURN_KEY_ID` and `TURN_KEY_API_TOKEN` and request 300-second credentials separately for each device. Never ship those secrets in either client or a QR. Neither live provisioning nor public-network connectivity is covered by the local tests.
