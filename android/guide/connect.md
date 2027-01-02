# HyprTrack Connect

Skip pairing during setup if you just want to track this phone. Nothing signs in or contacts a connection service in standalone mode.

## Pair a computer

1. Open [HyprTrack Desktop](../../README.md) 2.7.0 or newer and Android 1.4.0 or newer. Use the same trusted Wi-Fi, a hotspot or an existing system Tailscale connection. Guest network isolation or a firewall can block local connections.
2. On your computer choose **Settings → Devices → Pair a phone**. The first time, this enables local sharing and shows a QR code. Linux needs an unlocked desktop keyring.
3. On Android open **Settings → Connected devices → Scan desktop QR code** or use the scanner during setup. For camera-free pairing choose **Copy pairing code** on desktop, transfer it privately and choose **Paste pairing code** on Android. The code contains the same invitation as the QR. Clear any clipboard history afterward. Check the computer’s name and tap **Enable local sharing and pair**. If sharing is already on, choose **Pair**. Check the phone name and choose **Confirm phone** on your computer. Codes expire after two minutes or one use.
4. Keep HyprTrack open through pairing. Choose the laptop above a report to see its activity, or tap **Combined** to see both devices. If several computers are online, choose one first, then tap **Phone +** and its name.

To reconnect automatically when you sign in, enable **Start sharing at login** in desktop Settings → Devices. Approved phones can request reports after you close the window, while the computer is locked or while its lid is closed if it stays awake. Sleep stops access. HyprTrack does not keep the computer awake. Android 1.5.1 keeps sharing in the background by default for active pairings. **Disconnect** pauses a pairing. **Revoke** requires a new invitation. **Off** shuts down connections and retains encrypted pairing settings.

## Read a combined day

On **Today**, the big number counts each minute once. If you used a laptop for 8 hours, a phone for 3 hours and both for 1 of those hours, the total is 10 hours. The smaller device totals still show all 8 and 3 hours. Tap a bar to see how much of that hour was phone only, both or desktop only. **Reset** brings back the full breakdown. Change the date range for a longer view. Connected reports cover up to 366 days at a time. For longer ranges, select **This phone** or compare one year at a time.

**Insights** splits your time into **Phone only**, **Both** and **Desktop only**. Tap a bar or drag across the chart to read an hour or a day. Each app’s percentage refers to screen time on the device named beside it. If either device lacks the intervals needed to check overlap, you’ll see device totals without a combined estimate.

With **Focus** enabled, select one day and open **Combined → Insights → Compare sessions**. The option appears for long desktop sessions when both devices have detail. It measures phone time during stretches of at least 15 minutes in one desktop app. Only stretches covered in full by phone history count. These are activity records. The desktop timer doesn’t share its history.

The comparison requests that day's desktop app timeline only when you open it. Android also checks whether the screen turned on during those sessions. A screen wake can happen without a pickup. If Android’s event log no longer matches your hourly counts, the comparison omits the wake count. Exact wake times stay in memory on the phone for the calculation.

**Dataflow** adds bytes, even during simultaneous use. Paired reports use decimal units on both screens. One GB is 1,000 MB. HyprTrack adds the original byte counts before rounding. It shows how many days each device reported, flags partial totals and distinguishes zero traffic from a missing reading. Choose **This phone** for Wi-Fi and mobile totals. The desktop does not label traffic by those categories.

For **Wrapped**, select **Combined** above the story. When every day has matching detail, calendar comparisons and the exported chart use the same combined time as Today. Otherwise the story labels the sum as device time. An app can be active on both screens. App shares and yearly hour rankings use device time.

## Inspect an hour or a session

Open **Today → All apps**, select your computer and choose **Timeline**. HyprTrack requests sessions for that date only. In a combined view each entry says Phone or Desktop. Tap a session to see that app's activity for the day. If a device has already summarized a date, its individual sessions are unavailable.

Desktop reports refresh while visible even if you skipped Android Usage Access. Tap **Refresh report** to recheck an older date. On the desktop, the same selector follows you through **Overview**, **Insights**, **Applications**, **Dataflow** and **Activity**. Activity loads individual sessions for the selected day on demand.

## Away from home

* **Local network** works on a shared private IPv4 network or over an existing system Tailscale tunnel. Both devices must be able to reach each other. On a tailnet, open the Tailscale app on each device and check that both are connected. Allow the phone to reach the desktop’s tunnel address on TCP 47821. If the port is busy, the invitation carries a temporary port. There is no second sign-in inside HyprTrack. Tunnel traffic can use mobile data and a relay. HyprTrack does not contact its signaling service in this mode.
* When upgrading from embedded Tailscale, the local route stays enabled. The old embedded client no longer starts. Keep the system VPN running. If your previous pairing has only a Wi-Fi address, reconnect on Wi-Fi once to learn the new address or pair again with a fresh code. The tunnel needs an IPv4 address in the shared 100.64.0.0/10 range. In Android Tailscale settings, check App split tunneling. Include HyprTrack if you use an allowlist.
* **Direct internet** requires both builds to use the same approved signaling origin. It is unavailable in builds without one. The [WebRTC adapter](../connect/direct/README.md) tries relayed WebRTC through Cloudflare TURN, then direct WebRTC and finally an encrypted WebSocket tunnel. LAN still comes first. [Worker setup](../signaling/README.md) describes rate limits and what the provider can see. Both peers need the new transport to use TURN. Older clients keep direct WebRTC and the WebSocket fallback.
* If pairing fails, check that both apps use the same mode and both clocks are correct. On guest Wi-Fi, clients may be isolated even with the same network name. Use a hotspot or Direct internet on both devices. Keep HyprTrack open on Android through desktop approval. An expired or declined code cannot be reused.

## Ownership and wire format

An expiring invitation carries a certificate fingerprint, an ephemeral challenge and route information. It contains no reusable private keys. A pinned, mutually authenticated TLS 1.3 connection identifies each peer. The desktop must approve a new identity. The engine negotiates protocol 1, uses framed requests with cancellation and limits responses. Analytics bodies are JSON inside binary frames, with DEFLATE only for sufficiently large replies that shrink. The body is not Protobuf. The [source](../connect/engine/frame.go) defines the limits. Different protocol versions require compatible app updates.

Android encrypts the device settings with a Keystore-backed AES-GCM key in app-private, backup-excluded storage. The desktop uses its system keyring. Analytics do not enter that settings file. Queries read local data and send only the requested period. Daily breakdowns include up to 12 apps and 10 network entries, with remaining totals grouped as Other. Remote rankings across many days can therefore be incomplete. The phone’s own history uses its full app breakdown.

**Combined screen time** merges absolute activity intervals and counts the union once. Android checks each day against the two summaries in the phone’s time zone. For periods over 31 days, the phone requests intervals in groups of at most 20 days to [avoid repeatedly scanning a whole year](../../connect/reports/benchmark.md). If history was summarized, the reported intervals disagree with the totals, or the clocks differ materially, the dashboard withholds the combined duration and overlap. Screen time measures recorded activity. It can include periods when a screen was left on. Two devices with a shared clock error cannot establish absolute accuracy.

**Wrapped** uses the first page of a long report to check whether the desktop can send just daily download and upload totals on later pages. Screen time and app rankings stay intact. Older desktop builds send the full report throughout. Dataflow always requests the per-app network breakdown.

When histories differ, combined screen time and overlap cover only dates with verified sessions on both devices. Phone and desktop totals still include all their respective days. Changing pages can reuse a recent report. A manual refresh still requests new readings. Each separate run of shared dates can require another pair of interval reads.

## Background sync

On Android 1.5.1, **Settings → Connection preferences → Background sync** starts on for active pairings. Paired desktops can request reports even while another app is open or the phone is locked. Allow notifications to see **Stop sync** in the notification shade. Turning the switch off returns to sharing only while HyprTrack is visible. Turning sharing off or disconnecting the last active pairing stops the service.

While the app is hidden, the phone checks for an eligible report after one minute and about every 30 minutes after that. It refreshes at most one saved range ending today, for a connected desktop, when that report is at least 30 minutes old. Open a report for the new date after midnight. The phone keeps the last complete comparison if a refresh fails. It does not transfer your entire database. Desktop sharing can answer without a window, and the desktop dashboard reads from the phone when you open it.

HyprTrack does not request a wake lock for sharing. Android can delay or stop background work, especially during sleep or battery saver. It tries to resume after boot or an update. If you force-stop HyprTrack, open it again. Both devices need a working connection for fresh data.

## When a device goes offline

The last completed comparison stays on screen. **Offline** shows when that report was successfully read, in the viewer’s local time. A frozen comparison keeps both readings together. Local tracking continues independently. Select **This desktop** or **This phone** for fresh local totals. Detection is not immediate if a network silently drops packets.

Desktop 2.8 and Android 1.5 keep up to six encrypted report summaries for up to seven days, keyed by device, source, dates and time zone. Android caches ranges of up to 31 days. Desktop offers Today, 7 days and 30 days. Open the range while connected first. Unopened dates, fresh timeline details and Wrapped may need a live peer. This is not a backup. Off, Disconnect and Revoke clear affected reports on the viewing device. Android uses a separate Keystore key and excludes snapshots from backup. Desktop uses a non-exportable browser key and IndexedDB in the app profile. Anyone controlling the unlocked profile can still read reports. Storage failure leaves only the in-memory copy. Revoking on another device stops new requests but cannot remotely erase a report already received.

Shared reports do not enter the local activity database, widgets or automatic exports. Screenshots, copied pairing codes and deliberate Wrapped exports can outlive the app. Android now allows screen capture and app previews by default. Enable **Settings → Appearance → Hide screen previews** to block screenshots and mirroring of the main activity.

## Refreshes

The official builds use `https://hyprtrack-connect.vidyoyo.workers.dev` for Direct internet. Cloudflare receives the upgrade IP, room identifiers and timing. The service checks signatures, applies rate limits and discards expired connections. It has no activity database. Only the Worker needs the TURN key. The clients receive temporary credentials after the host approves the connection. Local-only mode does not contact the Worker.

During a live session each side can send an opaque content validator for the page already on screen. If only the clock changed, the sender returns the current time and an unchanged flag. The receiver keeps bounded pages in memory and drops them when the view closes or the peer goes offline. This saves network bytes. The device serving the report still computes the page before comparing it. No application icons are transferred.

## How much data does sharing use?

Dataflow totals describe all measured app traffic on the devices. They do **not** measure the cost of sharing a dashboard. HyprTrack requests reports, never the entire history database. Opening a previously unloaded range, changing source, reconnecting, viewing sessions or refreshing a changed report can transfer more data.

If today's totals change while a comparison loads, Android 1.5.1 can request today's desktop summary and interval pages once more. Desktop 2.8.1 checks its own day locally on a multi-day report. If the readings still disagree, it can retry the range once, including the phone requests. The figures below exclude these retries. Opening an already saved report while offline uses no report traffic.

These are two runs of [the traffic test](../../connect/reports/traffic_test.go) with a synthetic 40 MiB desktop fixture, in bytes at the phone end of the encrypted stream. Sent and received include requests, framing, compression and TLS records. The Combined rows include the summary and all overlap pages. In this example the desktop answers and the phone computes its own half locally.

| Operation | Phone sent | Phone received | Total | Unchanged refresh |
| --- | ---: | ---: | ---: | ---: |
| Pair once | 2,160 | 1,930 | 4,090 | — |
| Desktop only, 1 day | 136 | 1,250 | 1,386 | 254 |
| Combined, 1 day | 278 | 2,941 | 3,219 | 514 |
| Combined, 7 days | 282 | 4,733 | 5,015 | 518 |
| Combined, 30 days | 427 | 18,045–18,049 | 18,472–18,476 | 781 |
| Named sessions, 1 day | 132 | 3,710–3,711 | 3,842–3,843 | — |

### When the desktop reads the phone

We also paired the signed Android 1.4.0 app on an Android 15 emulator with a Linux test desktop over the emulator’s local network. The desktop requested one completed day with 62 sessions twice. The totals below were the same in both runs. This time we counted bytes at the desktop end. The phone’s uploads appear under **Desktop received**.

| Operation | Desktop sent | Desktop received | Total | Unchanged refresh |
| --- | ---: | ---: | ---: | ---: |
| Pair once | 1,924 | 2,106 | 4,030 | — |
| Phone only, 1 day | 136 | 1,643 | 1,779 | 254 |
| Combined, 1 day | 278 | 3,699 | 3,977 | 514 |
| Named sessions, 1 day | 132 | 1,072 | 1,204 | — |

Combined already includes the phone summary. Opening Activity can request the named sessions separately. If both screens opened the one-day examples above, the two Combined reads would use 7,196 bytes in all, then 1,028 bytes per unchanged refresh across both screens. Counting the same packet at the sender and receiver would double those figures.

### While connected

In a 95.1-second idle test with Android 1.5.1 in the background on a physical Android 16 phone, the app used 0.11 CPU seconds (about 0.12% of one core). The Linux TCP socket recorded 124 bytes acknowledged and 124 received over an established Tailscale connection. This sample excludes report refreshes, connection setup, IP and tunnel overhead, and CPU time in Tailscale. It does not predict daily battery drain. A changed 30-day report can cost much more than an idle connection. A scheduled check starts without the foreground view’s page validators, so use the full report column when estimating usage.

The two peers each send a ping every 45 seconds and answer the other peer. Four 9-byte frames plus TLS records cost about 124 bytes per cycle, or about 10 KB per hour on an established local connection. For the phone reading the synthetic desktop, 60 unchanged one-day Combined refreshes plus those heartbeats work out to roughly 41 KB in an hour. If every refresh instead resends the full example, budget roughly 204 KB for that hour. This excludes initial pairing and separate session requests. Both screens can request reports independently, so count both if both are refreshing. An offline snapshot needs no new report bytes, but the connection service may still try to reconnect.

These figures are **not a cap or carrier estimate**. App names, day length, number of sessions and changing pages affect the size. Android responses differ from the synthetic desktop provider. The figures exclude IP and TCP headers, retransmissions, discovery, system VPN traffic, signaling, NAT traversal, TURN, WebRTC and WebSocket overhead. Relays and reconnects can add traffic even with no report open. Use Android’s per-app network settings to check actual usage, including any VPN app. Choose Off on both devices to stop Connect.

To reproduce on Linux with Go and Python, from the repository root run the following command. The fixture uses disposable data and loopback only.

```sh
cd connect
HYPRTRACK_TRAFFIC_FIXTURE=1 go test ./reports -run '^TestReportTraffic$' -v -count=2
```
