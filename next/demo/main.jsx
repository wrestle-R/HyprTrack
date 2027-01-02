import { closingMinute } from "./reports";
import { frame, showMinute } from "./platform";

import { createRoot } from "react-dom/client";
import "@fontsource/bricolage-grotesque/latin-500.css";
import "@fontsource/bricolage-grotesque/latin-600.css";
import "@fontsource/bricolage-grotesque/latin-700.css";
import "@fontsource/outfit/latin-400.css";
import "@fontsource/outfit/latin-500.css";
import "@fontsource/outfit/latin-600.css";
import App from "../../tauri/src/App";
import { version } from "../../tauri/package.json";
import { RELEASE_VERSION_KEY } from "../../tauri/src/hooks/use-release-notice";
import { DEFAULT_PREFERENCES, writePreferences } from "../../tauri/src/lib/preferences";
import { localStorage as demoStorage } from "./memory.js";
import "./screen.css";

// The sample session demonstrates the optional timer. Only the in-memory
// demo store is initialized. Packaged installations wait for explicit opt-in.
demoStorage.setItem(RELEASE_VERSION_KEY, version);
writePreferences({ ...DEFAULT_PREFERENCES, focusEnabled: true });
createRoot(document.getElementById("root")).render(<App externalSkipLink />);

const strip = document.querySelector(".simulation");
const playback = document.querySelector("#playback");
const next = document.querySelector("#next-app");
const clock = strip.querySelector("time");
let paused = false;
let timer;

function renderClock() {
  clearTimeout(timer);
  const date = new Date();
  if (!paused) {
    showMinute(date);
    if (!document.hidden) timer = setTimeout(renderClock, 1000 - date.getMilliseconds());
  }
  clock.textContent = paused ? frame.time : frame.time + ":" + String(date.getSeconds()).padStart(2, "0");
  if (clock.dateTime === frame.end && strip.hasAttribute("data-paused") === paused) return;
  const label = paused ? "Go live" : "Pause";
  strip.toggleAttribute("data-paused", paused);
  clock.dateTime = frame.end;
  strip.querySelector(".current-app").textContent = frame.app;
  playback.textContent = label;
  playback.setAttribute("aria-label", label + " simulation");
  next.disabled = frame.now === closingMinute;
}

next.onclick = () => {
  paused = true;
  showMinute(new Date(), frame.next);
  renderClock();
};
playback.onclick = () => {
  paused = !paused;
  renderClock();
};
document.addEventListener("visibilitychange", renderClock);
renderClock();
