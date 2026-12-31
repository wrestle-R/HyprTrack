import type { Metadata } from "next";
import { QuickStart } from "@/components/quick-start";
import { DayDial } from "@/components/day-dial";
import { ProductExplorer } from "@/components/product-explorer";
import { VERSION } from "@/lib/site";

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
    <QuickStart />
  </main>;
}
