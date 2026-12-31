import type { Metadata } from "next";
import Link from "next/link";
import { DayDial } from "@/components/day-dial";
import { ProductExplorer } from "@/components/product-explorer";
import { CodeBlock } from "@/components/code-block";
import { INSTALL, MAC_INSTALL, VERSION } from "@/lib/site";

export const metadata: Metadata = { alternates:{canonical:"/"} };

export default function Home() {
  return <main id="main">
    <section className="hero shell" aria-labelledby="hero-title">
      <div className="hero-copy"><p className="eyebrow">Your day, in view.</p><h1 id="hero-title">Time leaves<br />a <em>trace.</em></h1><p className="hero-description">A quiet record of where your day goes.<br className="desktop-break" /> For Linux, Mac and Windows.</p><div className="hero-actions"><a className="text-link" href="#download">Get HyprTrack</a><a href="#features" className="text-link">See how it works</a></div><p className="hero-platform mono">v{VERSION} · Linux · Mac · Windows · Free</p></div>
      <DayDial />
      <div className="principles"><div><span className="mono">01</span><span>Local by default.</span></div><div><span className="mono">02</span><span>Six ways to see it.</span></div><div><span className="mono">03</span><span>Open source, always.</span></div></div>
    </section>
    <section id="features" className="features-section shell section-space" aria-labelledby="features-title">
      <div className="section-heading"><div><p className="eyebrow">01 / The record</p><h2 id="features-title">Your day.<br /><em>In detail.</em></h2></div><p>Catch the patterns you usually miss. Explore your applications, activity, and focus without sending your day to someone else’s server.</p></div>
      <ProductExplorer />
      <div className="feature-notes"><div><span className="mono">01 / Perspective</span><h3>Catch the pattern.</h3><p>Daily, weekly, and monthly views reveal when you settle in, what gets your attention, and how your habits shift.</p></div><div><span className="mono">02 / Continuity</span><h3>Follow the session.</h3><p>The collector follows your active window. Your timeline keeps growing even when the dashboard is closed.</p></div><div><span className="mono">03 / Personal</span><h3>Name it your way.</h3><p>Turn noisy window titles into useful labels. Your mappings update historical views while keeping the raw data intact.</p></div></div>
    </section>
    <section id="download" className="install-section shell section-space" aria-labelledby="install-title">
      <div className="install-copy">
        <p className="eyebrow">02 / Install</p>
        <h2 id="install-title">One command.<br /><em>Starts at login.</em></h2>
        <p>Use the Windows installer or run the command for your desktop. On Windows, turn on Record at login in Settings → General. Your history stays on your machine.</p>
        <div className="hero-actions">
          <a className="text-link" href="/windows">Windows installer (.exe)</a>
          <Link className="text-link" href="/releases">Release files</Link>
          <Link className="text-link" href="/docs/mac">Mac setup</Link>
        </div>
      </div>
      <div className="install-terminal">
        <CodeBlock code={INSTALL} label="Quick start / Linux x86_64" />
        <p>Requires glibc, GTK 3, WebKitGTK 4.1 and Python 3.10+. GNOME and Plasma on Wayland need a <Link href="/docs/collector">desktop bridge</Link>.</p>
        <CodeBlock code={MAC_INSTALL} label="Mac / Apple Silicon or Intel" />
        <p>The Mac command opts into a build without Apple Developer ID or notarization. <Link href="/docs/mac">Check the first launch steps</Link> before running it.</p>
        <a className="text-link" href="/install.sh">Read the script</a>
        <p><strong>Windows x64</strong> · The installer is unsigned. <Link href="/docs/windows">Verify the file or install with PowerShell</Link>.</p>
        <p>Screen time for every desktop. Available on Linux x86_64, Mac and Windows x64.</p>
      </div>
    </section>
  </main>;
}
