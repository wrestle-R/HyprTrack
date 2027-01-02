import Link from "next/link";
import { MAC_FILES, MAC_INSTALL, MAC_VERSION, REPO, WINDOWS_VERSION, WINDOWS_FILES, WINDOWS_INSTALL, WINDOWS_SHA256 } from "@/lib/site";
import { Command, macData, Section, windowsDatabase } from "./blocks";

function ChecksumRecovery({ mac = false }: { mac?: boolean }) {
  const files = mac ? MAC_FILES : WINDOWS_FILES;
  return <div className="doc-callout" role="note" aria-label="If the checksums differ">
    <p><strong>Stop if the checksums differ. Do not open the file.</strong> Delete it and download the installer and checksums again for {mac ? `macOS v${MAC_VERSION}` : `Windows x64 v${WINDOWS_VERSION}`}. Compare SHA-256 against the entry with the exact same filename.</p>
    <div className="handbook-links">{files.map(({ label, path, file }) =>
      <a key={path} href={path}>{file === "SHA256SUMS" ? "Get fresh checksums" : `Download for ${mac ? label : "Windows x64"}`}</a>
    )}</div>
    <p>If they still differ, leave the file unopened and <a href={`${REPO}/issues/new`}>report the mismatch</a> with the filename and both hashes.</p>
  </div>;
}

export function Mac() {
  return <>
    <Section number="01" title="Check your Mac" id="availability">
      <p>HyprTrack v{MAC_VERSION} needs macOS 13 or later. We tested Apple Silicon and Intel on macOS 15. The recorder comes with the app.</p>
      <p>Open the Apple menu and choose About This Mac. If you see an Apple chip, choose Apple Silicon. If you see an Intel processor, choose Intel.</p>
      <div className="doc-callout">
        <p><strong>This build has no Apple Developer ID or notarization.</strong> The checksum and ad hoc signature can't establish the developer's identity. Only install it if you trust the source. Read <a href="#first">First launch</a> before opening the app.</p>
      </div>
      <h3>Download a disk image</h3>
      <nav className="handbook-links" aria-label="Mac disk images and checksums">
        {MAC_FILES.map(({ label, path }) => <a key={path} href={path}>{label}</a>)}
      </nav>
      <p>Run <code>shasum -a 256</code> on the downloaded file. Compare the result with the matching entry in Mac checksums.</p>
      <ChecksumRecovery mac />
      <p>If they match, open the disk image, drag HyprTrack Desktop into Applications and eject the disk. Open the installed copy, then <a href="#login">set up recording at login</a>.</p>
      <h3 id="terminal" tabIndex={-1}>Or let the installer choose</h3>
      <p>The <a href="/install.sh">installer</a> detects your chip, checks the disk image against the release checksum and verifies the app's ad hoc signature. Use this command only if you accept the unnotarized build.</p>
      <Command code={MAC_INSTALL} label="Mac / Apple Silicon or Intel">
        The installer opens the app and starts recording now and at login. Use <code>--no-autostart</code> to open just the dashboard.
      </Command>
      <p>It installs in Applications or your home Applications folder if you lack write access.</p>
    </Section>
    <Section number="02" title="First launch" id="first">
      <p>If macOS can't verify the developer, first confirm you trust this release. After trying to open the app, go to System Settings → Privacy &amp; Security and look for Open Anyway next to HyprTrack. See <a href="https://support.apple.com/en-us/102445">Apple's guidance</a>.</p>
      <p><strong>Stop if the checksum fails or macOS warns about malware.</strong></p>
    </Section>
    <Section number="03" title="Record at login" id="login">
      <p>Open Settings → General → Record at login. If it's off, choose Start recording at login. The recorder runs for your user even with the dashboard closed. After a restart, it starts when you sign in.</p>
      <p>Allow background activity in System Settings → General → Login Items if macOS asks. App names work without Accessibility access. Window titles need optional Accessibility access for the recorder. HyprTrack doesn't request Screen Recording.</p>
      <p>To <Link href="/docs/connect">pair an Android phone</Link>, open Settings → Devices. Starting Connect at login is optional and separate from recording.</p>
      <p>Dataflow samples process counters with <code>nettop</code>, so it can miss brief connections.</p>
      <p>Before moving or deleting the app, choose Stop recording and remove login item in Settings. History stays in <code>{macData}/hyprtrack.db</code>.</p>
    </Section>
    <Section number="04" title="Update the Mac app" id="update">
      <p>The dashboard can notify you of a new release while it runs. Mac updates are manual. Check your version first. The replacement command can overwrite a newer build.</p>
      <p>Stop recording in Settings, quit the dashboard and back up <code>{macData}</code>. Add <code>--replace</code> to the end of the <a href="#terminal">Mac installer command</a> to install v{MAC_VERSION} and resume recording at login.</p>
    </Section>
  </>;
}

export function Windows() {
  return <>
    <Section number="01" title="Choose one install method" id="download">
      <p>Both methods install the same x64 dashboard and recorder for your account on Windows 10 or 11. Setup may need an internet connection to install Microsoft Edge WebView2.</p>
      <nav className="handbook-links" aria-label="Windows installation methods">
        <a href="#installer">Download the installer</a>
        <a href="#powershell">Use PowerShell</a>
      </nav>
      <h3 id="installer" tabIndex={-1}>Download the installer</h3>
      <p className="doc-callout"><strong>Setup is unsigned.</strong> Windows may warn about an unknown publisher. Only install a file you trust.</p>
      <nav className="handbook-links" aria-label="Windows download and checksums">
        {WINDOWS_FILES.map(({ label, path }) => <a key={path} href={path}>{label}</a>)}
      </nav>
      <p>Use <a href="https://learn.microsoft.com/en-us/powershell/module/microsoft.powershell.utility/get-filehash">Get-FileHash</a> to compare the downloaded file with this SHA-256 value.</p>
      <Command code={WINDOWS_SHA256} label="Installer SHA-256">
        Stop if the values differ. If they match, run the installer, finish setup and go to <a href="#login">Start recording</a>.
      </Command>
      <ChecksumRecovery />
      <h3 id="powershell" tabIndex={-1}>Or use PowerShell</h3>
      <p>Run this in a regular PowerShell window. It downloads the same unsigned installer and checks the file before opening setup.</p>
      <Command code={WINDOWS_INSTALL} label="Install / Windows x64">
        Setup opens if the checksum matches. Finish the prompts, then go to <a href="#login">Start recording</a>.
      </Command>
    </Section>
    <Section number="02" title="Start recording" id="login">
      <p>Choose Yes when the installer asks about recording at sign-in. Silent installs need <code>/HYPRTRACKLOGIN</code>. You can also choose Start recording at login in Settings → General → Record at login. Recording starts now and at each sign-in, even after a restart.</p>
      <p>If Windows disabled startup, check Settings → Apps → Startup for HyprTrack Recorder. The recorder saves app names and foreground window titles on this PC. Screen time pauses when you lock or disconnect.</p>
      <p>Open Settings → Devices to <Link href="/docs/connect">pair an Android phone</Link>. While your PC is awake, a paired phone can read reports even if you lock Windows.</p>
      <p>Closing the dashboard leaves it in the tray when available. Quit dashboard exits the viewer. The recorder keeps running until you stop it.</p>
    </Section>
    <Section number="03" title="Optional traffic by app" id="traffic">
      <p>If Dataflow shows adapter totals, choose <strong>Enable per-app usage</strong> to request process details. Approve <code>hyprtrack_traffic.exe</code> only if you trust your installation. Windows may ask for administrator credentials.</p>
      <p>Only the network helper needs approval. It exits when the recorder stops. After sign-out or a recorder restart, approve it again to resume per-app details.</p>
      <p>HyprTrack counts TCP and UDP transfers, including local network traffic. It skips loopback and groups processes with the same executable name. Brief or inaccessible processes can appear as Unattributed. It saves no packet contents or network addresses.</p>
      <p>If you decline, recording continues by adapter. Past adapter totals keep their labels. VPNs can count traffic twice, and network overhead means totals can differ from file sizes.</p>
    </Section>
    <Section number="04" title="Update or uninstall" id="update">
      <p>Check Settings → Updates for alerts and manual downloads. Choose Quit dashboard in the tray before running the new setup file. If you uninstall the previous version first, check Record at login again after setup.</p>
      <p>To stop recording, open Settings → General and choose Stop recording and remove login item. Uninstalling through Windows Settings → Apps removes the recorder and its startup entry. History stays in <code>{windowsDatabase}</code>.</p>
    </Section>
  </>;
}
