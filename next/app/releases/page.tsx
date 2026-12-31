import type { Metadata } from "next";
import Link from "next/link";
import { CodeBlock } from "@/components/code-block";
import { INSTALL, LINUX_FILES, RELEASE, REPO, VERSION } from "@/lib/site";

export const metadata:Metadata = {title:"Releases",description:"What’s new in HyprTrack Desktop. Download the latest release and keep your existing history.",alternates:{canonical:"/releases"}};

export default function Releases() {
  return <main id="main" className="releases shell"><p className="eyebrow">The changelog</p><h1>Still finding<br /><em>our rhythm.</em></h1><p className="releases-intro">Small improvements. A clearer picture.<br />Here’s what’s new in HyprTrack.</p>
    <article className="release-entry">
      <div>
        <div className="release-version">
          <strong>v{VERSION}</strong>
          <span className="mono current">Current release</span>
          <span className="mono">30 Dec 2026</span>
        </div>
        <nav className="release-files" aria-label="Linux packages and checksums">
          {LINUX_FILES.map(({label,path}) => <a key={path} className="text-link" href={path}>{label}</a>)}
        </nav>
      </div>
      <div>
        <h2>More Linux desktops, simpler settings.</h2>
        <ul>
          <li>Keep your Hyprland setup or track activity on X11, Sway, niri and compatible wlroots desktops. GNOME and Plasma on Wayland need a <Link href="/docs/collector">focus&nbsp;bridge</Link>.</li>
          <li>Search productive apps in Focus and compare storage options in History. Dataflow sits above Activity.</li>
          <li>Upgrading? Open the new app, then restart the collector or sign out and back in.</li>
        </ul>
        <CodeBlock label="Linux x86_64 / AppImage" code={INSTALL} />
        <p className="release-requirements">The command installs the AppImage and starts recording now and at login. You’ll need glibc, GTK 3, WebKitGTK 4.1 and Python 3.10+. <Link href="/docs/start">Check your desktop setup</Link>.</p>
        <div className="hero-actions">
          <Link className="text-link" href="/#download">Install with curl</Link>
          <a className="text-link" href={RELEASE}>Release files</a>
          <Link className="text-link" href="/docs/updating">Update safely</Link>
        </div>
      </div>
    </article>
    <article className="release-entry"><div className="release-version"><strong>v2.3.0</strong><span className="mono">Previous release</span><span className="mono">28 Dec 2026</span></div><div><h2>HyprTrack Wrapped and history controls.</h2><ul><li>Open Wrapped on December 30 and 31, India time. See your top apps, longest streak and busiest hour. Copy your snapshot or save a portrait or landscape PNG in light or dark mode.</li><li>Smart storage keeps three calendar months of screen-time detail and 30 days of network detail. Daily totals stay on your device. Settings also offers Keep everything and Privacy mode.</li><li>Long reports run in the background, and fast searches skip obsolete requests.</li><li>After launching the update, restart the collector or sign out and back in to apply the new storage settings.</li></ul><a className="text-link" href={`${REPO}/releases/tag/v2.3.0`}>Release files</a></div></article>
    <article className="release-entry"><div className="release-version"><strong>v2.2.9</strong><span className="mono">Previous release</span><span className="mono">28 Dec 2026</span></div><div><h2>Faster reports with less memory.</h2><ul><li>Activity filters results earlier and formats only the sessions on the page you open.</li><li>Insights uses less memory when comparing long periods, and Applications counts sessions while adding up time.</li><li>Overview and Dataflow do less work to calculate rankings and network totals.</li><li>The tracker reads window details directly from Hyprland, and paused timers sleep between changes.</li></ul></div></article>
    <article className="release-entry"><div className="release-version"><strong>v2.2.8</strong><span className="mono">Previous release</span><span className="mono">27 Dec 2026</span></div><div><h2>Lighter background tracking and faster network recovery.</h2><ul><li>The collector wakes less often when idle and does less work when only a few apps transfer data.</li><li>Network tracking reconnects sooner when you switch adapters.</li><li>Starting the collector while locked no longer adds screen time to the last focused window.</li><li>Daily summaries take less CPU to prepare. You still keep 30 full days of detail plus today.</li></ul></div></article>
    <article className="release-entry"><div className="release-version"><strong>v2.2.7</strong><span className="mono">Previous release</span><span className="mono">14 Dec 2026</span></div><div><h2>Keep network usage through collector restarts.</h2><ul><li>The collector saves traffic it has already read when NetHogs exits, even if SQLite is briefly locked.</li><li>Network coverage ends at the last signal from NetHogs, so downtime stays visible as a gap.</li></ul></div></article>
    <article className="release-entry"><div className="release-version"><strong>v2.2.6</strong><span className="mono">Previous release</span><span className="mono">7 Dec 2026</span></div><div><h2>Faster dashboards, steadier tracking.</h2><p>Overview and Insights refresh without replaying chart animations when the plotted values stay the same.</p><ul><li>Overview, Insights, Applications and Dataflow read less data to produce the same totals and rankings.</li><li>Screen-time and network tracking recover from more temporary connection and database interruptions.</li><li>Older detail still rolls into daily totals, and selected-day rankings stay current after a refresh.</li></ul></div></article>
    <article className="release-entry"><div className="release-version"><strong>v2.2.3</strong><span className="mono">Previous release</span><span className="mono">25 Nov 2026</span></div><div><h2>Safer network capture and release history.</h2><ul><li>The network helper checks permissions before setting capture capabilities, and the collector uses the trusted helper path.</li><li>Release history in Settings shows what changed in each installed version.</li><li>The Linux packages, signatures and checksums are available together in a ZIP.</li></ul></div></article>
    <article className="release-entry"><div className="release-version"><strong>v2.2.2</strong><span className="mono">Previous release</span><span className="mono">27 Oct 2026</span></div><div><h2>Updates, without the clutter.</h2><p>A simpler sidebar and release notes that only show what changed for you.</p><ul><li>The sidebar keeps the HyprTrack name, with the extra tagline removed.</li><li>What’s New opens once after an update and includes only releases newer than the last recorded version. It is no longer a permanent sidebar tab.</li><li>The top bar shows an update button only when a newer version is available. Settings keeps the installed version and manual checks.</li></ul></div></article>
    <article className="release-entry"><div className="release-version"><strong>v2.2.1</strong><span className="mono">Previous release</span><span className="mono">27 Oct 2026</span></div><div><h2>Every byte has a place now.</h2><p>Dataflow brings per-app downloads and uploads into HyprTrack, alongside the screen-time collector you already use.</p><ul><li>Internet totals group browser tabs under their browser and include system services. Live capture needs the one-time NetHogs setup.</li><li>Overview puts activity first, with internet usage in the top summary row. Focus quality now lives in Insights.</li><li>Detailed internet and screen-time records become permanent daily app summaries after 30 complete days.</li><li>Signed AppImage updates, startup checks, version information in Settings, and an offline What’s New page.</li></ul></div></article>
    <article className="release-entry"><div className="release-version"><strong>v2.1.0</strong><span className="mono">Previous release</span><span className="mono">07 Oct 2026</span></div><div><h2>A clearer workspace,<br />a little time to focus.</h2><p>A full desktop refresh, the six MultiCodex palettes, and a compact Pomodoro timer. Your existing history and preferences stay with you.</p><ul><li>Calmer navigation, a compact metric strip, and cleaner charts and application tables.</li><li>Sage, Ocean, Sand, Rose, Plum, and Orange. Light, dark, or system appearance, with motion that respects your preferences.</li><li>15, 25, 45, and 60 minute focus blocks. Short and long breaks, pause and resume, daily counts, and an optional chime.</li><li>VS Code labels across current and historical activity, including <code>com.microsoft.VSCode</code>.</li><li>Mappings, keybindings, productive app choices, and the original SQLite activity database are retained.</li></ul></div></article>
    <article className="release-entry"><div className="release-version"><strong>v2.0.3</strong><span className="mono">Previous release</span></div><div><h2>Overview reads the day properly.</h2><p>Added the Top 5 applications panel beside focus quality, plus drill-downs from the 7-day and 30-day rhythm chart into each day’s top apps. Kept the existing local database and update flow intact.</p></div></article>
    <article className="release-entry"><div className="release-version"><strong>v0.2.0</strong><span className="mono">From the archive</span></div><div><h2>The dashboard keeps growing.</h2><p>Default Notion and Instagram mappings, sturdier loading states, responsive layouts, and a safer upgrade guide that checks the collector database after replacement.</p><a href={`${REPO}/releases`} className="text-link" style={{marginTop:24}}>Browse every release</a></div></article>
  </main>;
}
