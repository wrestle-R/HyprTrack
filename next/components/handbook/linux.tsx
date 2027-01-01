import Link from "next/link";
import { INSTALL, RELEASE, REPO, SITE_URL, VERSION } from "@/lib/site";
import { Command, Platforms, Section } from "./blocks";

const collector = "~/.local/bin/hyprtrack/collector/hyprtrack-monitor.py";
const integrationGuide = `${REPO}/blob/main/collector/LINUX.md`;
const findRecorder = "pgrep -af '[h]yprtrack-monitor[.]py'";
const disable = `curl -fsSL ${SITE_URL}/install.sh | bash -s -- --disable-autostart`;
const autostart = `exec-once = $HOME/.local/bin/hyprtrack/collector/hyprtrack-monitor.py`;
const lua = `hl.on("hyprland.start", function ()
    hl.exec_cmd("$HOME/.local/bin/hyprtrack/collector/hyprtrack-monitor.py")
end)`;

export function GettingStarted() {
  return <>
    <Platforms />
    <Section number="01" title="Check your setup" id="requirements">
      <p>Use an <strong>x86_64 Linux desktop</strong> with glibc, GTK 3, WebKitGTK 4.1 and Python 3.10 or newer with SQLite. The dashboard shows your day. A separate Python collector records your active windows. Neither needs an account or a web server.</p>
      <p>Hyprland, Sway and niri work directly. X11 needs Python Xlib. Other compatible wlroots sessions need <code>wlrctl</code>. On GNOME or Plasma Wayland, set up Python GObject and enable the <a href={integrationGuide}>focus bridge for your desktop</a>.</p>
    </Section>
    <Section number="02" title="Install the AppImage" id="download">
      <p>Review the <a href="/install.sh">installer</a>. Run it as your own user in a desktop terminal. Leave off <code>-s -- --autostart</code> if you only want the dashboard.</p>
      <Command code={INSTALL} label="Linux / Install and launch">
        You should see <code>Verified HyprTrack v{VERSION}</code> and the dashboard should open. With <code>--autostart</code>, recording starts now and at login. <a href="#recording">Check your first session</a>.
      </Command>
      <p>The installer checks the release checksum, saves <code>~/.local/bin/hyprtrack-desktop.AppImage</code> and adds a login entry or a marked block in your compositor config if you chose automatic recording.</p>
      <p>For a manual install, get the <a href={RELEASE}>AppImage, DEB, RPM and checksums</a>.</p>
    </Section>
    <Section number="03" title="Launch the recorder manually" id="launch">
      <p>Skip this if the recorder already started. Otherwise, open HyprTrack Desktop once to install the collector, then run it in a terminal.</p>
      <Command code={collector} label="Linux / Start one recorder">
        The terminal stays busy while you switch apps. Leave it open to record. Press <kbd>Ctrl+C</kbd> to stop.
      </Command>
      <p>See <Link href="/docs/collector#autostart">login and permissions</Link> to set up the bridges or stop automatic recording.</p>
    </Section>
    <Section number="04" title="Check your first session" id="recording">
      <p>Use another app for a minute, then return to Overview. Select Today and refresh. Open Activity and look for the app you just used.</p>
      <p>If Activity is empty, <Link href="/docs/collector#verify">check the recorder and your desktop connection</Link>.</p>
    </Section>
    <Section number="05" title="Make it yours" id="preferences">
      <p>Choose a display mode in Settings → General. Applications ranks your apps and Activity groups your sessions.</p>
      <p>Focus is off by default. For the timer and focus stats, choose <Link href="/docs/appearance#focus">Settings → Focus → Enable Focus</Link>. You can then choose productive apps and a focus threshold.</p>
      <p>To see Android activity in Overview, use <Link href="/docs/connect">Settings → General → Connect phone</Link>.</p>
      <p>Your <Link href="/docs/appearance">appearance settings</Link> and <Link href="/docs/mappings">mappings</Link> stay on this machine. They leave the original activity records intact.</p>
    </Section>
  </>;
}

export function Collector() {
  return <>
    <Section number="01" title="What it records" id="records">
      <p>The Python collector saves application classes, window titles and time intervals in local SQLite. It uses India time, IST <code>+05:30</code>. Hyprland sends window events. Desktops that check periodically can miss brief switches.</p>
      <p>Recording continues after you quit the dashboard. With Focus enabled, the app uses session length and your <Link href="/docs/appearance#focus">focus threshold</Link> to calculate focus quality.</p>
      <p>On Linux, open the dashboard once to install the collector. If you already have automatic recording, <a href="#verify">check the listener</a> before starting another copy.</p>
    </Section>
    <Section number="02" title="Record from a terminal" id="manual">
      <p>Choose one command in your desktop session. For a separate database, replace <code>/path/to/hyprtrack.db</code> with your own path before you run it.</p>
      <Command code={collector} label="Linux / Record continuously">
        The collector runs until you press <kbd>Ctrl+C</kbd>. The dashboard reads this database by default.
      </Command>
      <Command code={`${collector} --once`} label="Linux / Save one sample">
        With a window in focus, the collector writes one sample and exits.
      </Command>
      <Command code={`${collector} --db /path/to/hyprtrack.db`} label="Linux / Separate database">
        The collector writes to that file until you stop it. These samples stay out of the dashboard.
      </Command>
    </Section>
    <Section number="03" title="After a restart" id="autostart">
      <p>With <code>--autostart</code>, recording resumes when you sign in to the graphical desktop. Open the dashboard whenever you want to see your history.</p>
      <h3>XDG desktops</h3>
      <p>Look for HyprTrack recorder in Startup Applications and allow it if prompted. The installer writes <code>~/.config/autostart/hyprtrack-recorder.desktop</code> unless you use a custom XDG config directory.</p>
      <p>GNOME and Plasma on Wayland need an enabled <a href={integrationGuide}>focus bridge</a>. X11 needs Python Xlib. Linux Dataflow needs a separate <a href={`${REPO}/blob/main/collector/setup-network.sh`}>privileged NetHogs setup</a>. The installer never runs sudo.</p>
      <h3>Hyprland, Sway and niri</h3>
      <p>The installer uses the standard compositor config. For linked or custom files, follow the <a href={integrationGuide}>manual setup</a>. Keep one startup entry. If Hyprland already has one, skip both examples below.</p>
      <Command code={autostart} label="Hyprland / Login via hyprland.conf">
        Add this line to your config to start the recorder at the next Hyprland login.
      </Command>
      <Command code={lua} label="Hyprland / Login via Lua">
        Use this instead for <code>hyprland.lua</code>. The recorder starts with your next session.
      </Command>
      <h3>Stop automatic recording</h3>
      <Command code={disable} label="Linux / Remove login entries">
        This removes the installer's startup entries. Manual commands and history stay in place. Sign out to stop the running recorder.
      </Command>
    </Section>
    <Section number="04" title="Check the listener" id="verify">
      <p>Run these checks in a terminal on the desktop you want to track.</p>
      <Command code={findRecorder} label="Linux / Find the recorder">
        Look for one collector process using the default database. No output means the recorder is missing. <a href="#manual">Start it manually</a> to test it.
      </Command>
      <p>Stop any running GNOME or Plasma collector before testing its bridge. Only one listener can receive its calls. Restart the collector after the check.</p>
      <Command code={`${collector} --diagnose`} label="Linux / Test window focus">
        Look for your backend and <code>Focus available.</code> A bridge can take up to ten seconds to respond. This check writes no history and prints no titles.
      </Command>
      <p>If you see <code>No focus</code>, unlock the session and check the bridge or desktop integration. A <code>network</code> backend only records traffic.</p>
    </Section>
  </>;
}

export function Troubleshooting() {
  return <>
    <nav className="handbook-links handbook-symptoms" aria-label="Troubleshooting by symptom">
      <a href="#recording">No activity after login</a>
      <a href="#duplicate">Duplicate collector</a>
      <a href="#tray">Missing tray icon or launcher</a>
      <a href="#report">Something else</a>
    </nav>
    <Section number="01" title="No activity after login" id="recording">
      <p>Check Today in Overview and refresh after switching apps. On <Link href="/docs/windows#login">Windows</Link> or <Link href="/docs/mac#login">Mac</Link>, check Record at login in Settings → General. On Mac, also allow background activity in System Settings.</p>
      <Command code={findRecorder} label="Linux / Check for a recorder">
        Look for a running collector. If the list is empty, open the dashboard once to install the recorder, then <Link href="/docs/start#launch">start it in a terminal</Link>.
      </Command>
      <p>If recording stops after you sign out, check your <Link href="/docs/collector#autostart">startup entry</Link>. On GNOME or Plasma Wayland, check the focus bridge. The installer logs errors in <code>$XDG_STATE_HOME/hyprtrack/recorder.log</code> or <code>~/.local/state/hyprtrack/recorder.log</code>.</p>
    </Section>
    <Section number="02" title="Duplicate collector warning" id="duplicate">
      <p>Check whether Activity already shows new sessions. On Linux, use <code>{findRecorder}</code> to identify the running collector. Leave it alone if it works.</p>
      <p>A lock file beside the database prevents duplicate writers. If you need to restart, stop the old process first. Check for repeated startup commands and keep one entry per database.</p>
    </Section>
    <Section number="03" title="Missing tray icon or launcher" id="tray">
      <p>Check whether your Linux desktop bar has a StatusNotifier-compatible tray. Enable it if needed. With a tray, closing the window hides the dashboard. Use Quit in the tray menu to exit.</p>
      <p>Check that the AppImage is still in its original location and executable. If you moved it, run it once from its new path to refresh the launcher. Use <code>chmod +x</code> on the file if it lost its execute permission.</p>
    </Section>
    <Section number="04" title="Something else" id="report">
      <p>Check the <Link href="/docs/start">supported platform requirements</Link> and your version in Settings → Updates.</p>
      <p>Open a <a href={`${REPO}/issues/new`}>GitHub issue</a> with your app version, steps to reproduce the problem and relevant error text. <strong>Leave out private history.</strong> Use a small example and remove window titles. Never attach your activity database.</p>
    </Section>
  </>;
}
