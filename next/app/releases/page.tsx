import type { Metadata } from "next";
import Link from "next/link";
import { CodeBlock } from "@/components/code-block";
import { ANDROID_FILES, ANDROID_RELEASE, ANDROID_SHA256, ANDROID_VERSION, CONNECT_FILES, CONNECT_VERSION, INSTALL, LINUX_FILES, MAC_FILES, MAC_INSTALL, MAC_VERSION, RELEASE, REPO, VERSION, WINDOWS_FILES, WINDOWS_VERSION } from "@/lib/site";

export const metadata:Metadata = {title:"Releases",description:"What’s new in HyprTrack for desktop and Android. Download the latest release and keep your existing history.",alternates:{canonical:"/releases"}};

function LatestRelease({id, platform, version, files, requirements, children}: {
  id: string;
  platform: string;
  version: string;
  files: readonly {label: string; path: string}[];
  requirements: React.ReactNode;
  children: React.ReactNode;
}) {
  return <article className="release-entry" id={id} aria-labelledby={`${id}-title`} tabIndex={-1}>
    <div>
      <h2 className="release-version" id={`${id}-title`}>{platform} <span>v{version}</span></h2>
      <div className="release-date">
        <span>Latest release</span>
        <time dateTime="2027-01-01">1 Jan 2027</time>
      </div>
      <p className="release-requirements">{requirements}</p>
      <nav className="release-files" aria-label={`${platform} downloads and checksums`}>
        {files.map(({label,path}) => <a key={path} className="text-link" href={path}>{label}</a>)}
      </nav>
    </div>
    <div>{children}</div>
  </article>;
}

export default function Releases() {
  return <main id="main" className="releases shell">
    <div className="release-heading">
      <h1>Releases</h1>
      <div className="hero-actions">
        <a className="text-link" href="#archive">Previous versions</a>
        <a className="text-link" href={`${REPO}/releases`}>GitHub releases</a>
      </div>
    </div>
    <nav className="release-platforms" aria-label="Jump to platform">
      <a className="text-link" href={`#v${VERSION}`}>Linux</a>
      <a className="text-link" href="#mac">macOS</a>
      <a className="text-link" href="#windows">Windows</a>
      <a className="text-link" href="#android">Android</a>
      <a className="text-link" href="#connect">Connect</a>
    </nav>
    <LatestRelease id={`v${VERSION}`} platform="Linux" version={VERSION} files={LINUX_FILES}
      requirements="x86_64 · AppImage, DEB or RPM">
      <h3>Clearer charts in smaller windows</h3>
      <ul>
        <li>Read the full minute labels on weekly and monthly charts. Select an hour in Insights to inspect it.</li>
        <li>Turn on the timer and Focus statistics in Settings → Focus. Focus starts off by default. Your history stays intact.</li>
        <li><a href="/demo">Try the dashboard</a> with sample data. Restart your collector after updating.</li>
      </ul>
      <p className="release-requirements">Installs the AppImage and starts recording now and at login. Requires glibc, GTK 3, WebKitGTK 4.1 and Python 3.10+. <Link href="/docs/start">Check your desktop setup</Link>.</p>
      <CodeBlock label="Linux x86_64 / AppImage" code={INSTALL} />
      <div className="hero-actions">
        <Link className="text-link" href="/#download">Install with curl</Link>
        <a className="text-link" href={RELEASE}>Release files</a>
        <Link className="text-link" href="/docs/updating">Update safely</Link>
      </div>
    </LatestRelease>
    <LatestRelease id="mac" platform="macOS" version={MAC_VERSION} files={MAC_FILES}
      requirements={<>No Apple Developer ID or notarization. Read the <Link href="/docs/mac">first launch instructions</Link> before opting in.</>}>
      <h3>More room for your day</h3>
      <ul>
        <li>Get an alert for the next Mac release. Open Settings → Updates for the manual install steps.</li>
        <li>See more of the dashboard in a narrow window. In Settings → Mappings, the field labels stay visible while you edit.</li>
        <li>Record app time and network traffic after you sign in. Window titles are optional.</li>
      </ul>
      <p className="release-requirements">Requires macOS 13 or later. Tested on macOS 15. <Link href="/docs/mac#update">Update an existing installation</Link>.</p>
      <CodeBlock label="Mac / Apple Silicon or Intel" code={MAC_INSTALL} />
    </LatestRelease>
    <LatestRelease id="windows" platform="Windows" version={WINDOWS_VERSION} files={WINDOWS_FILES}
      requirements={<>The x64 installer is unsigned. <Link href="/docs/windows">Check the download or install with PowerShell</Link>.</>}>
      <h3>Inspect traffic and work from the tray</h3>
      <ul>
        <li>Use the x64 setup file to install the dashboard and recorder for your account. The compact layout keeps the chart scale legible when you snap the window to one side.</li>
        <li>Open Settings → General → Record at login to record app time and window titles, even with the dashboard closed.</li>
        <li>Choose Enable per-app usage in Dataflow and approve the helper for this recorder session. Adapter totals remain available without approval.</li>
        <li>Close to the tray, then use the icon to reopen, refresh or quit the dashboard. Update alerts work while it runs.</li>
      </ul>
    </LatestRelease>
    <LatestRelease id="android" platform="Android" version={ANDROID_VERSION} files={ANDROID_FILES}
      requirements={<>Android 10 or later<br />arm64-v8a, armeabi-v7a, x86_64</>}>
      <h3>Screen time on your phone</h3>
      <ul>
        <li>Install the signed APK and follow <Link href="/docs/android">Android setup</Link> to give HyprTrack Usage Access.</li>
        <li>Choose Skip for now to track your phone on its own. Tap an hour to see what you used, or open Settings → Widgets to choose a home screen widget.</li>
        <li>To see phone and desktop time together, install the separate desktop companion and <Link href="/docs/connect">pair your devices</Link>.</li>
      </ul>
      <CodeBlock label="APK SHA-256" code={ANDROID_SHA256} />
      <a className="text-link" href={ANDROID_RELEASE}>Android release files</a>
    </LatestRelease>
    <LatestRelease id="connect" platform="Connect" version={CONNECT_VERSION} files={CONNECT_FILES}
      requirements={<>Optional desktop companion. Windows builds are unsigned. Mac builds have no Apple Developer ID or notarization. <Link href="/docs/connect#download">Check the file before you open it</Link>.</>}>
      <h3>One total across two screens</h3>
      <p>Pair your phone with a QR code. If you use both screens for the same ten minutes, Combined counts ten minutes. Each device keeps its own history.</p>
      <ul>
        <li>Install HyprTrack on both devices. Extract Connect on your computer and choose Local network only on both devices to pair over Wi-Fi.</li>
        <li>The computer can share reports while awake and locked. Switch sharing off to pause access, or revoke a device to remove its pairing.</li>
      </ul>
      <div className="hero-actions">
        <Link className="text-link" href="/docs/connect">Set up Connect</Link>
        <a className="text-link" href={`${REPO}/releases/tag/connect-v${CONNECT_VERSION}`}>Connect release files</a>
      </div>
    </LatestRelease>
    <section className="archive" id="archive" aria-labelledby="archive-title">
      <h2 id="archive-title">Previous versions</h2>
      <Release version="v2.4.1" date="31 Dec 2026" title="Update alerts and a closer look at your day">
        <ul><li>Get one notification per new desktop version while HyprTrack runs. Manage alerts in Settings → Updates.</li><li>Pick an hour in Insights and search all applications, even when only the first 50 appear.</li></ul>
      </Release>
      <Release version="v2.4.0" date="30 Dec 2026" title="More Linux desktops and simpler settings">
        <ul><li>Added X11, Sway, niri and compatible wlroots desktops alongside Hyprland. GNOME and Plasma on Wayland use an optional bridge.</li><li>Moved Dataflow above Activity and made productive apps searchable in Settings.</li></ul>
      </Release>
      <Release version="v2.3.0" date="28 Dec 2026" title="HyprTrack Wrapped and history controls">
        <ul><li>Open Wrapped on December 30 and 31, India time. See your top apps, longest streak and busiest hour. Copy your snapshot or save a portrait or landscape PNG in light or dark mode.</li><li>Smart storage keeps three calendar months of screen-time detail and 30 days of network detail. Daily totals stay on your device. Settings also offers Keep everything and Privacy mode.</li><li>Long reports run in the background, and fast searches skip obsolete requests.</li><li>After launching the update, restart the collector or sign out and back in to apply the new storage settings.</li></ul>
      </Release>
      <Release version="v2.2.9" date="28 Dec 2026" title="Faster reports with less memory">
        <ul><li>Activity filters results earlier and formats only the sessions on the page you open.</li><li>Insights uses less memory when comparing long periods, and Applications counts sessions while adding up time.</li><li>Overview and Dataflow do less work to calculate rankings and network totals.</li><li>The tracker reads window details directly from Hyprland, and paused timers sleep between changes.</li></ul>
      </Release>
      <Release version="v2.2.8" date="27 Dec 2026" title="Lighter background tracking and faster network recovery">
        <ul><li>The collector wakes less often when idle and does less work when only a few apps transfer data.</li><li>Network tracking reconnects sooner when you switch adapters.</li><li>Starting the collector while locked no longer adds screen time to the last focused window.</li><li>Daily summaries take less CPU to prepare. You still keep 30 full days of detail plus today.</li></ul>
      </Release>
      <Release version="v2.2.7" date="14 Dec 2026" title="Keep network usage through collector restarts">
        <ul><li>The collector saves traffic it has already read when NetHogs exits, even if SQLite is briefly locked.</li><li>Network coverage ends at the last signal from NetHogs, so downtime stays visible as a gap.</li></ul>
      </Release>
      <Release version="v2.2.6" date="7 Dec 2026" title="Faster dashboards, steadier tracking">
        <p>Overview and Insights refresh without replaying chart animations when the plotted values stay the same.</p><ul><li>Overview, Insights, Applications and Dataflow read less data to produce the same totals and rankings.</li><li>Screen-time and network tracking recover from more temporary connection and database interruptions.</li><li>Older detail still rolls into daily totals, and selected-day rankings stay current after a refresh.</li></ul>
      </Release>
      <Release version="v2.2.3" date="25 Nov 2026" title="Safer network capture and release history">
        <ul><li>The network helper checks permissions before setting capture capabilities, and the collector uses the trusted helper path.</li><li>Release history in Settings shows what changed in each installed version.</li><li>The Linux packages, signatures and checksums are available together in a ZIP.</li></ul>
      </Release>
      <Release version="v2.2.2" date="27 Oct 2026" title="Update progress and release history">
        <p>A simpler sidebar and release notes that only show what changed for you.</p><ul><li>The sidebar keeps the HyprTrack name, with the extra tagline removed.</li><li>What’s New opens once after an update and includes only releases newer than the last recorded version. It is no longer a permanent sidebar tab.</li><li>The top bar shows an update button only when a newer version is available. Settings keeps the installed version and manual checks.</li></ul>
      </Release>
      <Release version="v2.2.1" date="27 Oct 2026" title="Per-app network traffic">
        <p>Dataflow brings per-app downloads and uploads into HyprTrack, alongside the screen-time collector you already use.</p><ul><li>Internet totals group browser tabs under their browser and include system services. Live capture needs the one-time NetHogs setup.</li><li>Overview puts activity first, with internet usage in the top summary row. Focus quality now lives in Insights.</li><li>Detailed internet and screen-time records become permanent daily app summaries after 30 complete days.</li><li>Signed AppImage updates, startup checks, version information in Settings, and an offline What’s New page.</li></ul>
      </Release>
      <Release version="v2.1.0" date="07 Oct 2026" title="A clearer workspace, a little time to focus">
        <p>A full desktop refresh, the six MultiCodex palettes, and a compact Pomodoro timer. Your existing history and preferences stay with you.</p><ul><li>Calmer navigation, a compact metric strip, and cleaner charts and application tables.</li><li>Sage, Ocean, Sand, Rose, Plum, and Orange. Light, dark, or system appearance, with motion that respects your preferences.</li><li>15, 25, 45, and 60 minute focus blocks. Short and long breaks, pause and resume, daily counts, and an optional chime.</li><li>VS Code labels across current and historical activity, including <code>com.microsoft.VSCode</code>.</li><li>Mappings, keybindings, productive app choices, and the original SQLite activity database are retained.</li></ul>
      </Release>
      <Release version="v2.0.3" date="Archive" title="Overview reads the day properly">
        <p>Added the Top 5 applications panel beside focus quality, plus drill-downs from the 7-day and 30-day rhythm chart into each day’s top apps. Kept the existing local database and update flow intact.</p>
      </Release>
      <Release version="v0.2.0" date="Archive" title="Themes and safer upgrades">
        <p>Default Notion and Instagram mappings, sturdier loading states, responsive layouts, and a safer upgrade guide that checks the collector database after replacement.</p>
      </Release>
    </section>
  </main>;
}

function Release({version,date,title,children}: {
  version:string; date:string; title:string; children:React.ReactNode
}) {
  return <details id={version}>
    <summary>
      <span className="previous-version">{version}</span>
      <span className="previous-title">{title}</span>
      <span className="previous-date">{date}</span>
      <span className="disclosure" aria-hidden="true" />
    </summary>
    <div className="release-notes">
      {children}
      {["v2.3.0", "v2.4.0", "v2.4.1"].includes(version) && <a className="text-link" href={`${REPO}/releases/tag/${version}`}>Release files</a>}
    </div>
  </details>;
}
