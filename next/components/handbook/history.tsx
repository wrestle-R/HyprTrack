import Link from "next/link";
import { INSTALL, REPO, VERSION } from "@/lib/site";
import { Command, database, macData, Platforms, preferences, Section, windowsDatabase } from "./blocks";

const backup = `(
  set -e
  umask 077
  root="$HOME/.local/share/hyprtrack-backups"
  mkdir -p "$root"
  backup_dir=$(mktemp -d "$root/backup.XXXXXXXX")
  cd "$backup_dir"
  sqlite3 -readonly "$HOME/.local/bin/hyprtrack/collector/hyprtrack.db" ".backup activity.db"
  cp -a "\${XDG_DATA_HOME:-$HOME/.local/share}/com.hyprtrack.desktop" desktop-preferences
  result=$(sqlite3 -readonly activity.db "PRAGMA integrity_check;")
  printf '%s\\n' "$result"
  test "$result" = ok
  printf 'Backup complete: %s\\n' "$backup_dir"
)`;

const verify = `sqlite3 -readonly ${database} \\
  "PRAGMA integrity_check; SELECT COUNT(*) FROM activity_samples;"`;
const inspect = `sqlite3 -readonly ${database} \\
  "SELECT sampled_at, ended_at, app_class, window_title FROM activity_samples ORDER BY sampled_at DESC LIMIT 20;"`;

export function Updating() {
  return <>
    <Platforms update />
    <Section number="01" title="Back up Linux history and preferences" id="backup">
      <p>Check your version in Settings → Updates. Quit the dashboard using Quit in the tray menu if available. The Python collector can keep recording during a SQLite backup.</p>
      <p>Use the SQLite CLI (<code>sqlite</code> on Arch). This copies the <Link href="/docs/privacy#storage">database and desktop preferences</Link>, including mappings and keybindings, to a new folder.</p>
      <Command code={backup} label="Linux / Back up history and preferences">
        <strong>Wait for <code>ok</code> and <code>Backup complete</code>.</strong> Check the printed folder for <code>activity.db</code> and <code>desktop-preferences</code>. If either is missing or the check fails, stop here.
      </Command>
    </Section>
    <Section number="02" title="Update after the backup passes" id="replace">
      <p>For a signed AppImage update, reopen the dashboard and choose Install &amp; restart in Settings → Updates when available. For DEB or RPM, use your package manager.</p>
      <h3>Manual AppImage replacement</h3>
      <p>Keep the dashboard closed for this option. Check the installed version first. This command can overwrite a newer or locally modified build and enables recording at login.</p>
      <dl className="handbook-paths">
        <div><dt>Current AppImage</dt><dd><code>~/.local/bin/hyprtrack-desktop.AppImage</code></dd></div>
        <div><dt>Replacement</dt><dd>v{VERSION} at the same path. The backup stays in <code>~/.local/share/hyprtrack-backups/</code>.</dd></div>
      </dl>
      <Command code={`${INSTALL} --replace`} label={`Linux / Replace and launch v${VERSION}`}>
        The installer verifies the AppImage and opens the dashboard. Check for v{VERSION} in Settings → Updates.
      </Command>
    </Section>
    <Section number="03" title="Verify the new version and your history" id="verify">
      <p>After launch, check the version, older dates, mappings and keybindings. Sign out and back in to load the updated collector, then <Link href="/docs/start#recording">check for new activity</Link>.</p>
      <Command code={verify} label="Linux / Check the updated database">
        Look for <code>ok</code> followed by the number of detailed rows. Keep the backup until you've checked your history.
      </Command>
      <p>Under Smart storage, older sessions become daily app totals in <code>activity_daily_summaries</code>. The detailed row count can drop. Compare both detailed and archived totals.</p>
    </Section>
    <Section number="04" title="Check for future updates" id="updates">
      <p>HyprTrack checks when you open the dashboard and about every ten minutes while it runs, including in the tray. If notifications are allowed, it sends one alert per new version. Turn off alerts or check manually in Settings → Updates.</p>
    </Section>
  </>;
}

export function Privacy() {
  return <>
    <nav className="handbook-links" aria-label="Data and privacy">
      <a href="#retention">History retention</a>
      <a href="#exports">Wrapped and exports</a>
      <a href="#inspect">Inspect activity</a>
      <a href="#website">This website</a>
    </nav>
    <Section number="01" title="Local storage" id="storage">
      <p>HyprTrack Desktop saves application classes, window titles and session timestamps on your computer. You can record and read your activity offline without an account. A mapping changes the label you see. Raw titles stay until their detailed records expire.</p>
      <Command code={database} label="Linux / Activity database">
        The collector writes your history here. <a href="#inspect">Inspect recent activity</a> with SQLite.
      </Command>
      <Command code={preferences} label="Linux / Desktop preferences">
        This is the default folder for mappings and keybindings. If you set <code>XDG_DATA_HOME</code>, look for <code>com.hyprtrack.desktop</code> there.
      </Command>
      <dl className="handbook-paths">
        <div><dt><Link href="/docs/mac#login">Mac database</Link></dt><dd><code>{macData}/hyprtrack.db</code></dd></div>
        <div><dt><Link href="/docs/windows#update">Windows database</Link></dt><dd><code>{windowsDatabase}</code></dd></div>
      </dl>
      <p>Sharing is off by default. If you <Link href="/docs/connect">pair a phone</Link>, each device can request reports from the other. Recent summaries are saved locally during a disconnect and show their last refresh time. A paired phone can still read reports while the computer is awake and locked. In Settings → Devices, choose Off to stop sharing or Revoke to remove a pairing.</p>
      <p>For updates, the dashboard checks GitHub for signed AppImage releases or this site for other package versions. Your activity history stays out of those requests.</p>
    </Section>
    <Section number="02" title="History retention" id="retention">
      <p>Choose a policy in Settings → History. It applies at the next cleanup. Cutoffs use midnight in India. After an upgrade, open the new app and restart the collector or sign out and back in.</p>
      <div className="handbook-policy">
        <h3>Smart storage</h3>
        <dl>
          <div><dt>Detail</dt><dd>Three calendar months of screen time and 30 days of network usage.</dd></div>
          <div><dt>Totals</dt><dd>Daily app totals and network coverage stay indefinitely.</dd></div>
          <div><dt>Cleanup</dt><dd>HyprTrack saves the totals and permanently removes older details. You can't recover individual sessions from those totals.</dd></div>
        </dl>
      </div>
      <div className="handbook-policy">
        <h3>Keep everything</h3>
        <dl>
          <div><dt>Detail</dt><dd>All remaining and future sessions, titles and network samples.</dd></div>
          <div><dt>Totals</dt><dd>Existing daily summaries and coverage stay available.</dd></div>
          <div><dt>Cleanup</dt><dd>Nothing expires. Storage grows. Previously summarized sessions stay summarized.</dd></div>
        </dl>
      </div>
      <div className="handbook-policy">
        <h3>Privacy mode</h3>
        <dl>
          <div><dt>Detail</dt><dd>Up to three calendar months of available activity and network records.</dd></div>
          <div><dt>Totals</dt><dd>The same cutoff applies to daily summaries and coverage.</dd></div>
          <div><dt>Cleanup</dt><dd><strong>Cleanup permanently deletes eligible older records and summaries.</strong> You can't undo this. <Link href="/docs/updating#backup">Back up first</Link> if you may need them.</dd></div>
        </dl>
      </div>
    </Section>
    <Section number="03" title="Wrapped and exports" id="exports">
      <p>Wrapped appears in the sidebar on December 30 and 31 in India. Rankings and streaks use available sessions and daily totals. Deleting older records can shorten a streak or change the rankings. Hourly patterns need detailed sessions.</p>
      <p>On the last page, copy the image or save a PNG to Downloads. It includes your most used app and usage totals. It leaves out window titles.</p>
    </Section>
    <Section number="04" title="Inspect your activity" id="inspect">
      <p>Use the SQLite CLI without opening the app. The output can include private titles.</p>
      <Command code={inspect} label="Linux / Read recent activity">
        You'll see up to 20 recent samples, newest first. For a consistent copy while recording, use <Link href="/docs/updating#backup">SQLite's backup operation</Link>.
      </Command>
    </Section>
    <Section number="05" title="About this website" id="website">
      <p>This Next.js site runs on Vercel. It has no connection to your desktop app or activity database. The screenshots, day dial and <a href="/demo">interactive demo</a> use fictional data. The demo follows a fictional game studio. Its clock follows your local time. Jump to the next app to preview a later session, then choose Go live to return to the current minute. Reloading resets the demo. It can’t pair with your devices.</p>
      <p>The website saves only your appearance choice in this browser's local storage. It has no analytics or third-party tracking scripts. Vercel handles normal web requests and hosting logs.</p>
      <p>The desktop app and website are <a href={REPO}>open source</a> under the MIT license.</p>
    </Section>
  </>;
}

export function Performance() {
  return <>
    <Section number="01" title="Linux with the dashboard closed" id="recorder">
      <p>I measured the v2.4.0 recorder on x86_64 Arch Linux with Python 3.14.10, a simulated Hyprland socket, a fresh SQLite database and no NetHogs helper. After a three-second warmup, I recorded two consecutive minutes.</p>
      <table className="handbook-usage">
        <caption>Arch Linux, 60 seconds per workload</caption>
        <thead><tr><th scope="col">Workload</th><th scope="col">RAM</th><th scope="col">CPU time</th><th scope="col">One core</th></tr></thead>
        <tbody>
          <tr>
            <th scope="row">One window</th>
            <td><span aria-hidden="true">RAM</span>24.9 MiB</td>
            <td><span aria-hidden="true">CPU time</span>6.3 ms</td>
            <td><span aria-hidden="true">One core</span>0.011%</td>
          </tr>
          <tr>
            <th scope="row">60 switches</th>
            <td><span aria-hidden="true">RAM</span>24.9 MiB</td>
            <td><span aria-hidden="true">CPU time</span>37.7 ms</td>
            <td><span aria-hidden="true">One core</span>0.063%</td>
          </tr>
        </tbody>
      </table>
      <p>RAM is median resident memory sampled once a second. CPU time sums both recorder threads. The second minute had one focus change per second. Your numbers may differ.</p>
    </Section>
    <Section number="02" title="Mac at startup" id="mac">
      <p>About 13 seconds into startup, the recorder on a macOS 15 Apple Silicon runner used 58.1 MiB of resident memory and had accumulated 0.21 seconds of CPU time.</p>
      <p>This snapshot excludes the dashboard and separate <code>nettop</code> processes. It tells you little about steady CPU use or battery drain.</p>
    </Section>
    <Section number="03" title="Sharing and Android" id="sharing">
      <p>With sharing off on a fresh install, opening Devices started no connection service. Pairing a test phone started one. It could still serve reports after I quit the dashboard. To stop sharing, open <Link href="/docs/connect">Settings → Devices</Link> and choose <strong>Off</strong>.</p>
      <table className="handbook-usage">
        <caption>Desktop 2.6.0 on Linux and Android 1.3.0, about 66 seconds per reading</caption>
        <thead><tr><th scope="col">Workload</th><th scope="col">PSS</th><th scope="col">CPU time</th><th scope="col">One core</th></tr></thead>
        <tbody>
          <tr>
            <th scope="row">Devices before pairing</th>
            <td><span aria-hidden="true">PSS</span>136.1 MiB</td>
            <td><span aria-hidden="true">CPU time</span>60 ms</td>
            <td><span aria-hidden="true">One core</span>0.091%</td>
          </tr>
          <tr>
            <th scope="row">Combined dashboard</th>
            <td><span aria-hidden="true">PSS</span>182.7 MiB</td>
            <td><span aria-hidden="true">CPU time</span>400 ms</td>
            <td><span aria-hidden="true">One core</span>0.606%</td>
          </tr>
          <tr>
            <th scope="row">Sharing with Combined open</th>
            <td><span aria-hidden="true">PSS</span>30.6 MiB</td>
            <td><span aria-hidden="true">CPU time</span>10 ms</td>
            <td><span aria-hidden="true">One core</span>0.015%</td>
          </tr>
          <tr>
            <th scope="row">Sharing after login</th>
            <td><span aria-hidden="true">PSS</span>28.3 MiB</td>
            <td><span aria-hidden="true">CPU time</span>30 ms</td>
            <td><span aria-hidden="true">One core</span>0.045%</td>
          </tr>
          <tr>
            <th scope="row">Android with Today open</th>
            <td><span aria-hidden="true">PSS</span>50.3 MiB</td>
            <td><span aria-hidden="true">CPU time</span>480 ms</td>
            <td><span aria-hidden="true">One core</span>0.726%</td>
          </tr>
          <tr>
            <th scope="row">Android in background</th>
            <td><span aria-hidden="true">PSS</span>40.4 MiB</td>
            <td><span aria-hidden="true">CPU time</span>30 ms</td>
            <td><span aria-hidden="true">One core</span>0.045%</td>
          </tr>
        </tbody>
      </table>
      <p>I tested the signed AppImage on an isolated Linux desktop with software rendering and sample history. The first two rows cover the dashboard and WebKit. The next two show the sharing process on its own, first while viewing Combined and then after starting it at login without opening the dashboard. The recorder was off.</p>
      <p>I installed the signed APK over 1.2.0 on an Android 15 emulator. Usage Access was on, pairing was off and I left the screen alone during each reading. <a href={REPO + "/blob/main/android/guide/verification.md"}>See the Android tests and connection timings</a>.</p>
      <p>PSS counts each process’s share of memory at the end of the sample. A zero means the CPU counter didn’t move during that interval. These tests can’t predict battery life on your phone.</p>
    </Section>
    <Section number="04" title="What changes the cost" id="cost">
      <p>Hyprland sends window events. Other desktops may poll for changes. The dashboard's webview and Dataflow capture process use extra memory and CPU. Closing the window can leave the dashboard in the tray. Choose Quit there to close the dashboard. If you paired a phone, check the sharing process separately.</p>
      <p>Cleanup runs in the background. <Link href="/docs/privacy#retention">Smart storage</Link> keeps three calendar months of screen time and 30 days of network detail, then saves daily summaries. SQLite reuses free pages, so the file may stay the same size.</p>
    </Section>
    <Section number="05" title="Measure your machine" id="measure">
      <Command code={`ps -u "$USER" -o pid,comm,rss,%cpu,time | grep -Ei 'python|hyprtrack|nethogs|webkit'
du -h ~/.local/bin/hyprtrack/collector/hyprtrack.db*`} label="Linux / Local memory and storage check">
        Read RSS in KiB, %CPU as a lifetime average and the final lines as disk usage. Other Python or WebKit processes may belong to different apps.
      </Command>
      <p>On a Mac, open Activity Monitor and search for HyprTrack and <code>nettop</code>.</p>
    </Section>
  </>;
}
