import type { Metadata } from "next";
import Link from "next/link";
import { DayDial } from "@/components/day-dial";
import { ProductExplorer } from "@/components/product-explorer";
import { CodeBlock } from "@/components/code-block";
import { INSTALL, LINUX_FILES, VERSION } from "@/lib/site";

export const metadata: Metadata = { alternates: { canonical: "/" } };

export default function Home() {
  return <main id="main">
    <section className="hero shell" aria-labelledby="hero-title">
      <Link className="version-link" href="/releases">What’s new in v{VERSION}</Link>
      <h1 id="hero-title">Screen time for <br /><em>every desktop</em><span>.</span></h1>
      <p className="hero-description">HyprTrack shows how much time you spend in each app, when you focus and how much data you use. Your history stays on your computer.</p>
      <div className="platform-status">
        <a href="#packages">Linux x86_64 <span>Available</span></a>
        <Link href="/docs/mac">Mac <span>In testing</span></Link>
        <span>Windows <span>Planned</span></span>
      </div>
      <div className="quick-install" id="download">
        <CodeBlock code={INSTALL} label="Quick start / Linux x86_64" />
        <div className="hero-actions">
          <a className="text-link" href="#download">Install with curl</a>
          <Link className="text-link" href="/docs/start">Setup guide</Link>
          <a className="text-link" href="#packages">Linux packages</a>
        </div>
      </div>
    </section>
    <section id="features" className="showcase shell" aria-label="HyprTrack desktop preview">
      <ProductExplorer />
    </section>
    <section className="sample-section shell" aria-labelledby="sample-title">
      <DayDial />
    </section>
    <section id="packages" className="install-section shell" aria-labelledby="install-title">
      <div>
        <p className="eyebrow">HyprTrack v{VERSION}</p>
        <h2 id="install-title">Install on Linux</h2>
        <p>Run the <a href="#download">curl command</a> in a desktop terminal. It checks the AppImage and starts recording app names and window titles now and at sign-in.</p>
        <p>Prefer manual startup? Leave off <code>-s -- --autostart</code>. Only the recorder needs to run in the background.</p>
        <div className="hero-actions">
          <a className="text-link" href="/install.sh">Read the script</a>
          <Link className="text-link" href="/docs/collector">Login and permissions</Link>
        </div>
      </div>
      <div>
        <h3>Linux x86_64</h3>
        <p>You’ll need glibc, GTK 3, WebKitGTK 4.1 and Python 3.10+. GNOME and Plasma on Wayland also need a <Link href="/docs/collector">focus bridge</Link>.</p>
        <div className="file-list">
          {LINUX_FILES.map(({label,path,description}) => <a key={path} href={path}>
            <span className="text-link">{label}</span><span>{description}</span>
          </a>)}
        </div>
        <p className="platform-note">Apple Silicon and Intel builds are in <Link href="/docs/mac">Mac testing</Link>.</p>
      </div>
    </section>
  </main>;
}
