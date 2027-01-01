import Link from "next/link";
import { ANDROID_FILES, ANDROID_RELEASE, ANDROID_VERSION, CONNECT_FILES, CONNECT_VERSION, REPO } from "@/lib/site";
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
        <li>Choose <strong>Skip for now</strong> to keep tracking on this phone alone. You can <Link href="/docs/connect">pair a laptop</Link> later.</li>
        <li>Use an app for a few minutes, then open <strong>Today</strong> and tap the bar for that hour. If the report still asks for access, check <strong>Settings → Permissions</strong>.</li>
      </ol>
      <p>Android collects usage events. HyprTrack reads them periodically and when you reopen it. After a restart, unlock the phone. If background updates stop, check Android’s battery settings for HyprTrack. Dataflow uses historical Wi-Fi and mobile counters, so recent transfers can appear later.</p>
    </Section>
    <Section id="widgets" number="03" title="Pick a widget or a reminder">
      <p>Open <strong>Settings → Widgets</strong> to choose a design. Add it to your home screen and confirm the launcher prompt. Long-press an existing widget to resize it or edit that copy where your launcher supports it.</p>
      <p>Choose an app in <strong>Activity</strong> to set a limit. Enable notifications for reminders. You can keep using the app after a reminder. The focus timer is optional under <strong>Settings → Focus and wellbeing</strong>.</p>
    </Section>
    <Section id="update" number="04" title="Keep your history when updating">
      <p>Export a copy first and keep it somewhere private. Install the new signed APK over your current copy. If Android rejects the update, check its version and signer before going further. Uninstalling deletes your local data.</p>
      <p>Smart storage keeps detailed app sessions for three calendar months and network samples for 30 days. Daily summaries stay on the phone. Read about <a href={`${REPO}/blob/main/android/guide/design.md`}>storage, exports and manufacturer settings</a>.</p>
    </Section>
  </>;
}

export function Connect() {
  return <>
    <Section id="download" number="01" title="Get Connect for the computer">
      <p>Install the <Link href="/#download">desktop app</Link> and the <Link href="/docs/android">Android app</Link>. Keep the desktop recorder running. For shared reports, download the separate Connect {CONNECT_VERSION} companion on your computer.</p>
      <nav className="handbook-links" aria-label="Desktop companion downloads">
        {CONNECT_FILES.map(item => <a key={item.path} href={item.path}>{item.label}</a>)}
      </nav>
      <p>Verify the archive’s SHA-256 against the checksums. The Windows and Mac companions have no publisher signature or Apple notarization. Your operating system may prevent them from opening.</p>
      <p>Extract the archive to a folder you’ll keep. Run <code>hyprtrack-connect.exe</code> on Windows or <code>./hyprtrack-connect open</code> from that folder on Linux or Mac. Connect opens its controls in your browser. On Linux, unlock your desktop keyring first.</p>
    </Section>
    <Section id="method" number="02" title="Choose how to connect">
      <p>On Android, open <strong>Settings → Connection preferences</strong>. Choose the same method on your computer.</p>
      <ul>
        <li><strong>Off</strong> stops sharing and keeps the pairing for later.</li>
        <li><strong>Local network only</strong> works on the same private IPv4 network without internet. Guest networks can block communication.</li>
        <li><strong>Embedded Tailscale</strong> lets you sign in on both devices using your existing tailnet.</li>
        <li><strong>Direct internet</strong> uses a signaling service and can relay encrypted traffic if a direct connection fails. <a href={`${REPO}/blob/main/android/guide/connect.md`}>See what connection services can observe</a>.</li>
      </ul>
    </Section>
    <Section id="pair" number="03" title="Scan once, then confirm twice">
      <ol>
        <li>On your computer, select <strong>Pair a phone</strong>. Keep the code private. It expires after two minutes.</li>
        <li>On Android, open <strong>Settings → Connected devices → Scan desktop QR code</strong>. Allow camera access, check the computer’s name and confirm.</li>
        <li>Check the phone name on the computer and confirm there too. If either name is unfamiliar, cancel and start again with a new code.</li>
      </ol>
    </Section>
    <Section id="combined" number="04" title="See where time overlaps">
      <p>Keep HyprTrack visible on the phone. Tap <strong>Combined</strong> above Today or open <strong>View activity → Combined</strong> in Connect. A minute spent on both devices counts once. When a day lacks detailed sessions, you’ll see separate totals instead.</p>
      <p>Each device keeps its own history. Remote reports disappear on disconnect. An approved phone can read reports while a computer is awake and locked. Sleep stops access. To stop sharing temporarily use <strong>Disconnect</strong>. To require a new code, choose <strong>Revoke</strong>.</p>
    </Section>
  </>;
}
