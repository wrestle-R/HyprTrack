import { Miniflare, convertV4MiniflareOptions } from "miniflare";
import { fileURLToPath } from "node:url";
import { readFileSync } from "node:fs";

const root = fileURLToPath(new URL("..", import.meta.url));
const config = JSON.parse(readFileSync(new URL("../wrangler.jsonc", import.meta.url)));

export function runtime(testICE = null) {
  const modules = [{ type: "ESModule", path: config.main }];
  if (testICE) {
    if (!/^turn:127\.0\.0\.1:\d+\?transport=udp$/.test(testICE.urls[0])) throw new Error("loopback only");
    modules.unshift({
      type: "ESModule",
      path: "local-only.mjs",
      contents: `import worker, { Room as ProductionRoom } from "./worker.mjs";
        export default worker;
        export class Room extends ProductionRoom {
          async issueRelay() { return [this.env.TEST_ICE]; }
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
    durableObjects: { ROOMS: { className: "Room", enableSql: true } },
    bindings: testICE ? { TEST_ICE: testICE } : {},
    ratelimits: Object.fromEntries(config.ratelimits.map(({ name, ...opt }) => [name, opt])),
    outboundService: () => { throw new Error("External requests disabled"); },
  }), enableDevRegistry: false, logRequests: false });
}
