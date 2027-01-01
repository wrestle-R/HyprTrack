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
