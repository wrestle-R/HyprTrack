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
      <p>Android collects usage events. HyprTrack reads them periodically and when you reopen it. After a restart, unlock the phone. If background updates stop, check Android’s battery settings for HyprTrack. Dataflow uses historical Wi-Fi and mobile counters, so recent transfers can appear later.</p>
    </Section>
    <Section id="widgets" number="03" title="Pick a widget or a reminder">
      <p>Open <strong>Settings → Widgets</strong> to choose a design. Add it to your home screen and confirm the launcher prompt. Long-press an existing widget to resize it or edit that copy where your launcher supports it.</p>
      <p>Choose an app under <strong>Today → All apps</strong> to set a limit. Enable notifications for reminders. You can keep using the app after a reminder. The focus timer is optional under <strong>Settings → Focus and wellbeing</strong>.</p>
    </Section>
    <Section id="update" number="04" title="Keep your history when updating">
      <p>Export a copy first and keep it somewhere private. Install the new signed APK over your current copy. If Android rejects the update, check its version and signer before going further. Uninstalling deletes your local data.</p>
      <p>Skip Clear and Reset when updating. Both actions prevent you from importing days that started before the action in their recorded time zone, including today. An earlier export won’t restore those days.</p>
      <p>Smart storage keeps detailed app sessions for three calendar months and network samples for 30 days. Daily summaries stay on the phone. Read about <a href={`${REPO}/blob/main/android/guide/design.md`}>storage, exports and manufacturer settings</a>.</p>
    </Section>
  </>;
}

export function Connect() {
  return <>
    <Section id="download" number="01" title="Get both devices ready">
      <p>Pairing is built into <Link href="/#download">HyprTrack Desktop</Link> on Linux, Mac and Windows. Install the <Link href="/docs/android">Android app</Link> and join the same private Wi-Fi network or hotspot on both devices. Local pairing works without internet access or a browser.</p>
      <p>Each app works on its own. Sharing is off by default. On Linux, unlock your desktop keyring before pairing.</p>
      <p><strong>Already paired in Connect 2.5.0?</strong> Turn off its login option and quit the old app. In HyprTrack Desktop 2.6.0 or later, open <strong>Settings → Devices</strong>. If your phone is listed, keep your pairing and skip the scan. Turn on <strong>Start sharing at login</strong> here if you want it.</p>
    </Section>
    <Section id="pair" number="02" title="Pair over Wi-Fi">
      <ol>
        <li>On your computer, open <strong>Settings → Devices → Pair a phone</strong>. The first click turns on local Wi-Fi sharing and shows a one-time QR code. You can also reach Devices from <strong>Settings → General → Connect phone</strong>.</li>
        <li>On Android, open <strong>Settings → Connected devices → Scan desktop QR code</strong>. Allow camera access and scan the code on your computer.</li>
        <li>Check the computer’s name. On first use, tap <strong>Enable local sharing and pair</strong>. If local sharing is already on, tap <strong>Pair</strong>.</li>
        <li>Back on your computer, check the phone’s name and choose <strong>Confirm phone</strong>. Both devices can now read each other’s reports.</li>
      </ol>
      <p>Keep the code private. If you don’t recognize a name, cancel. If the code expires after two minutes, choose <strong>Pair a phone</strong> again. Guest networks can prevent devices from reaching each other.</p>
    </Section>
    <Section id="combined" number="03" title="See where time overlaps">
      <p>Keep HyprTrack open on your phone. On your computer, open <strong>Overview</strong> and choose <strong>This desktop</strong>, your phone’s name or <strong>Combined</strong>. With several phones online, select one first, then choose Desktop + its name.</p>
      <p>On Android, choose your computer or <strong>Combined</strong> above Today. To see individual sessions, open <strong>Today → All apps → Timeline</strong>.</p>
      <p>If you use both screens for the same ten minutes, Combined counts ten minutes. If a day lacks detailed sessions, you’ll see separate totals. Each device keeps its own history. Live reports disappear when the connection ends.</p>
    </Section>
    <Section id="method" number="04" title="Choose how to share">
      <p>Use <strong>Settings → Devices</strong> on desktop and <strong>Settings → Connection preferences</strong> on Android. Choose the same method on both devices. Both internet options are opt-in.</p>
      <ul>
        <li><strong>Local network only</strong> keeps reports on your private network.</li>
        <li><strong>Direct internet</strong> uses a signaling service and may relay encrypted traffic. The service can see IP addresses and connection times.</li>
        <li><strong>Embedded Tailscale</strong> connects both devices on your personal tailnet. Sign in to Tailscale in a browser on each device.</li>
      </ul>
      <p>To resume sharing automatically when you sign in, enable <strong>Start sharing at login</strong>. While the computer is awake, an approved phone can still read reports with the desktop app closed or the screen locked. Sleep pauses access.</p>
      <p>Choose <strong>Off</strong> to stop sharing and keep your pairings. Choose <strong>Revoke</strong> to permanently remove a pairing. To share with that device again, scan a new code.</p>
    </Section>
  </>;
}
