"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import { useEffect, useRef, useState } from "react";
import { DOCS, PLATFORM_VERSIONS } from "@/lib/site";

const aliases: Partial<Record<typeof DOCS[number]["slug"],string>> = {
  collector: "autostart auto start auto-start",
  appearance: "pomodoro timer display mode light dark",
  shortcuts: "keybindings hotkeys",
  updating: "backup upgrade restore",
  privacy: "privacy retention storage export",
  performance: "benchmark ram",
  android: "apk phone widgets today all apps activity",
  connect: "connect phone pairing qr code combined tailscale wifi local network direct internet revoke",
};

export function DocsSidebar() {
  const pathname = usePathname();
  const [query,setQuery] = useState("");
  const [open,setOpen] = useState(false);
  const input = useRef<HTMLInputElement>(null);
  const previousPath = useRef(pathname);
  const search = query.trim().toLowerCase();
  const filtered = DOCS.filter(doc =>
    `${doc.title} ${doc.description} ${aliases[doc.slug] ?? ""}`.toLowerCase().includes(search));
  const current = DOCS.find(doc => pathname === `/docs/${doc.slug}`);
  const slug = current?.slug;
  const version = slug === "android" || slug === "mac" || slug === "windows"
    ? PLATFORM_VERSIONS[slug]
    : slug === "start" || slug === "collector" ? PLATFORM_VERSIONS.linux : null;

  useEffect(() => {
    if (open || previousPath.current === pathname) return;
    previousPath.current = pathname;
    if (location.hash) return;
    const heading = document.getElementById("chapter-title");
    heading?.focus({preventScroll:true});
    heading?.scrollIntoView({block:"start",behavior:"instant"});
  }, [open,pathname]);

  return <aside className="docs-sidebar"><div className="docs-sidebar-inner">
    <p className="eyebrow">The handbook</p>
    <button className="docs-menu-button" aria-expanded={open} aria-controls="docs-navigation" onClick={() => setOpen(!open)}>
      <span>{current?.title ?? "The handbook"}</span><span>{open ? "Close −" : "Chapters +"}</span>
    </button>
    <div id="docs-navigation" className={`docs-sidebar-content ${open ? "is-open" : ""}`}>
      <div className="chapter-filter">
        <label className="sr-only" htmlFor="docs-search">Find a chapter</label>
        <input ref={input} id="docs-search" type="search" className="docs-search" placeholder="Find a chapter"
          value={query} onChange={e => setQuery(e.target.value)} />
        {query && <button type="button" aria-label="Clear chapter search" onClick={() => {
          setQuery("");
          input.current?.focus();
        }}>×</button>}
      </div>
      <nav className="docs-links" aria-label="Documentation chapters">
        {filtered.map(doc => <Link key={doc.slug} href={`/docs/${doc.slug}`}
          aria-current={doc === current ? "page" : undefined}
          onNavigate={() => {
            setOpen(false);
            setQuery("");
          }}>{doc.title}</Link>)}
      </nav>
      {!filtered.length && <p className="docs-no-results" role="status">No matching chapter. Try “collector” or “focus”.</p>}
    </div>
    <Link href="/releases" className="mono docs-sidebar-version">{!version ? "All releases" : `Handbook for v${version}`}</Link>
  </div></aside>;
}
