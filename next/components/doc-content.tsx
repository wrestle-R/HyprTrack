import { Collector, GettingStarted, Troubleshooting } from "./handbook/linux";
import { Appearance, Mappings, Shortcuts } from "./handbook/settings";
import { Performance, Privacy, Updating } from "./handbook/history";
import { Mac, Windows } from "./handbook/platforms";
import { Android, Connect } from "./handbook/devices";
import "./handbook/chapters.css";

export const DOC_HEADINGS: Record<string, [string, string]> = {
  start: ["Get started", "on Linux."],
  collector: ["A quiet listener.", "A lasting record."],
  appearance: ["Your space.", "Your pace."],
  mappings: ["A name that", "makes sense."],
  shortcuts: ["Less clicking.", "More doing."],
  updating: ["A fresh start.", "The same history."],
  privacy: ["Your day.", "Your data."],
  performance: ["While you", "work."],
  mac: ["On your", "Mac."],
  windows: ["On your", "Windows PC."],
  android: ["Screen time", "on Android."],
  connect: ["Pair your", "devices."],
  troubleshooting: ["Back on", "track."],
};

export function DocContent({ slug }: { slug: string }) {
  switch (slug) {
    case "start": return <GettingStarted />;
    case "collector": return <Collector />;
    case "appearance": return <Appearance />;
    case "mappings": return <Mappings />;
    case "shortcuts": return <Shortcuts />;
    case "updating": return <Updating />;
    case "privacy": return <Privacy />;
    case "performance": return <Performance />;
    case "mac": return <Mac />;
    case "windows": return <Windows />;
    case "android": return <Android />;
    case "connect": return <Connect />;
    case "troubleshooting": return <Troubleshooting />;
    default: return null;
  }
}
