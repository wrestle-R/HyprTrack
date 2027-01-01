import Link from "next/link";
import { REPO } from "@/lib/site";
import { Mark } from "./icons";

export function SiteFooter() {
  return <footer className="site-footer shell">
    <Link className="brand" href="/"><Mark /><span>HyprTrack.</span></Link>
    <p>For Linux, Mac, Windows and Android.<br />Open to everyone.</p>
    <nav aria-label="Footer navigation">
      <span><Link href="/docs">Docs</Link><Link href="/docs/privacy">Your data</Link></span>
      <span><Link href="/releases">Releases</Link><a href={REPO}>GitHub</a></span>
    </nav>
    <a href={`${REPO}/blob/main/LICENSE`} className="mono footer-license">MIT License</a>
  </footer>;
}
