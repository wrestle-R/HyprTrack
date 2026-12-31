"use client";

import Link from "next/link";
import { useState, useSyncExternalStore } from "react";
import { INSTALL, MAC_INSTALL, WINDOWS_VERSION } from "@/lib/site";
import { CodeBlock } from "./code-block";

const names = { linux: "Linux", mac: "macOS", windows: "Windows" };
type Desktop = keyof typeof names;

function detect(): Desktop | null {
  // Keep detection on this device. iPadOS can advertise itself as a Mac.
  const platform = (navigator as Navigator & { userAgentData?: { platform?: string } }).userAgentData?.platform;
  const identity = [platform, navigator.platform, navigator.userAgent].join(" ");
  if (/Android|iPhone|iPad|iPod|CrOS|Windows Phone|Mobile/i.test(identity)
    || (/Mac/i.test(identity) && navigator.maxTouchPoints > 1)) return null;
  if (/Windows|Win32|Win64/i.test(identity)) return "windows";
  if (/Macintosh|MacIntel|macOS|Mac OS/i.test(identity)) return "mac";
  if (/Linux/i.test(identity) && !/arm|aarch|i[3-6]86/i.test(identity)) return "linux";
  return null;
}

const subscribe = () => () => {};
const server = () => null;

export function QuickStart() {
  const detected = useSyncExternalStore(subscribe, detect, server);
  const [choice, choose] = useState<Desktop>();
  const desktop = choice ?? detected;
  const windows = desktop === "windows";

  return <section id="download" className="install-section shell section-space" aria-labelledby="install-title">
    <div className="install-copy">
      <p className="eyebrow">02 / Install</p>
      <h2 id="install-title">{windows ? "Install on" : desktop ? "One command." : "Choose your"}<br />
        <em>{windows ? "Windows." : desktop ? "Starts at login." : "desktop."}</em></h2>
      <p>{windows ? "Open HyprTrack from Start. Turn on Record at login in Settings → General when you’re ready."
        : desktop ? "Run this in Terminal to start recording now and at login. Your history stays on your computer."
        : "Pick the computer you’ll use with HyprTrack to see its installation steps."}</p>
    </div>
    <div className="install-terminal">
      <div className="platform-picker" role="group" aria-label="Choose your operating system">
        {(Object.keys(names) as Desktop[]).map(os => <button key={os} type="button"
          aria-pressed={desktop === os} onClick={() => choose(os)}>{names[os]}</button>)}
      </div>
      <div className="platform-content" aria-live="polite" key={desktop}>
        {desktop === "linux" && <>
          <CodeBlock code={INSTALL} label="Quick start / Linux x86_64" />
          <p>Requires glibc, GTK 3, WebKitGTK 4.1 and Python 3.10+. GNOME and Plasma on Wayland need a <Link href="/docs/collector">desktop&nbsp;bridge</Link>.</p>
        </>}
        {desktop === "mac" && <>
          <CodeBlock code={MAC_INSTALL} label="Mac / Apple Silicon or Intel" />
          <p>This command accepts a build without Apple Developer ID or notarization. Check the <Link href="/docs/mac">first launch steps</Link> before running it.</p>
        </>}
        {windows && <>
          <div className="code-block">
            <div className="code-header"><span className="mono">Quick start / Windows x64</span><span className="mono">v{WINDOWS_VERSION}</span></div>
            <div className="windows-file"><a className="text-link" href="/windows">Windows installer (.exe)</a></div>
          </div>
          <p>The installer is unsigned. <Link href="/docs/windows">Verify it or install with PowerShell</Link>.</p>
        </>}
        {!desktop && <p>Available for Linux x86_64, Apple Silicon and Intel Macs, and Windows x64.</p>}
      </div>
      <div className="hero-actions">
        {desktop && !windows && <a className="text-link" href="/install.sh">Read the script</a>}
        {windows && <a className="text-link" href="/windowsums">Checksums</a>}
        <Link className="text-link" href="/releases">Release files</Link>
      </div>
    </div>
  </section>;
}
