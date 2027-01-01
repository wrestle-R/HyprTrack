import Link from "next/link";
import { PALETTES } from "@/lib/site";
import { Section } from "./blocks";

export function Appearance() {
  return <>
    <Section number="01" title="Set up the dashboard" id="palettes">
      <h3>Settings → General → Appearance</h3>
      <p>Under Color theme, choose {new Intl.ListFormat("en", { type: "disjunction" }).format(PALETTES.map(theme => theme.name))}. These are the same six palettes as MultiCodex. Each works with System, Light or Dark under Display mode.</p>
      <p>Adjust Text size and Sidebar width here too. Small windows show icons only. The header also has a palette picker and a light or dark toggle.</p>
      <h3>Reduced motion in system settings</h3>
      <p>When your operating system requests reduced motion, HyprTrack skips theme animations. Otherwise, changing the theme uses a circular transition or a fade on older WebKit versions.</p>
    </Section>
    <Section number="02" title="What counts as focused time" id="focus">
      <h3>Settings → Focus → Enable Focus</h3>
      <p>Focus is off by default in desktop v2.5.0. Turn it on to see the timer and focus stats. Turning it off resets the timer and keeps your history. The <a href="/demo">interactive demo</a> has Focus on so you can try it.</p>
      <h3>Settings → Focus → Focus threshold</h3>
      <p>Choose 15, 20, 25, 30, 45 or 60 minutes. At 25 minutes, a 20-minute session counts toward screen time but falls short of focused time in Insights. Changing this threshold leaves the timer alone.</p>
      <h3>Settings → Focus → Productive applications</h3>
      <p>Use Apps or Browser to find apps and sites from the last 30 days. Turn on the ones you want to count toward productive time. Matching titles share a setting across apps and browsers.</p>
    </Section>
    <Section number="03" title="Run a timer" id="pomodoro">
      <h3>Header → Pomodoro timer → Focus length</h3>
      <p>Pick 15, 25, 45 or 60 minutes, then choose Start focus. Pause and resume as needed. The timer remembers its deadline across page changes, hiding the window and reopening the app.</p>
      <h3>Pomodoro timer → Short break</h3>
      <p>Choose Start short break for five minutes. After every fourth completed focus block, the timer offers a 15-minute Long break. Breaks wait for you to start them.</p>
      <p>The timer counts completed sessions each day and can play a Gentle chime while the app runs. It works without the collector.</p>
    </Section>
  </>;
}

export function Mappings() {
  return <>
    <Section number="01" title="Give a title a shorter name" id="labels">
      <p>Open Mappings and look for the built-in GitHub rule. HyprTrack looks for the match text anywhere in the title and shows the display label in your reports.</p>
      <dl className="handbook-mapping">
        <div><dt>Match text</dt><dd><code>github</code></dd></div>
        <div><dt>Display label</dt><dd>GitHub</dd></div>
        <div><dt>Raw title (unchanged)</dt><dd>Fix the monthly activity chart · Pull request #42 · HyprTrack · GitHub | Firefox</dd></div>
      </dl>
      <p>Choose Add mapping to make your own. Fill in both fields, then choose Save mappings. Each match text must be unique. Matching ignores case and tries your custom rules first.</p>
    </Section>
    <Section number="02" title="What changes in your history" id="history">
      <p>Editing, enabling or disabling a rule changes labels in current and past reports. <strong>The original window title stays in SQLite</strong> with the app class until that detailed record expires.</p>
      <p>Mappings live in your local desktop preferences. <Link href="/docs/updating#backup">Back up your preferences and database together</Link> before moving or updating the app.</p>
    </Section>
    <Section number="03" title="VS Code stays VS Code" id="vscode">
      <p>Aliases such as <code>com.microsoft.VSCode</code> appear as <strong>VS Code</strong> in current and historical reports. Custom title mappings still take priority.</p>
      <p>If you rename a productive app or site, check its new label in <Link href="/docs/appearance#focus">Settings → Focus</Link>.</p>
    </Section>
  </>;
}

const shortcuts = [
  ["Open Overview", "Ctrl+Alt+1"],
  ["Open Applications", "Ctrl+Alt+2"],
  ["Open Activity", "Ctrl+Alt+3"],
  ["Open Mappings", "Ctrl+Alt+4"],
  ["Open Settings", "Ctrl+Alt+5"],
  ["Open Keybindings", "Ctrl+Alt+K"],
  ["Refresh data", "Ctrl+Alt+R"],
  ["Toggle auto-refresh", "Ctrl+Alt+A"],
  ["Use Today range", "Ctrl+Alt+Shift+1"],
  ["Use 7-day range", "Ctrl+Alt+Shift+2"],
  ["Use 30-day range", "Ctrl+Alt+Shift+3"],
  ["Focus page search", "Ctrl+Alt+F"],
  ["Toggle theme", "Ctrl+Alt+T"],
];

export function Shortcuts() {
  return <>
    <Section number="01" title="Default shortcuts" id="defaults">
      <p>Shortcuts work while the HyprTrack desktop window has focus. The <a href="/demo">interactive demo</a> uses fixed sample data and hides the auto-refresh switch.</p>
      <dl className="handbook-shortcuts">
        {shortcuts.map(([action, chord]) => <div key={action}>
          <dt>{action}</dt>
          <dd><kbd>{chord}</kbd></dd>
        </div>)}
      </dl>
    </Section>
    <Section number="02" title="Change a shortcut" id="customize">
      <p>Open Keybindings, select a shortcut and press the new combination. Use Ctrl or Alt. Press Escape to cancel. HyprTrack rejects Super or Meta and flags duplicates. Resolve any conflicts, then choose Save keybindings.</p>
      <p>Clear a binding to disable its shortcut, or choose Restore defaults to reset the whole list. Save your changes.</p>
    </Section>
  </>;
}
