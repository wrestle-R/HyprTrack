"use client";

import Image from "next/image";
import { VERSION } from "@/lib/site";
import { useEffect, useRef, useState } from "react";
import dark from "@/public/images/dark_screenshot.png";
import light from "@/public/images/light_screenshot.png";
import focus from "@/public/images/pomodoro_screenshot.png";
import lightFocus from "@/public/images/pomodoro_light_screenshot.png";

import lightSettings from "@/public/images/settings_light_screenshot.png";
import darkSettings from "@/public/images/settings_dark_screenshot.png";

const views = [
  { title: "The big picture", lightImage: light, darkImage: dark, caption: "Overview", description: "See when you were active, which apps took the most time and how much data you used.", alt: "overview showing Your screen time, top application, active streak, internet usage and hourly activity" },
  { title: "Make it yours", lightImage: lightSettings, darkImage: darkSettings, caption: "Settings", description: "Choose a color theme, text size and sidebar width. Set the date range you want to see when you open the dashboard.", alt: "settings on the General tab with display mode, color themes, text size and sidebar width" },
  { title: "Time to focus", lightImage: lightFocus, darkImage: focus, caption: "Pomodoro", description: "Turn on Focus in Settings to add a timer to the toolbar. Choose a focus block and take a break when it ends.", alt: "Pomodoro with the compact desktop timer controls open" },
];

export function ProductExplorer() {
  const [index, setIndex] = useState(0);
  const [orientation, setOrientation] = useState<"horizontal" | "vertical">("vertical");
  const dialog = useRef<HTMLDialogElement>(null);
  const [enlarged, setEnlarged] = useState<"light" | "dark" | null>(null);
  const selected = views[index];
  const buttons = useRef<(HTMLButtonElement | null)[]>([]);
  useEffect(() => {
    const media = window.matchMedia("(max-width: 900px)");
    const update = () => setOrientation(media.matches ? "horizontal" : "vertical");
    update(); media.addEventListener("change",update);
    return () => media.removeEventListener("change",update);
  },[]);
  return <div className="product-explorer">
    <div className="product-frame" id="product-panel" role="tabpanel" aria-labelledby={`product-tab-${index}`}>
      <div className="product-chrome"><span><i /><i /><i /></span><span className="mono">HyprTrack Desktop / v{VERSION}</span></div>
      {views.map((view, i) => <div key={view.title} hidden={index !== i}>
        {(["light", "dark"] as const).map(mode => <Image key={mode} src={mode === "light" ? view.lightImage : view.darkImage} alt={`HyprTrack ${mode} ${view.alt}`} sizes="(max-width: 900px) 95vw, 76vw" loading="eager" placeholder="blur" className={`product-image theme-preview-${mode}`} />)}
      </div>)}
      <div className="product-caption"><span className="mono">{views[index].caption} · <span className="theme-preview-light">light mode</span><span className="theme-preview-dark">dark mode</span></span><span>App screenshot · sample data</span></div>
    </div>
    <div className="product-selector">
      <div role="tablist" aria-label="App previews" aria-orientation={orientation} onKeyDown={e => {
        if (!["ArrowDown","ArrowUp","ArrowRight","ArrowLeft","Home","End"].includes(e.key)) return;
        e.preventDefault();
        const next = e.key === "Home" ? 0 : e.key === "End" ? 2 : (index + (["ArrowDown","ArrowRight"].includes(e.key) ? 1 : 2)) % 3;
        setIndex(next); buttons.current[next]?.focus();
      }}>{views.map((view,i) => <button key={view.title} ref={el => { buttons.current[i] = el; }} id={`product-tab-${i}`} role="tab" aria-selected={index === i} aria-controls="product-panel" tabIndex={index === i ? 0 : -1} onClick={() => setIndex(i)} className={index === i ? "selected" : ""}><span className="mono">0{i+1}</span><span>{view.title}</span></button>)}</div>
      <p aria-live="polite">{selected.description}</p>
      <div className="preview-actions">
        <button className="text-link" type="button" aria-haspopup="dialog" onClick={() => {
          setEnlarged(document.documentElement.dataset.theme === "dark" ? "dark" : "light");
          dialog.current?.showModal();
        }}>View full size</button>
        <a href="/demo" className="text-link">Try the interactive demo</a>
      </div>
    </div>
    <dialog ref={dialog} className="preview-dialog" aria-labelledby="preview-title" onClose={() => setEnlarged(null)}>
      <div className="preview-toolbar">
        <span id="preview-title">{selected.caption} · Sample data</span>
        <button type="button" className="text-link" onClick={() => dialog.current?.close()}>Close</button>
      </div>
      {enlarged && <div className="preview-scroll" tabIndex={0} role="region" aria-label="Full-size screenshot">
        <Image unoptimized loading="eager" src={enlarged === "dark" ? selected.darkImage : selected.lightImage} alt={`HyprTrack ${enlarged} ${selected.alt}`} />
      </div>}
    </dialog>
  </div>;
}
