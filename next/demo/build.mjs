// Compile the same UI as the packaged desktop. Native calls are replaced at
// build time. The marketing pages never load charts or dashboard code.
import { build } from "esbuild";
import { mkdir, readFile, rm, writeFile } from "node:fs/promises";
import { resolve, basename } from "node:path";
import { fileURLToPath } from "node:url";

const root = fileURLToPath(new URL("../", import.meta.url));
const outdir = resolve(root, "public/play");
await rm(outdir, { recursive: true, force: true });
await mkdir(outdir, { recursive: true });
const result = await build({
  absWorkingDir: root,
  entryPoints: ["demo/main.jsx"],
  outdir, bundle: true, metafile: true, minify: true,
  target: "es2022", jsx: "automatic", format: "esm",
  entryNames: "[name]-[hash]", publicPath: "/play",
  loader: { ".woff": "file", ".woff2": "file" },
  define: {
    "process.env.NODE_ENV": '"production"',
    "window.localStorage": "localStorage",
    "window.isTauri": "false",
  },
  inject: [resolve(root, "demo/memory.js")],
  // Resolve shared packages in the web build, even on a machine with a
  // separate node_modules directory under tauri.
  alias: {
    ...Object.fromEntries(["react", "react-dom", "recharts", "@hugeicons/react",
      "@hugeicons/core-free-icons"].map(name => [name, name])),
    "@tauri-apps/api/core": "./demo/platform.ts",
    "@tauri-apps/api/event": "./demo/platform.ts",
    "@tauri-apps/plugin-opener": "./demo/platform.ts",
  },
  plugins: [{
    name: "demo-platform",
    setup(ctx) {
      // Desktop reports use IST. Only the web simulation follows the viewer's clock.
      ctx.onLoad({ filter: /[\\/]tauri[\\/]src[\\/]lib[\\/]format\.ts$/ }, async ({ path }) => ({
        contents: (await readFile(path, "utf8")).replaceAll('timeZone: "Asia/Kolkata",', ""),
        loader: "ts",
      }));
      // Only the app version and public changelog should supply local JSON.
      // Refuse accidental imports of exported reports or collector files.
      const metadata = new Set(["../tauri/package.json", "../tauri/src/lib/releases.json"]
        .map(file => resolve(root, file)));
      ctx.onLoad({ filter: /\.(jsonl?|csv|sqlite3?|db)(-wal|-shm)?$/i }, ({ path }) => {
        if (!metadata.has(path) && !path.includes("/node_modules/")) {
          throw new Error("The demo can only use generated activity.");
        }
      });
      // The web demo only uses sample data. Native-only views import files
      // from Connect that are intentionally absent from web deployments.
      ctx.onResolve({filter: /\/(login-recording|combined-overview|connect-settings)$/},
        () => ({ path: resolve(root, "demo/platform.ts") }));
      ctx.onResolve({filter: /\/lib\/wrapped$/}, () => ({ path: resolve(root, "demo/wrapped.js") }));
    },
  }],
});
const files = Object.keys(result.metafile.outputs);
const asset = ext => "/play/" + basename(files.find(name => name.endsWith("." + ext)));
const template = await readFile(resolve(root, "demo/index.html"), "utf8");
await writeFile(resolve(outdir, "index.html"), template.replace("MAIN_JS", asset("js")).replace("MAIN_CSS", asset("css")));
