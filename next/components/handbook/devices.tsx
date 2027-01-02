import Link from "next/link";
import { ANDROID_FILES, ANDROID_RELEASE, ANDROID_VERSION, REPO } from "@/lib/site";
import { Section } from "./blocks";

export function Android() {
  return <>
    <Section id="install" number="01" title="Install the app">
      <p>Use Android 10 or newer. The same signed APK works on ARM64, ARMv7 and x86-64. Your phone can track a day offline without a laptop or an account.</p>
      <nav className="handbook-links" aria-label="Android downloads">
        <a href={ANDROID_FILES[0].path}>Download Android {ANDROID_VERSION}</a>
        <a href={ANDROID_FILES[1].path}>APK checksum</a>
        <a href={ANDROID_RELEASE}>Release notes</a>
      </nav>
      <p>Compare the file’s SHA-256 with the checksum before opening it. If Android asks, allow installation from the app you used to open the file. You can switch that permission off again after installation.</p>
    </Section>
    <Section id="track" number="02" title="Check your first session">
      <ol>
        <li>Choose <strong>Allow Usage Access</strong>. In Android Settings select HyprTrack, grant access and return.</li>
        <li>Choose <strong>Skip for now</strong> to keep tracking on this phone alone. You can <Link href="/docs/connect">pair your desktop</Link> later.</li>
        <li>Use an app for a few minutes, then open <strong>Today</strong> and tap the bar for that hour. If the report still asks for access, check <strong>Settings → Permissions</strong>.</li>
      </ol>
      <p>The four tabs are <strong>Today</strong>, <strong>Insights</strong>, <strong>Dataflow</strong> and <strong>Settings</strong>. Open <strong>Today → All apps</strong> to see Activity, where you can browse individual apps and your timeline.</p>
      <p>If the app looks black while mirroring, turn off <strong>Settings → Appearance → Hide screen previews</strong>. This also allows screenshots and recent-app previews, including shared reports.</p>
      <p>Android collects usage events. HyprTrack reads them periodically and when you reopen it. After a restart, unlock the phone. If background updates stop, check Android’s battery settings for HyprTrack. Dataflow uses historical Wi-Fi and mobile counters, so recent transfers can appear later.</p>
    </Section>
    <Section id="widgets" number="03" title="Pick a widget or a reminder">
      <p>Open <strong>Settings → Widgets</strong> to choose a design. Add it to your home screen and confirm the launcher prompt. Long-press an existing widget to resize it or edit that copy where your launcher supports it.</p>
      <p>In Android 1.5, open <strong>Settings → Classify apps</strong> to choose Productive, Entertainment, Distracting or Neutral. You can also open the picker from the dashboard.</p>
      <p>Choose an app under <strong>Today → All apps</strong> to set a limit. Enable notifications for reminders. You can keep using the app after a reminder. The focus timer is optional under <strong>Settings → Focus and wellbeing</strong>.</p>
    </Section>
    <Section id="update" number="04" title="Keep your history when updating">
      <p>To fill gaps, choose <strong>Settings → Data export and import → Recover missing days</strong>. Android may keep network usage longer than screen time. A monthly total alone can’t tell HyprTrack when the two devices overlapped. The 30-day check skips saved and deleted days.</p>
      <p>Export a copy first and keep it somewhere private. Install the new signed APK over your current copy. If Android rejects the update, check its version and signer before going further. Uninstalling deletes your local data.</p>
      <p>Skip Clear and Reset when updating. Both actions prevent you from importing days that started before the action in their recorded time zone, including today. An earlier export won’t restore those days.</p>
      <p>Smart storage keeps detailed app sessions for three calendar months and network samples for 30 days. Daily summaries stay on the phone. Read about <a href={`${REPO}/blob/main/android/guide/design.md`}>storage, exports and manufacturer settings</a>.</p>
    </Section>
  </>;
}

export function Connect() {
  return <>
    <Section id="download" number="01" title="Get both devices ready">
      <p>Pairing is built into <Link href="/#download">HyprTrack Desktop</Link> on Linux, Mac and Windows. Install the <Link href="/docs/android">Android app</Link>. With <strong>Local network</strong>, you can use shared Wi-Fi or a hotspot without internet access or a browser. Already on Tailscale? Keep it connected on both devices and choose Local network, even on different Wi-Fi networks. Otherwise, choose <strong>Direct internet</strong> on both devices to pair across networks.</p>
      <p>Each app works on its own. Sharing is off by default. On Linux, unlock your desktop keyring before pairing.</p>
      <p><strong>Already paired in Connect 2.5.0?</strong> Turn off its login option and quit the old app. In HyprTrack Desktop 2.7.0 or later, open <strong>Settings → Devices</strong>. If your phone is listed, keep your pairing and skip the scan. Turn on <strong>Start sharing at login</strong> here if you want it.</p>
    </Section>
    <Section id="pair" number="02" title="Pair with a QR or a code">
      <ol>
        <li>On your computer, open <strong>Settings → Devices → Pair a phone</strong>. The first click turns on local sharing and shows a one-time QR code. You can also reach Devices from <strong>Settings → General → Connect phone</strong>.</li>
        <li>For the camera, open <strong>Settings → Connected devices → Scan desktop QR code</strong> on Android. Without a camera, choose <strong>Copy pairing code</strong> on the computer, transfer it privately and tap <strong>Settings → Connected devices → Paste pairing code</strong> on Android.</li>
        <li>Check the computer’s name. If local sharing is off, tap <strong>Enable local sharing and pair</strong>. If you already chose a connection method, tap <strong>Pair</strong>.</li>
        <li>Back on your computer, check the phone’s name and choose <strong>Confirm phone</strong>. Both devices can now read each other’s reports.</li>
      </ol>
      <p>Both options carry the same private invitation. Clear the code from clipboard history after use. If you don’t recognize a name, cancel. If the code expires after two minutes, choose <strong>Pair a phone</strong> again. Guest networks can prevent devices from reaching each other.</p>
    </Section>
    <Section id="combined" number="03" title="See where time overlaps">
      <p>Android 1.5.1 shares with paired desktops while the phone is locked or another app is open. To share only while the app is visible, turn off <strong>Settings → Connection preferences → Background sync</strong>.</p>
      <p>While hidden, the phone checks about every 30 minutes for one saved report ending today. Open a new range after midnight. Android may delay checks during sleep. Turn the switch off or tap <strong>Stop sync</strong> in the notification to return to foreground sharing.</p>
      <p>On your computer, open <strong>Overview</strong> and choose <strong>This desktop</strong>, your phone’s name or <strong>Combined</strong>. With several phones online, select one first, then choose Desktop + its name.</p>
      <p>On Android, choose your computer or <strong>Combined</strong> above Today. To see individual sessions, open <strong>Today → All apps → Timeline</strong>.</p>
      <p>If you use both screens for the same ten minutes, Combined counts ten minutes. Combined and overlap use only dates with verified sessions on both devices. Each device total includes all its recorded days. Your device choice follows you across Overview, Insights, Applications, Dataflow and Activity. Dataflow adds traffic from both devices, including during overlap.</p>
      <p><strong>Offline</strong> shows the last successful refresh time. Both totals stay at that time until the next successful refresh. Choose <strong>This phone</strong> or <strong>This desktop</strong> for current local activity. Desktop 2.8 and Android 1.5 keep up to six encrypted summaries on this device for up to seven days. If local storage is unavailable, reports stay in memory. Android saves ranges up to 31 days. Desktop saves Today, 7 days and 30 days. Open a range while connected first. Session details and Wrapped may need a live connection.</p>
      <p>Turning sharing off, disconnecting or removing a pairing clears the relevant snapshots on that device. Revoking access elsewhere cannot erase information already received. Android allows screenshots by default. To block capture and mirroring, turn on <strong>Settings → Appearance → Hide screen previews</strong>.</p>
    </Section>
    <Section id="method" number="04" title="Choose how to share">
      <p>Use <strong>Settings → Devices</strong> on desktop and <strong>Settings → Connection preferences</strong> on Android. Choose the same method on both devices. Sharing is opt-in.</p>
      <ul>
        <li><strong>Local network</strong> uses shared Wi-Fi, a hotspot or your existing system Tailscale tunnel. No additional login is needed. On Tailscale, make sure both devices are connected and HyprTrack can use the VPN. On Android check <strong>Tailscale → App split tunneling</strong>. If only selected apps use the VPN, include HyprTrack. The desktop normally listens on TCP 47821 on its tunnel address. If an old pairing only knows your Wi-Fi address, reconnect once on shared Wi-Fi or use a fresh code with Tailscale active.</li>
        <li><strong>Direct internet</strong> uses a signaling service and may relay encrypted traffic. The service can see IP addresses and connection times.</li>
      </ul>
      <p>To resume sharing automatically when you sign in, enable <strong>Start sharing at login</strong>. While the computer is awake, an approved phone can still read reports with the desktop app closed or the screen locked. Sleep pauses access.</p>
      <p>Choose <strong>Off</strong> to stop sharing and keep your pairings. Choose <strong>Revoke</strong> to permanently remove a pairing. To share with that device again, use a new code.</p>
      <h3>How much data does sharing use?</h3>
      <p>Dataflow measures app traffic. The cost of exchanging reports is separate from the totals shown. In our synthetic test, the phone sent and received about 4.1 KB to pair. The first Combined read used 3.2 KB for one day, 5.0 KB for a week and 18.5 KB for 30 days. Unchanged refreshes used 514, 518 and 781 bytes respectively.</p>
      <p>In the other direction, our desktop read a day with 62 sessions from an Android 15 emulator. Combined used 3,977 bytes, then 514 bytes on an unchanged refresh. Opening the timeline added 1,204 bytes.</p>
      <p>In a 95-second idle test on Android 16, background sharing used 0.11 CPU seconds and exchanged 248 bytes over an established connection. That excludes refreshes and VPN overhead. Budget for a full report on each scheduled refresh.</p>
      <p>Refreshing one daily report every minute, including connection checks, would use about 41 KB per hour if unchanged or about 204 KB if the full example were sent each time. Opening sessions, changing dates or refreshing on both devices adds traffic. If the recorder updates mid-report, Android may request today again. Desktop checks its own day locally and may retry the range once. The examples exclude retries. These examples include TLS but exclude IP, VPN, relay and reconnection overhead. Tailscale and Direct internet can use mobile data. <a href={REPO + "/blob/main/android/guide/connect.md#how-much-data-does-sharing-use"}>See the byte counts and test method</a>.</p>
    </Section>
  </>;
}
