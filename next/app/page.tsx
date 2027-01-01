import type { Metadata } from "next";
import { QuickStart } from "@/components/quick-start";
import { DayDial } from "@/components/day-dial";
import { ProductExplorer } from "@/components/product-explorer";
import { ANDROID_VERSION, VERSION } from "@/lib/site";

export const metadata: Metadata = { alternates:{canonical:"/"} };

export default function Home() {
  return <main id="main">
    <section className="hero shell" aria-labelledby="hero-title">
      <div className="hero-copy">
        <p className="eyebrow">Your day, in view.</p>
        <h1 id="hero-title">Time leaves<br />a <em>trace.</em></h1>
        <p className="hero-description">A quiet record of where your day goes.<br className="desktop-break" /> For Linux, Mac, Windows and Android.</p>
        <div className="hero-actions">
          <a className="text-link" href="#download">Get HyprTrack</a>
          <a className="text-link" href="/demo">Try the demo</a>
          <a className="text-link" href="#features">Features</a>
        </div>
        <p className="hero-platform mono">Desktop v{VERSION} · Android v{ANDROID_VERSION} · Free</p>
      </div>
      <DayDial />
      <div className="principles"><div>Local by default.</div><div>One day, two screens.</div><div>Open source, always.</div></div>
    </section>
    <section id="features" className="features-section shell section-space" aria-labelledby="features-title">
      <div className="section-heading"><div><p className="eyebrow">01 / The record</p><h2 id="features-title">Your day.<br /><em>In detail.</em></h2></div><p>Catch the patterns you usually miss. Explore your applications, activity, and focus without sending your day to someone else’s server.</p></div>
      <ProductExplorer />
      <div className="feature-notes"><div><span className="mono">01 / Perspective</span><h3>See both screens.</h3><p>Pair Android in Settings → Devices, then choose Combined in Overview. If you use both screens at once, each minute counts only once.</p></div><div><span className="mono">02 / Continuity</span><h3>Follow the session.</h3><p>The collector follows your active window. Your timeline keeps growing even when the dashboard is closed.</p></div><div><span className="mono">03 / Personal</span><h3>Name it your way.</h3><p>Turn noisy window titles into useful labels. Your mappings update historical views while keeping the raw data intact.</p></div></div>
    </section>
    <QuickStart />
  </main>;
}
