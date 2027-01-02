import { demoReport, studioAt, localDay, sampleDevice } from "./reports";
import { version } from "../../tauri/package.json";

export const isWindows = false;
export const isMac = false;
export const hasLoginControl = false;
export const LoginRecording = () => null;
export const ConnectSettings = () => null;

let history = "summarize";
let notifications = false;
let studio = studioAt(new Date());
export let frame = studio.frameAt(studio.openingMinute);
const refresh = new Set<() => void>();

export function showMinute(date: Date, preview?: number) {
  const minute = preview ?? date.getHours() * 60 + date.getMinutes();
  if (preview === undefined && (studio.demoDate !== localDay(date) || minute < studio.openingMinute)) {
    studio = studioAt(date);
  }
  if (frame.now === minute && frame.today.day === studio.demoDate) return;
  frame = studio.frameAt(minute);
  refresh.forEach(update => update());
}

export async function listen(event: string, update: () => void) {
  if (event === "hyprtrack://refresh") refresh.add(update);
  return () => refresh.delete(update);
}
export async function openUrl() { window.location.assign("/releases"); }

export async function invoke(command: string, args: Record<string, unknown> = {}) {
  switch (command) {
    case "get_app_info":
      return { version, platform: "demo", updateSupported: false, hasExistingActivity: false, updateNotificationsEnabled: notifications };
    case "set_app_update_notifications":
      notifications = args.enabled === true;
      return;
    case "check_app_update":
      return { checked: true, availableVersion: null, error: null };
    case "history_policy":
      if (typeof args.mode === "string") history = args.mode;
      return history;
    case "save_snapshot":
    case "copy_snapshot": {
      const bytes = Uint8Array.from(atob(String(args.payload)), c => c.charCodeAt(0));
      const blob = new Blob([bytes], { type: "image/png" });
      if (command === "copy_snapshot") return navigator.clipboard.write([new ClipboardItem({ "image/png": blob })]);
      const link = document.createElement("a");
      link.download = "HyprTrack-Wrapped-sample.png";
      link.href = URL.createObjectURL(blob);
      link.click();
      setTimeout(() => URL.revokeObjectURL(link.href), 30000);
      return link.download;
    }
    default:
      return demoReport(command, args, frame);
  }
}

// The demo has no bridge, pairing credentials, or network transport.
export async function connectRequest(command: string, payload: {
  op: string; revision?: number; request: string;
}, signal: AbortSignal) {
  signal.throwIfAborted();
  if (command !== "connect_read") throw Error("The demo is read-only");
  if (payload.op === "status") {
    if (payload.revision) return new Promise((_, reject) =>
      signal.addEventListener("abort", () => reject(signal.reason), {once:true}));
    return { mode:"local", revision:1, devices:[
      { id:"sample", name:"Phone", online:true, paused:false, lastConnected:1, sample:true },
    ] };
  }
  return sampleDevice(frame, payload.op === "query", JSON.parse(payload.request));
}

export const simulationTime = () => Math.max(Date.now(), Date.parse(frame.end));
