import Link from "next/link";
import { CodeBlock } from "./code-block";
import { INSTALL, MAC_FILES, MAC_INSTALL, MAC_VERSION, REPO, RELEASE, SITE_URL, VERSION, WINDOWS_FILES, WINDOWS_INSTALL, WINDOWS_SHA256 } from "@/lib/site";

function Section({ number, title, id, children }: { number: string; title: string; id: string; children: React.ReactNode }) {
  return <section className="doc-section" id={id}><h2><span>{number}</span>{title}</h2>{children}</section>;
}

const database = "~/.local/bin/hyprtrack/collector/hyprtrack.db";
const collector = "~/.local/bin/hyprtrack/collector/hyprtrack-monitor.py";
const verify = `pgrep -af hyprtrack-monitor.py
${collector} --diagnose`;
const autostart = `exec-once = $HOME/.local/bin/hyprtrack/collector/hyprtrack-monitor.py`;
const lua = `hl.on("hyprland.start", function ()
    hl.exec_cmd("$HOME/.local/bin/hyprtrack/collector/hyprtrack-monitor.py")
end)`;
const backup = `database="$HOME/.local/bin/hyprtrack/collector/hyprtrack.db"
backup_dir="$HOME/.local/share/hyprtrack-backups/$(date +%Y%m%d-%H%M%S)"
mkdir -p "$backup_dir"
sqlite3 "$database" ".backup '$backup_dir/activity.db'"
cp -a "$HOME/.local/share/com.hyprtrack.desktop" \\
  "$backup_dir/desktop-preferences"
sqlite3 "$backup_dir/activity.db" "PRAGMA integrity_check;"
printf 'Backup: %s\\n' "$backup_dir"`;
const update = `${INSTALL} --replace`;
const disable = `curl -fsSL ${SITE_URL}/install.sh | bash -s -- --disable-autostart`;

export const DOC_HEADINGS: Record<string,[string,string]> = {
  "start":["A good place","to start."],
  collector:["A quiet listener.","A lasting record."],
  "appearance":["Your space.","Your pace."],
  mappings:["A name that","makes sense."],
  shortcuts:["Less clicking.","More doing."],
  updating:["A fresh start.","The same history."],
  privacy:["Your day.","Your data."],
  performance:["While you","work."],
  mac:["On your","Mac."],
  windows:["On your","Windows PC."],
  troubleshooting:["Back on","track."],
};

export function DocContent({slug}:{slug:string}) {
  switch(slug) {
    case "start": return <>
      <Section number="01" title="Check your setup" id="requirements"><p>For other desktops, follow the <Link href="/docs/windows">Windows setup guide</Link> or the <Link href="/docs/mac">Mac setup guide</Link>.</p><p>Use an <strong>x86_64 Linux desktop</strong> with glibc, GTK 3, WebKitGTK 4.1 and Python 3.10 or newer. Hyprland, Sway and niri have native integrations. Install Python Xlib for X11 or wlrctl for compatible wlroots sessions. GNOME and Plasma on Wayland require Python GObject and an optional bridge. <a href={`${REPO}/blob/main/collector/LINUX.md`}>Find the steps for your desktop</a>.</p><p>The desktop app shows the dashboard. A separate Python collector records your active windows. Neither needs an account or a web server.</p></Section>
      <Section number="02" title="Install and launch" id="download">
        <p>Check the <a href="/install.sh">installer</a>, then run this from a desktop terminal as your own user. It verifies the v{VERSION} AppImage checksum and installs it at <code>~/.local/bin/hyprtrack-desktop.AppImage</code>.</p>
        <CodeBlock code={INSTALL} label="Install / Linux" />
        <p>The last flag starts recording now and at future logins. It adds a login entry or a marked block to your compositor config. Leave off <code>-s -- --autostart</code> for the dashboard alone.</p>
        <a className="text-link" href={RELEASE}>AppImage, DEB, RPM and checksums</a>
      </Section>
      <Section number="03" title="Check your first session" id="recording">
        <p>Switch apps, then refresh Overview. If you installed without autostart, run the recorder in a terminal first.</p>
        <CodeBlock code={collector} label="Manual recording" />
        <p>See <Link href="/docs/collector">login and permissions</Link> for the GNOME and Plasma bridges and how to stop automatic recording.</p>
      </Section>
      <Section number="04" title="Make it feel like home" id="preferences"><p>Pick a palette in Settings → General. In Focus, search for productive apps and set the minimum session length. Explore Applications for rankings and Activity for grouped sessions.</p><p>Your settings live on your machine. A new theme or mapping changes how the dashboard reads your history; it leaves the original activity records intact.</p></Section>
    </>;
    case "collector": return <>
      <Section number="01" title="What it records" id="records"><p>The Python collector follows the focused window and stores application classes, window titles, and timed intervals in a local SQLite database. Hyprland uses window events. Other desktops can miss very brief changes between checks. Timestamps are stored in IST (<code>+05:30</code>).</p><p>This is a record of foreground windows. Focus quality is calculated from session duration and the thresholds you choose in the app.</p><CodeBlock code={`${collector}\n\n# Record a single sample\n${collector} --once\n\n# Use a different database\n${collector} --db /path/to/hyprtrack.db`} label="Collector commands" /><p>The desktop dashboard reads the default database path. A custom <code>--db</code> file is a separate recording target.</p></Section>
      <Section number="02" title="After a restart" id="autostart">
        <p>The recorder starts when you sign in to a graphical session. The dashboard opens when you choose it. On desktops with XDG Autostart, look for HyprTrack recorder in Startup Applications. Your desktop may ask you to allow it. The installer writes <code>~/.config/autostart/hyprtrack-recorder.desktop</code> unless you use a custom XDG config directory.</p>
        <p>Hyprland, Sway and niri have their own startup commands. With <code>--autostart</code>, the installer uses their standard config files. For custom or linked configs, use the <a href={`${REPO}/blob/main/collector/LINUX.md`}>manual commands</a>. Keep one entry. An existing Hyprland command can stay where it is.</p>
        <CodeBlock code={autostart} label="Manual / hyprland.conf" />
        <CodeBlock code={lua} label="Manual / Hyprland Lua" />
        <p>GNOME and Plasma on Wayland need an enabled <a href={`${REPO}/blob/main/collector/LINUX.md`}>focus bridge</a>. X11 needs Python Xlib. Dataflow needs a separate <a href={`${REPO}/blob/main/collector/setup-network.sh`}>privileged NetHogs setup</a> on Linux. The installer never runs sudo.</p>
        <p>Remove installer-managed login entries with this command. It leaves manual commands and history alone. Sign out to stop the current session.</p>
        <CodeBlock code={disable} label="Remove automatic startup" />
      </Section>
      <Section number="03" title="Check the listener" id="verify"><p>Run these checks in the same desktop session. The diagnostic shows the backend and whether focus is available. Stop a running GNOME or Plasma collector before testing its bridge.</p><CodeBlock code={verify} label="Verify recording" /><p>Collection continues when the dashboard is hidden or quit, as long as the collector process is running. The app is the viewer; the collector is the recorder.</p></Section>
    </>;
    case "appearance": return <>
      <Section number="01" title="Six palettes, every mood" id="palettes"><p>The desktop uses the same six palettes as MultiCodex: <strong>Sage, Ocean, Sand, Rose, Plum, and Orange</strong>. Each supports light, dark, and system appearance. Choose yours in Settings or the appearance control in the app header.</p><p>Appearance changes use a circular transition where supported, with a gentle fade on older WebKit versions. Reduced-motion preferences skip decorative animation.</p><p>You can also tune font size and sidebar width in Settings.</p></Section>
      <Section number="02" title="A small timer, a useful rhythm" id="pomodoro"><p>Open the timer in the desktop header. Pick a <strong>15, 25, 45, or 60 minute</strong> focus block and start a session. Pause and resume whenever you need to.</p><p>After a completed focus block, a 5-minute break is ready. Every fourth completed block offers a 15-minute long break. Breaks start when you choose to start them.</p><p>The timer remembers its deadline across page changes, hiding the window, and reopening the app. It keeps a daily completion count and can play an optional chime while the app is running. The collector is not required for the timer.</p></Section>
    </>;
    case "mappings": return <>
      <Section number="01" title="Turn titles into useful labels" id="labels"><p>Open Mappings in the desktop app. A rule pairs text to match in a window title with the label you want to see. For example, matching <code>github</code> can display <code>GitHub</code> instead of a long browser title.</p><p>Matching is case-insensitive. Your custom rules take priority over built-in mappings. Each match text must be unique, and both the match and display label must contain text.</p></Section>
      <Section number="02" title="Edit the view, keep the record" id="history"><p>Enable, disable, or edit rules to update the dashboard’s current and historical labels. The underlying SQLite records keep their original application classes and window titles.</p><p>Mappings are saved with your local desktop preferences. Keep a copy of those preferences along with a database backup when moving or updating your installation.</p></Section>
      <Section number="03" title="VS Code stays VS Code" id="vscode"><p>Editor aliases such as <code>com.microsoft.VSCode</code> appear as <strong>VS Code</strong> in current and historical analytics. Your custom title mappings still take priority.</p><p>Settings lets you choose productive labels. If a mapping changes a label you use for productivity, review that selection so your focus view still reflects your choices.</p></Section>
    </>;
    case "shortcuts": return <>
      <Section number="01" title="The defaults" id="defaults"><p>Shortcuts work while the HyprTrack desktop window is focused. Open Keybindings to edit, clear, or restore them.</p><div className="doc-table-wrap"><table className="doc-table"><thead><tr><th scope="col">Action</th><th scope="col">Shortcut</th></tr></thead><tbody>{[
        ["Overview","Ctrl + Alt + 1"],["Applications","Ctrl + Alt + 2"],["Activity","Ctrl + Alt + 3"],["Mappings","Ctrl + Alt + 4"],["Settings","Ctrl + Alt + 5"],["Keybindings","Ctrl + Alt + K"],["Refresh data","Ctrl + Alt + R"],["Toggle auto-refresh","Ctrl + Alt + A"],["Today / 7 days / 30 days","Ctrl + Alt + Shift + 1 / 2 / 3"],["Focus page search","Ctrl + Alt + F"],["Toggle appearance","Ctrl + Alt + T"],
      ].map(([action,key]) => <tr key={action}><td>{action}</td><td>{key}</td></tr>)}</tbody></table></div></Section>
      <Section number="02" title="Make them your own" id="customize"><p>Capture a shortcut in Keybindings and save your changes. The app checks for duplicates and unsupported combinations. Clearing a binding disables that action’s shortcut.</p><p>Super / Meta shortcuts are intentionally unsupported because Hyprland uses them for global bindings. Use Ctrl or Alt combinations for app-local actions.</p></Section>
    </>;
    case "updating": return <>
      <Section number="01" title="Back up the things you keep" id="backup"><p>See how to update on <Link href="/docs/windows#update">Windows</Link> or <Link href="/docs/mac#update">Mac</Link>. The paths below are for Linux.</p><p>Quit the desktop app before replacing it. Use Quit in the tray menu if available. The Python collector can keep recording. Save both your activity database and desktop preferences so you have a complete fallback.</p><p>The following commands use the SQLite CLI (<code>sqlite</code> on Arch). The SQLite backup handles a live collector safely. Run the preference copy after quitting the desktop app.</p><CodeBlock code={backup} label="Back up activity and preferences" /><p>The integrity result should be <code>ok</code>. The backup directory contains <code>activity.db</code> and <code>desktop-preferences</code>.</p></Section>
      <Section number="02" title="Replace the AppImage" id="replace">
        <p>HyprTrack checks for releases when you open the dashboard and about every ten minutes while it runs, including in the tray. It sends one desktop alert per new version if your system allows notifications. You can turn off alerts or check manually in Settings → Updates.</p>
        <p>AppImage installs can apply a signed update from the dashboard. If you need a manual install, quit the app, back up your data and check the version before replacing the file. This command installs v{VERSION} even if you already have a newer or locally modified build.</p>
        <CodeBlock code={update} label="Replace and enable login" />
        <p>Sign out and back in to pick up the updated recorder. DEB and RPM users should update through their package manager.</p>
      </Section>
      <Section number="03" title="Verify your history" id="verify"><p>Reopen the app and check your older dates, mappings, and keybindings. You can also inspect the database:</p><CodeBlock code={`sqlite3 ${database} \\
  "PRAGMA integrity_check; SELECT COUNT(*) FROM activity_samples;"`} label="Check the database" /><p>The integrity check should report <code>ok</code>. After the updated collector restarts, older detailed rows can become permanent daily app totals in activity_daily_summaries. Compare detailed and archived totals together; the raw row count alone can decrease during compaction. Keep the backup until you are satisfied with the update.</p></Section>
    </>;
    case "privacy": return <>
      <Section number="01" title="On your machine" id="storage"><p>HyprTrack Desktop stores application classes, window titles, and session timestamps locally. It requires no account or network service to record and display your activity. The dashboard checks GitHub for signed AppImage releases or this site for other package versions. These requests do not include your activity history.</p><p>See where <Link href="/docs/windows#update">Windows</Link> and <Link href="/docs/mac#login">Mac</Link> keep your history. On Linux, the collector database lives here.</p><CodeBlock code={database} label="Activity database" /><p>Desktop preferences, mappings, and keybindings live in the application data directory:</p><CodeBlock code="~/.local/share/com.hyprtrack.desktop" label="Desktop preferences" /><p>Adding a mapping changes the displayed label. Raw titles remain until their detailed records expire.</p><h3>History storage</h3><p>Open Settings → History to choose a preset. After upgrading, launch the new app and restart the collector or sign out and back in. Cleanup uses midnight in India.</p><ul><li><strong>Smart storage</strong> keeps three calendar months of detailed screen time and 30 days of detailed network usage. Daily app totals and coverage remain available indefinitely.</li><li><strong>Keep everything</strong> preserves all remaining history and future details. Previously summarized sessions cannot be recovered.</li><li><strong>Privacy mode</strong> permanently removes eligible records and summaries older than three calendar months at cleanup. Back up first if you may want them later.</li></ul><p>Wrapped opens in the sidebar on December 30 and 31 in India. App rankings and streaks use available daily totals and sessions. Hourly patterns require detailed sessions. Missing records can shorten your streak or change rankings. The last page lets you copy an image or save a PNG to Downloads. The image includes your most used app and usage totals. It excludes window titles.</p></Section>
      <Section number="02" title="Read the record yourself" id="inspect"><p>The data is ordinary SQLite. Use the CLI to inspect recent samples without opening the desktop app:</p><CodeBlock code={`sqlite3 ${database} \\
  "SELECT sampled_at, ended_at, app_class, window_title FROM activity_samples ORDER BY sampled_at DESC LIMIT 20;"`} label="Inspect recent activity" /><p>For a consistent copy while the collector is running, use SQLite’s backup operation. <Link href="/docs/updating">The update guide</Link> includes the commands.</p></Section>
      <Section number="03" title="About this website" id="website"><p>This website is a separate Next.js site hosted on Vercel. It does not connect to your desktop app or access your activity database. The screenshots, day dial and <a href="/demo">interactive demo</a> use fictional data. Demo settings reset when you reload the page.</p><p>The website saves only your appearance choice in this browser’s local storage. No analytics or third-party tracking scripts are included. Vercel handles normal web requests and hosting logs.</p><p>HyprTrack’s desktop app and this website are <a href={REPO}>open source</a> under the MIT license.</p></Section>
    </>;
    case "performance": return <>
      <Section number="01" title="With the dashboard closed" id="recorder">
        <p>I measured the v2.4.0 recorder on x86_64 Arch Linux with Python 3.14.10. I used a simulated Hyprland socket, a fresh SQLite database and no NetHogs helper. After a three-second warmup, I recorded two consecutive minutes.</p>
        <table className="usage-table">
          <thead><tr><th scope="col">Workload</th><th scope="col">RAM</th><th scope="col">CPU time</th><th scope="col">One core</th></tr></thead>
          <tbody>
            <tr><th scope="row">One window</th><td>24.9 MiB</td><td>6.3 ms</td><td>0.011%</td></tr>
            <tr><th scope="row">60 switches</th><td>24.9 MiB</td><td>37.7 ms</td><td>0.063%</td></tr>
          </tbody>
        </table>
        <p>RAM is median resident memory sampled once a second. CPU time sums both recorder threads. The second minute had one focus change per second. These are short measurements, not limits for other machines or desktops.</p>
      </Section>
      <Section number="02" title="Mac recorder" id="mac">
        <p>On a macOS 15 Apple Silicon runner the recorder showed 58.1 MiB of resident memory and 0.21 seconds of accumulated CPU time about 13 seconds into startup. That snapshot excludes the dashboard and separate nettop processes. It does not measure battery drain or steady-state CPU usage.</p>
      </Section>
      <Section number="03" title="What changes the cost" id="cost">
        <p>Hyprland sends window events. Other desktops may poll for changes. The dashboard has a separate webview, and Dataflow adds a capture process. Both use extra memory and CPU. Closing the window can leave the dashboard in the tray. Choose Quit there to measure the recorder alone.</p>
        <p>Retention runs in the background. Smart storage keeps three calendar months of detailed screen time and 30 days of detailed traffic, then keeps daily summaries. SQLite reuses free pages, so the file may stay the same size after cleanup.</p>
      </Section>
      <Section number="04" title="Measure your machine" id="measure">
        <CodeBlock code={`ps -u "$USER" -o pid,comm,rss,%cpu,time | grep -Ei 'python|hyprtrack|nethogs|webkit'
du -h ~/.local/bin/hyprtrack/collector/hyprtrack.db*`} label="Linux / memory and storage" />
        <p>RSS is in KiB. The CPU column is an average over the process lifetime. Other Python or WebKit processes may belong to other apps. Use Activity Monitor on a Mac and search for HyprTrack and nettop.</p>
      </Section>
    </>;
    case "mac": return <>
      <Section number="01" title="Choose how to install" id="availability">
        <p>HyprTrack v{MAC_VERSION} requires macOS 13 or later. We tested both Apple Silicon and Intel on macOS 15. The recorder comes with the app.</p>
        <p><strong>This build has no Apple Developer ID or notarization.</strong> The installer checks the disk image against the release checksum and verifies the app’s ad hoc signature. These checks cannot establish the developer’s identity. Only run the command if you trust the source.</p>
        <CodeBlock code={MAC_INSTALL} label="Mac / Apple Silicon or Intel" />
        <p>The <a href="/install.sh">installer</a> detects your chip, opens the app and enables recording at login. Leave off <code>-s -- --autostart</code> to open just the dashboard. It uses Applications or your home Applications folder if you lack write access.</p>
        <p>Prefer to install it yourself? Choose About This Mac from the Apple menu. If it lists an Apple chip, use the Apple Silicon image. For an Intel processor, use the Intel image.</p>
        <div className="hero-actions">{MAC_FILES.map(({label,path}) => <a key={path} className="text-link" href={path}>{label}</a>)}</div>
        <p>Compare the output of <code>shasum -a 256</code> on your downloaded file with Mac checksums. Open the disk image, drag HyprTrack Desktop into Applications, eject the disk and open the installed copy.</p>
      </Section>
      <Section number="02" title="First launch" id="first">
        <p>If macOS says it can’t verify the developer, check that you downloaded this release and trust it. After you try to open the app, go to System Settings → Privacy &amp; Security and look for Open Anyway next to HyprTrack. See <a href="https://support.apple.com/en-us/102445">Apple’s guidance</a>. If the checksum fails or macOS warns about malware, stop.</p>
      </Section>
      <Section number="03" title="Record at login" id="login">
        <p>Open Settings → General → Record at login. The recorder runs for your user even when the dashboard is closed. After a restart, it starts when you sign in. Allow background activity in System Settings → General → Login Items if macOS asks.</p>
        <p>App names work without Accessibility access. Window titles need optional Accessibility access for the recorder. HyprTrack doesn’t request Screen Recording. Dataflow samples process counters with nettop, so it can miss brief connections.</p>
        <p>Choose Stop recording and remove login item in Settings before moving or deleting the app. Your history stays in <code>~/Library/Application Support/com.hyprtrack.desktop/hyprtrack.db</code>.</p>
      </Section>
      <Section number="04" title="Update the Mac app" id="update">
        <p>The dashboard can notify you of a new version while it runs. Mac updates are manual. Stop recording in Settings, quit the dashboard and back up <code>~/Library/Application Support/com.hyprtrack.desktop</code>. Add <code>--replace</code> to the end of the command above to install v{MAC_VERSION} and resume recording at login. This can replace a newer version, so check your installed version first.</p>
      </Section>
    </>;
    case "windows": return <>
      <Section number="01" title="Download the installer" id="download">
        <p>Use the x64 setup file on Windows 10 or 11. It installs the dashboard and recorder for your account. Setup may need an internet connection to install Microsoft Edge WebView2.</p>
        <div className="hero-actions">{WINDOWS_FILES.map(({label,path}) => <a key={path} className="text-link" href={path}>{label}</a>)}</div>
        <p><strong>Setup is unsigned.</strong> Windows may show an unknown publisher warning. Only install a file you trust. Use <a href="https://learn.microsoft.com/en-us/powershell/module/microsoft.powershell.utility/get-filehash">Get-FileHash</a> to compare your download with this SHA-256 value. Stop if they differ.</p>
        <CodeBlock code={WINDOWS_SHA256} label="Installer SHA-256" />
      </Section>
      <Section number="02" title="Install with PowerShell" id="powershell">
        <p>Prefer the terminal? Run this in a regular PowerShell window. It downloads the same installer, verifies the checksum and opens setup. Finish the prompts and open HyprTrack Desktop from Start.</p>
        <CodeBlock code={WINDOWS_INSTALL} label="Install / Windows x64" />
      </Section>
      <Section number="03" title="Start recording" id="login">
        <p>Recording is off on a fresh install. Choose Settings → General → Record at login to start now and at each sign-in. You can close the dashboard. After you restart, the recorder starts when you sign in. If Windows has disabled it, check Settings → Apps → Startup for HyprTrack Recorder.</p>
        <p>App names and foreground window titles stay on this PC. Screen time pauses when you lock or disconnect. Closing the dashboard leaves it in the tray when available. Use the tray menu to quit the dashboard. The recorder continues until you stop it.</p>
        <h3>See traffic by app</h3>
        <p>Open Dataflow. If it shows adapter totals, choose <strong>Enable per-app usage</strong>. Approve <code>hyprtrack_traffic.exe</code> only if you trust your installation. Windows may ask for administrator credentials. Only the network helper needs approval. It exits when the recorder stops. After signing out or restarting the recorder, approve again to resume per-app details.</p>
        <p>HyprTrack counts TCP and UDP transfers by executable, including local network transfers. It skips loopback and groups processes with the same executable name. Very short or inaccessible processes can appear as Unattributed. No packet contents or network addresses are saved.</p>
        <p>If you decline, recording continues by adapter. Past adapter totals keep their labels. VPNs can count the same traffic twice, and network overhead means totals can differ from file sizes.</p>
      </Section>
      <Section number="04" title="Update or uninstall" id="update">
        <p>In the tray menu, select Quit dashboard before opening the new setup file. Check Settings → Updates for alerts and manual downloads. If you choose to uninstall the previous version first, check Record at login again after setup.</p>
        <p>To stop recording, open Settings → General and choose Stop recording and remove login item. Uninstalling from Windows Settings → Apps removes the recorder and its startup entry. Your local history stays in <code>%LOCALAPPDATA%\com.hyprtrack.desktop\hyprtrack.db</code>.</p>
      </Section>
    </>;
    case "troubleshooting": return <>
      <Section number="01" title="No activity after login?" id="recording">
        <p>On Linux, check whether the recorder started in your desktop session. If it’s missing, launch the dashboard once to export the recorder, then try starting it in a terminal.</p>
        <CodeBlock code={`pgrep -af hyprtrack-monitor.py || ${collector}`} label="Find or start the recorder" />
        <p>If recording works until you sign out, check your <Link href="/docs/collector#autostart">startup entry</Link>. On GNOME or Plasma Wayland, check that the focus bridge is enabled. If you used the installer, look for errors in <code>$XDG_STATE_HOME/hyprtrack/recorder.log</code> or <code>~/.local/state/hyprtrack/recorder.log</code>.</p>
        <p>On Windows, check the <Link href="/docs/windows#login">recorder and startup settings</Link>.</p>
        <p>On a Mac, check <Link href="/docs/mac#login">Record at login</Link> in Settings and allow background activity in System Settings.</p>
      </Section>
      <Section number="02" title="Duplicate collector warning" id="duplicate"><p>The collector uses a lock file beside the database to avoid duplicate writers. Find the older process with <code>pgrep -af hyprtrack-monitor.py</code> and stop that process before starting another against the same database.</p><p>Check your autostart configuration for repeated entries. Choose one startup entry for your normal collector.</p></Section>
      <Section number="03" title="No tray icon or launcher?" id="tray"><p>Enable a StatusNotifier-compatible tray in your desktop bar. Closing the HyprTrack window hides it to the tray; use the tray menu to quit it fully.</p><p>Keep the AppImage at its original location. If it moved, run it from the new path once to refresh the desktop launcher entry. Confirm the file is executable with <code>chmod +x</code>.</p></Section>
      <Section number="04" title="Something else feels wrong" id="report"><p>Check that your system meets the <Link href="/docs/start">supported platform requirements</Link>. If you need help, open a <a href={`${REPO}/issues/new`}>GitHub issue</a> with your app version, relevant error text, and the steps to reproduce it.</p><p>A database can contain private window titles. Share a small example or error output rather than your whole activity database.</p></Section>
    </>;
    default: return null;
  }
}
