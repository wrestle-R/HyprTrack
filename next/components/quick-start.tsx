"use client";

import Link from "next/link";
import { useState, useSyncExternalStore } from "react";
import { INSTALL, MAC_INSTALL, PLATFORM_VERSIONS } from "@/lib/site";
import { CodeBlock } from "./code-block";

const names = { linux: "Linux", mac: "macOS", windows: "Windows", android: "Android" };
type Platform = keyof typeof names;

function detect(): Platform | null {
  // Keep detection on this device. iPadOS can advertise itself as a Mac.
  const platform = (navigator as Navigator & { userAgentData?: { platform?: string } }).userAgentData?.platform;
  const identity = [platform, navigator.platform, navigator.userAgent].join(" ");
  if (/iPhone|iPad|iPod|CrOS|Windows Phone/i.test(identity)
    || (/Mac/i.test(identity) && navigator.maxTouchPoints > 1)) return null;
  if (/Android/i.test(identity)) return "android";
  if (/Mobile/i.test(identity)) return null;
  if (/Windows|Win32|Win64/i.test(identity)) return "windows";
  if (/Macintosh|MacIntel|macOS|Mac OS/i.test(identity)) return "mac";
  if (/Linux/i.test(identity) && !/arm|aarch|i[3-6]86/i.test(identity)) return "linux";
  return null;
}

const subscribe = () => () => {};
const server = () => null;

export function PlatformRelease() {
  const os = useSyncExternalStore(subscribe, detect, server);
  return <p className="hero-platform mono">
    {os ? `${names[os]} v${PLATFORM_VERSIONS[os]} · Free` : "Free on desktop and Android"}
  </p>;
}

function InstallCopy({platform}: {platform: Platform | null}) {
  if (!platform) return <>
    <h2 id="install-title">Choose your<br /><em>device.</em></h2>
    <p>Pick your operating system to see the installation steps.</p>
  </>;
  if (platform === "android" || platform === "windows") return <>
    <h2 id="install-title">Install on<br /><em>{names[platform]}.</em></h2>
    <p>{platform === "android"
      ? "Track screen time on your phone. You can use the app on its own or pair it with your desktop."
      : "Open HyprTrack from Start. Turn on Record at login in Settings → General when you’re ready."}</p>
  </>;
  return <>
    <h2 id="install-title">One command.<br /><em>Starts at login.</em></h2>
    <p>Run this in Terminal to start recording now and at login. Your history stays on your computer.</p>
  </>;
}

export function QuickStart() {
  const detected = useSyncExternalStore(subscribe, detect, server);
  const [choice, choose] = useState<Platform>();
  const platform = choice ?? detected;
  const android = platform === "android";
  const windows = platform === "windows";

  return <section id="download" className="install-section shell section-space" aria-labelledby="install-title">
    <div className="install-copy">
      <p className="eyebrow">02 / Install</p>
      <InstallCopy platform={platform} />
    </div>
    <div className="install-terminal">
      <div className="platform-picker" role="group" aria-label="Choose your operating system">
        {(Object.keys(names) as Platform[]).map(os => <button key={os} type="button"
          aria-pressed={platform === os} onClick={() => choose(os)}>{names[os]}</button>)}
      </div>
      <div className="platform-content" aria-live="polite">
        {platform === "linux" && <>
          <p>Requires glibc, GTK 3, WebKitGTK 4.1 and Python 3.10+. GNOME and Plasma on Wayland need a <Link href="/docs/collector">desktop&nbsp;bridge</Link>.</p>
          <CodeBlock code={INSTALL} label="Quick start / Linux x86_64" />
        </>}
        {platform === "mac" && <>
          <p>This command accepts a build without Apple Developer ID or notarization. Check the <Link href="/docs/mac">first launch steps</Link> before running it.</p>
          <CodeBlock code={MAC_INSTALL} label="Mac / Apple Silicon or Intel" />
        </>}
        {windows && <p>The installer is unsigned. <Link href="/docs/windows">Verify it or install with PowerShell</Link>.</p>}
        {android && <p>Requires Android 10 or later. Follow <Link href="/docs/android">Android setup</Link> to verify the signed APK and grant Usage Access.</p>}
        {(android || windows) && <div className="code-block">
          <div className="code-header">
            <span className="mono">Quick start / {android ? "Android 10+" : "Windows x64"}</span>
            <span className="mono">v{PLATFORM_VERSIONS[platform]}</span>
          </div>
          <div className="install-file">{android
            ? <a className="text-link" href="/android">Download Android APK</a>
            : <a className="text-link" href="/windows">Windows installer (.exe)</a>}</div>
        </div>}
        {!platform && <p>Available for Linux x86_64, Apple Silicon and Intel Macs, Windows x64 and Android 10+.</p>}
      </div>
      <nav className="hero-actions" aria-label="Installation resources">
        {(platform === "linux" || platform === "mac") && <a className="text-link" href="/install.sh">Read the script</a>}
        {windows && <a className="text-link" href="/windowsums">Checksums</a>}
        {android && <a className="text-link" href="/androidsum">APK checksum</a>}
        <Link className="text-link" href="/releases">Release files</Link>
        <Link className="text-link" href="/docs/connect">Pair your devices</Link>
      </nav>
    </div>
  </section>;
}
