"use client";

import Image from "next/image";
import { useRef, useState } from "react";
import dark from "@/public/images/dark_screenshot.png";
import light from "@/public/images/light_screenshot.png";
import focus from "@/public/images/pomodoro_screenshot.png";
import lightFocus from "@/public/images/pomodoro_light_screenshot.png";

import lightSettings from "@/public/images/settings_light_screenshot.png";
import darkSettings from "@/public/images/settings_dark_screenshot.png";

const views = [
  { title: "Overview", lightImage: light, darkImage: dark, alt: "overview with screen time, app rankings and hourly usage" },
  { title: "Settings", lightImage: lightSettings, darkImage: darkSettings, alt: "settings with six palettes and text size controls" },
  { title: "Focus timer", lightImage: lightFocus, darkImage: focus, alt: "Pomodoro timer and break settings" },
];

export function ProductExplorer() {
  const [index, setIndex] = useState(0);
  const [enlarged, setEnlarged] = useState(false);
  const buttons = useRef<(HTMLButtonElement | null)[]>([]);
  const dialog = useRef<HTMLDialogElement>(null);
  const current = views[index];
  return <div className="product-explorer">
    <div className="product-toolbar">
      <div role="tablist" aria-label="App previews" onKeyDown={e => {
        if (!["ArrowDown","ArrowUp","ArrowRight","ArrowLeft","Home","End"].includes(e.key)) return;
        e.preventDefault();
        const change = ["ArrowDown","ArrowRight"].includes(e.key) ? 1 : -1;
        const next = e.key === "Home" ? 0 : e.key === "End" ? views.length - 1 : (index + change + views.length) % views.length;
        setIndex(next);
        buttons.current[next]?.focus();
      }}>
        {views.map(({title},i) => <button key={title} ref={el => { buttons.current[i] = el; }}
          id={`product-tab-${i}`} role="tab" aria-selected={index === i} aria-controls="product-panel"
          tabIndex={index === i ? 0 : -1} onClick={() => setIndex(i)}>{title}</button>)}
      </div>
      <div className="product-caption">
        <span className="theme-preview-light">Light<span> mode · Sample data</span></span>
        <span className="theme-preview-dark">Dark<span> mode · Sample data</span></span>
        <button className="expand-preview" aria-label="Enlarge app preview" aria-haspopup="dialog" onClick={() => {setEnlarged(true); dialog.current?.showModal();}}>
          <svg aria-hidden="true" width="17" height="17" viewBox="0 0 20 20" stroke="currentColor" fill="none" strokeWidth="1.7" strokeLinecap="round"><path d="M3 8V3h5m4 0h5v5m0 4v5h-5m-4 0H3v-5"/></svg>
        </button>
      </div>
    </div>
    <div className="product-frame" id="product-panel" role="tabpanel" aria-labelledby={`product-tab-${index}`}>
      {views.map((view, i) => <div key={view.title} hidden={index !== i}>
        {(["light", "dark"] as const).map(mode => <Image key={mode} src={mode === "light" ? view.lightImage : view.darkImage} alt={`HyprTrack ${mode} ${view.alt}`} sizes="(max-width: 1200px) 95vw, 1120px" loading="eager" fetchPriority={i===0 ? "high" : "low"} placeholder="blur" className={`product-image theme-preview-${mode}`} />)}
      </div>)}
    </div>
    <dialog ref={dialog} className="large-preview" aria-label={current.title + " preview"}
      onClose={() => setEnlarged(false)} onClick={e => {
        if (e.target === dialog.current) dialog.current?.close();
      }}>
      <div><strong>{current.title} · Sample data</strong><button onClick={() => dialog.current?.close()}>Close</button></div>
      <div className="large-scroll" tabIndex={0} role="region" aria-label="Full size preview">
        {enlarged && <>
          <img loading="lazy" src={current.lightImage.src} className="theme-preview-light" alt={current.alt} />
          <img loading="lazy" src={current.darkImage.src} className="theme-preview-dark" alt={current.alt} />
        </>}
      </div>
    </dialog>
  </div>;
}
