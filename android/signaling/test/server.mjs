// Disposable local workerd process started by the Go integration tests.
// A single JSON line supplies ephemeral test ICE credentials over stdin.
import { createInterface } from "node:readline";
import { runtime } from "./runtime.mjs";

const lines = createInterface({ input: process.stdin });
for await (const line of lines) {
  const mf = runtime(JSON.parse(line), process.argv[2] ?? "");
  process.stdout.write((await mf.ready).origin + "\n");
  await new Promise(resolve => lines.once("close", resolve));
  await mf.dispose();
  break;
}
