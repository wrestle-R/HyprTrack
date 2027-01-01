# HyprTrack Connect

Skip pairing during setup if you just want to track this phone. Nothing signs in or contacts a connection service in standalone mode.

## Pair a computer

1. Install HyprTrack Desktop, then [download the companion](https://gethyprtrack.vercel.app/docs/connect#download) for your computer. Check the archive against its checksum, extract it and [open Connect](../../connect/OPERATIONS.md#open-and-pair). It runs separately from the desktop dashboard.
2. Choose **Local network only** in Connect and in **Settings → Connection preferences** on Android. Choose **Pair a phone** on your computer. Both devices need the same trusted private IPv4 network. A guest network or firewall can block this. Do not forward a port.
3. On Android, open **Settings → Connected devices → Scan desktop QR code**. Allow camera access, verify the computer’s name and tap **Pair**. Check the phone name before approving it on your desktop. Every attempt needs a fresh code after two minutes or a rejection.
4. Keep HyprTrack open on your phone. Choose the laptop above a report to see its activity, or tap **Combined** to see both devices. If several computers are online, choose one first, then tap **Phone +** and its name.

The desktop companion can run at login. The main dashboard can close. An approved phone can still request reports while the computer is locked or its lid is closed if it stays awake. Sleep stops access. Connect does not keep the computer awake. Android only serves phone analytics while HyprTrack is visible. **Disconnect** pauses a pairing. **Revoke** requires a new QR code. **Off** shuts down connections and retains encrypted pairing settings.

## Read a combined day

On **Today**, the big number counts each minute once. If you used a laptop for 8 hours, a phone for 3 hours and both for 1 of those hours, the total is 10 hours. The smaller device totals still show all 8 and 3 hours. Tap a bar to see how much of that hour was phone only, both or desktop only. **Reset** brings back the full breakdown. Change the date range for a longer view. Connected reports cover up to 366 days at a time. For longer ranges, select **This phone** or compare one year at a time.

**Insights** splits your time into **Phone only**, **Both** and **Desktop only**. Tap a bar or drag across the chart to read an hour or a day. Each app’s percentage refers to screen time on the device named beside it. If either device lacks the intervals needed to check overlap, you’ll see device totals without a combined estimate.

With **Focus** enabled, select one day and open **Combined → Insights → Compare sessions**. The option appears for long desktop sessions when both devices have detail. It measures phone time during stretches of at least 15 minutes in one desktop app. Only stretches covered in full by phone history count. These are activity records. The desktop timer doesn’t share its history.

The comparison requests that day's desktop app timeline only when you open it. Android also checks whether the screen turned on during those sessions. A screen wake can happen without a pickup. If Android’s event log no longer matches your hourly counts, the comparison omits the wake count. Exact wake times stay in memory on the phone for the calculation.

**Dataflow** adds bytes, even during simultaneous use. Paired reports use decimal units on both screens. One GB is 1,000 MB. HyprTrack adds the original byte counts before rounding. It shows how many days each device reported, flags partial totals and distinguishes zero traffic from a missing reading. Choose **This phone** for Wi-Fi and mobile totals. The desktop does not label traffic by those categories.

For **Wrapped**, select **Combined** above the story. When every day has matching detail, calendar comparisons and the exported chart use the same combined time as Today. Otherwise the story labels the sum as device time. An app can be active on both screens. App shares and yearly hour rankings use device time.

## Inspect an hour or a session

Select the computer in **Activity**, then open **Timeline**. HyprTrack requests sessions for that date only. In a combined view each entry says Phone or Desktop. Tap a session to see that app's activity for the day. If a device has already summarized a date, its individual sessions are unavailable.

Desktop reports refresh while visible even if you skipped Android Usage Access. Tap **Refresh report** to recheck an older date. Session lists and app names stay in memory and disappear when you disconnect or leave the report.

## Away from home

* **Embedded Tailscale** uses [tsnet](https://tailscale.com/docs/features/tsnet) for this app's traffic. Select the method on both devices, sign in through the browser and approve the nodes on the same tailnet. The tailnet must permit phone access to the desktop on TCP 47159. Reopen HyprTrack after signing in. Use a new QR code if you re-enroll the desktop. Tailscale sees the node identities and connection metadata. Removing an enrolled node from the tailnet is separate from unpairing. See [adapter limits and tests](../connect/mesh/NOTES.md).
* **Direct internet** requires both builds to use the same approved signaling origin. It is unavailable in builds without one. The [WebRTC adapter](../connect/direct/README.md) tries relayed WebRTC through Cloudflare TURN, then direct WebRTC and finally an encrypted WebSocket tunnel. LAN still comes first. [Worker setup](../signaling/README.md) describes rate limits and what the provider can see. Both peers need the new transport to use TURN. Older clients keep direct WebRTC and the WebSocket fallback.
* **Local network only** never uses either remote service. The phone dials the private address from the invitation or a previously approved endpoint. The engine uses local discovery to recover from address changes. Multicast filtering and client isolation can interfere. Both remote modes prefer an authenticated local route when available.

## Ownership and wire format

An expiring invitation carries a certificate fingerprint, an ephemeral challenge and route information. It contains no reusable private keys. A pinned, mutually authenticated TLS 1.3 connection identifies each peer. The desktop must approve a new identity. The engine negotiates protocol 1, uses framed requests with cancellation and limits responses. Analytics bodies are JSON inside binary frames, with DEFLATE only for sufficiently large replies that shrink. The body is not Protobuf. The [source](../connect/engine/frame.go) defines the limits. Different protocol versions require compatible app updates.

Android encrypts the device settings with a Keystore-backed AES-GCM key in app-private, backup-excluded storage. The desktop uses its system keyring. Analytics do not enter that settings file. Queries read local data and send only the requested period. Daily breakdowns include up to 12 apps and 10 network entries, with remaining totals grouped as Other. Remote rankings across many days can therefore be incomplete. The phone’s own history uses its full app breakdown.

**Combined screen time** merges absolute activity intervals and counts the union once. Android checks each day against the two summaries in the phone’s time zone. For periods over 31 days, the phone requests intervals in groups of at most 20 days to [avoid repeatedly scanning a whole year](../../connect/reports/benchmark.md). If history was summarized, the reported intervals disagree with the totals, or the clocks differ materially, the dashboard withholds the combined duration and overlap. Screen time measures recorded activity. It can include periods when a screen was left on. Two devices with a shared clock error cannot establish absolute accuracy.

**Wrapped** uses the first page of a long report to check whether the desktop can send just daily download and upload totals on later pages. Screen time and app rankings stay intact. Older companions send the full report throughout. Dataflow always requests the per-app network breakdown.

The phone drops remote reports when the screen leaves composition or the connection ends. A disconnected desktop view falls back to local history. The companion clears its phone report on disconnect. Network failure detection takes time. A deliberate Wrapped export is the exception to live-only viewing. Widgets, automatic exports and local storage never use remote reports.

## Refreshes

The official builds use `https://hyprtrack-connect.vidyoyo.workers.dev` for Direct internet. Cloudflare receives the upgrade IP, room identifiers and timing. The service checks signatures, applies rate limits and discards expired connections. It has no activity database. Only the Worker needs the TURN key. The clients receive temporary credentials after the host approves the connection. Local-only mode does not contact the Worker.

During a live session each side can send an opaque content validator for the page already on screen. If only the clock changed, the sender returns the current time and an unchanged flag. The receiver keeps bounded pages in memory and drops them when the view closes or the peer goes offline. This saves network bytes. The device serving the report still computes the page before comparing it. No application icons are transferred.
