import { Miniflare, convertV4MiniflareOptions } from "miniflare";
import { fileURLToPath } from "node:url";
import { readFileSync } from "node:fs";

const root = fileURLToPath(new URL("..", import.meta.url));
const config = JSON.parse(readFileSync(new URL("../wrangler.jsonc", import.meta.url)));

export function runtime(testICE = null, failIssue = "") {
  const modules = [{ type: "ESModule", path: config.main }];
  if (testICE) {
    if (testICE.urls.length !== 1 || !/^turn:127\.0\.0\.1:\d+\?transport=udp$/.test(testICE.urls[0])) throw new Error("loopback only");
    modules.unshift({
      type: "ESModule",
      path: "local-only.mjs",
      contents: `import worker, { Room as ProductionRoom } from "./worker.mjs";
        export default worker;
        export class Room extends ProductionRoom {
          async issueRelay() {
            if (this.env.FAIL_ISSUE === "both" ||
                (this.env.FAIL_ISSUE === "host" && ++this.calls > 1)) return null;
            return [this.env.TEST_ICE];
          }
          calls = 0;
        }`,
    });
  }
  return new Miniflare({ ...convertV4MiniflareOptions({
    host: "127.0.0.1",
    port: 0,
    cf: false,
    modulesRoot: root,
    modules,
    compatibilityDate: config.compatibility_date,
    durableObjects: { ROOMS: { className: "Room", useSQLite: true } },
    bindings: testICE ? { TEST_ICE: testICE, FAIL_ISSUE: failIssue, TURN_KEY_ID: "0".repeat(32), TURN_KEY_API_TOKEN: "fixture" } : {},
    ratelimits: Object.fromEntries(config.ratelimits.map(({ name, ...opt }) => [name, opt])),
    outboundService: () => { throw new Error("External requests disabled"); },
  }), enableDevRegistry: false, logRequests: false });
}

// Exercise the actual workerd Request implementation. A Node mock alone
// cannot validate the compatibility date's fetch options.
export function brokerRuntime(outboundService) {
  return new Miniflare({ ...convertV4MiniflareOptions({
    host: "127.0.0.1", port: 0, cf: false, modulesRoot: root,
    compatibilityDate: config.compatibility_date,
    modules: [{
      type: "ESModule",
      path: "broker-only.mjs",
      contents: `import { Room } from "./worker.mjs";
        export default { async fetch() {
          try {
            const ice = await Room.credentials({ TURN_KEY_ID: "0".repeat(32), TURN_KEY_API_TOKEN: "fixture" });
            if (ice.length === 1) return new Response(null, { status: 204 });
          } catch {}
          return new Response(null, { status: 503 });
        }};`,
    }, { type: "ESModule", path: config.main }],
    outboundService,
  }), enableDevRegistry: false, logRequests: false });
}
