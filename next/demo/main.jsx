import { closingMinute, openingMinute, frameAt } from "./reports";
import { showMinute } from "./platform";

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
createRoot(document.getElementById("root")).render(<App />);

const strip = document.querySelector(".simulation");
const playback = document.querySelector("#playback");
const next = document.querySelector("#next-app");
let current = frameAt(openingMinute);
let paused = false;
let timer;

function renderClock() {
  const finished = current.now === closingMinute;
  const label = finished ? "Replay" : paused ? "Resume" : "Pause";
  strip.toggleAttribute("data-paused", paused || finished);
  strip.querySelector("time").dateTime = current.end;
  strip.querySelector("time").textContent = current.time;
  strip.querySelector(".current-app").textContent = current.app;
  playback.textContent = label;
  playback.setAttribute("aria-label", label + " simulation");
  next.disabled = finished;
  next.textContent = current.next === closingMinute ? "End day" : "Next app";
  clearTimeout(timer);
  if (!finished && !paused && !document.hidden) {
    timer = setTimeout(() => advance(current.now + 1), 6000);
  }
}

function advance(minute) {
  current = showMinute(minute);
  renderClock();
}

next.onclick = () => advance(current.next);
playback.onclick = () => {
  if (current.now === closingMinute) {
    paused = false;
    advance(openingMinute);
  } else {
    paused = !paused;
    renderClock();
  }
};
document.addEventListener("visibilitychange", renderClock);
renderClock();
