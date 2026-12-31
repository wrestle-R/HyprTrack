import { after, test } from "node:test";
import assert from "node:assert/strict";
import { randomBytes, generateKeyPairSync, sign } from "node:crypto";
import { Room } from "../worker.mjs";
import { runtime, brokerRuntime } from "./runtime.mjs";

const worker = runtime();
after(() => worker.dispose());

function identity() {
  const pair = generateKeyPairSync("ed25519");
  return { key: pair.publicKey.export({ format: "jwk" }).x, privateKey: pair.privateKey };
}

const random = () => randomBytes(32).toString("base64url");
function upgrade(room, key, extra = {}, service = worker) {
  return service.dispatchFetch("http://127.0.0.1/v1", {
    headers: {
      Upgrade: "websocket", "CF-Connecting-IP": "127.0.0.1",
      "X-Room": room, "X-Key": key, ...extra,
    },
  });
}

async function connect(room, who, mode, nonce = random(), service = worker) {
  const res = await upgrade(room, who.key, {}, service);
  assert.equal(res.status, 101);
  const ws = res.webSocket;
  const queue = [];
  const pending = [];
  const deliver = m => pending.length ? pending.shift()(m) : queue.push(m);
  ws.addEventListener("message", e => deliver(typeof e.data === "string" ? JSON.parse(e.data) : new Uint8Array(e.data)));
  ws.addEventListener("close", () => deliver({ type: "closed" }));
  ws.accept();
  const read = () => queue.length ? Promise.resolve(queue.shift()) : new Promise(resolve => pending.push(resolve));
  const { id, type, turn } = await read();
  assert.equal(type, "challenge");
  const transcript = ["hyprtrack/v1", room, who.key, id, nonce, mode].join("\n");
  const signature = sign(null, Buffer.from(transcript), who.privateKey).toString("base64url");
  const auth = { type: "auth", signature, nonce, mode };
  const send = m => ws.send(JSON.stringify(m));
  return { ws, read, id, auth, send, turn };
}

async function listen() {
  const owner = identity();
  const host = await connect(owner.key, owner, "host");
  host.send(host.auth);
  assert.equal((await host.read()).type, "listening");
  return { host, room: owner.key, owner };
}

test("reject arbitrary endpoints, browser origins, missing listeners and malformed rooms", async () => {
  assert.equal((await worker.dispatchFetch("http://localhost/turn")).status, 404);
  assert.equal((await upgrade(random(), random())).status, 404);
  assert.equal((await upgrade("invalid", random())).status, 404);
  assert.equal((await upgrade(random(), random(), { Origin: "https://example.com" })).status, 404);
});

test("a recorded proof cannot register a different socket or displace a listener", { timeout: 5000 }, async () => {
  const owner = identity();
  const host = await connect(owner.key, owner, "host");
  host.send(host.auth);
  assert.equal((await host.read()).type, "listening");
  const replay = await connect(owner.key, owner, "host");
  replay.send(host.auth);
  assert.equal((await replay.read()).type, "closed");
  const bad = await connect(owner.key, identity(), "direct");
  bad.send({ ...bad.auth, mode: "relay" });
  assert.equal((await bad.read()).type, "closed");
  const guest = await connect(owner.key, identity(), "direct");
  guest.send(guest.auth);
  assert.equal((await host.read()).id, guest.id);
  host.send({ type: "reject", id: guest.id });
  assert.equal((await guest.read()).type, "closed");
  host.ws.close();
});

test("forward one opaque SDP pair, refuse replay and oversized offers", { timeout: 5000 }, async () => {
  const { host, room } = await listen();
  const who = identity();
  for (const behavior of ["success", "duplicate", "oversize"]) {
    const guest = await connect(room, who, "direct");
    guest.send(guest.auth);
    const knock = await host.read();
    assert.equal(knock.key, who.key);
    host.send({ type: "approve", id: guest.id, nonce: random() });
    assert.equal((await guest.read()).type, "ready");
    const offer = { type: "offer", data: behavior === "oversize" ? "A".repeat(32769) : random(), id: guest.id };
    guest.send(offer);
    if (behavior !== "oversize") assert.deepEqual(await host.read(), offer);
    if (behavior === "duplicate") guest.send(offer);
    if (behavior === "success") {
      const answer = { type: "answer", data: random(), id: guest.id };
      host.send(answer);
      assert.deepEqual(await guest.read(), answer);
    }
    assert.equal((await guest.read()).type, "closed");
  }
  host.ws.close();
});

test("per-pair budget survives fresh sockets and leaves a second pair usable", { timeout: 10000 }, async () => {
  const { host, room } = await listen();
  const frequent = identity();
  for (let i = 0; i < 10; i++) {
    if (i === 4) await worker.unsafeEvictDurableObject("", "Room", { name: room, webSockets: "hibernate" });
    const guest = await connect(room, i === 9 ? identity() : frequent, "direct");
    guest.send(guest.auth);
    assert.equal((await host.read()).type, "knock");
    host.send({ type: "approve", id: guest.id, nonce: random() });
    assert.equal((await guest.read()).type, i === 8 ? "closed" : "ready");
    if (i !== 8) guest.ws.close();
  }
  host.ws.close();
});

test("fallback needs a fresh host proof and bounds unacknowledged ciphertext", { timeout: 5000 }, async () => {
  const { host, room, owner } = await listen();
  const who = identity();
  const early = await connect(room, who, "relay");
  early.send(early.auth);
  assert.equal((await host.read()).mode, "relay");
  host.send({ type: "approve", id: early.id, nonce: random() });
  assert.equal((await early.read()).type, "closed");
  const direct = await connect(room, who, "direct");
  direct.send(direct.auth);
  assert.equal((await host.read()).mode, "direct");
  host.send({ type: "approve", id: direct.id, nonce: random() });
  assert.equal((await direct.read()).type, "ready");
  direct.send({ type: "offer", id: direct.id, data: random() });
  assert.equal((await host.read()).type, "offer");
  host.send({ type: "answer", id: direct.id, data: random() });
  assert.equal((await direct.read()).type, "answer");
  const guest = await connect(room, who, "relay");
  guest.send(guest.auth);
  assert.equal((await host.read()).mode, "relay");
  host.send({ type: "approve", id: guest.id, nonce: random() });
  assert.deepEqual(await host.read(), { type: "attach", id: guest.id });
  const rogue = await connect(room, identity(), "attach", guest.id);
  rogue.send(rogue.auth);
  assert.equal((await rogue.read()).type, "closed");
  const link = await connect(room, owner, "attach", guest.id);
  link.send(link.auth);
  assert.deepEqual(await link.read(), { type: "attached", id: guest.id });
  const ready = await guest.read();
  assert.equal(ready.tunnel, true);
  assert.equal(ready.ice, undefined);
  for (let i = 0; i < 4; i++) {
    guest.ws.send(Uint8Array.of(1, i));
    assert.deepEqual(await link.read(), Uint8Array.of(1, i));
  }
  link.ws.send(Uint8Array.of(0));
  assert.deepEqual(await guest.read(), Uint8Array.of(0));
  guest.ws.send(Uint8Array.of(1, 42));
  assert.deepEqual(await link.read(), Uint8Array.of(1, 42));
  guest.ws.send(Uint8Array.of(1, 43));
  assert.equal((await guest.read()).type, "closed");
  host.ws.close();
});

test("emergency disable stops issuance even when TURN secrets are present", async t => {
  const room = new Room(null, { TURN_DISABLED: "1", TURN_KEY_ID: randomBytes(16).toString("hex"), TURN_KEY_API_TOKEN: random() });
  const broker = t.mock.method(Room, "credentials", async () => []);
  assert.equal(await room.issueRelay(), null);
  assert.equal(broker.mock.callCount(), 0);
});

test("the local TURN broker refuses mixed loopback and external URLs", () => {
  const urls = ["turn:127.0.0.1:3478?transport=udp", "turn:example.invalid:3478?transport=udp"];
  assert.throws(() => runtime({ urls }), /loopback only/);
});

test("broker requests short leases with the TURN secret only on the provider request", async () => {
  const token = random();
  const expected = { urls: ["turns:turn.cloudflare.com:443?transport=tcp"], username: random(), credential: random() };
  const env = { TURN_KEY_ID: randomBytes(16).toString("hex"), TURN_KEY_API_TOKEN: token };
  const result = await Room.credentials(env, async (url, init) => {
    assert.equal(url, `https://rtc.live.cloudflare.com/v1/turn/keys/${env.TURN_KEY_ID}/credentials/generate-ice-servers`);
    assert.equal(init.headers.Authorization, "Bearer " + token);
    assert.equal(init.redirect, "manual");
    assert.deepEqual(JSON.parse(init.body), { ttl: 300 });
    return Response.json({ iceServers: [
      { urls: ["stun:stun.cloudflare.com:3478"] },
      { ...expected, urls: [...expected.urls, "turn:untrusted.example:3478"], unexpected: token },
    ] }, { status: 201 });
  });
  assert.deepEqual(result, [expected]);
  await assert.rejects(Room.credentials(env, async () => new Response(null, { status: 503 })));
});

test("an idle signing challenge expires on the Worker clock", { timeout: 20000 }, async () => {
  const owner = identity();
  const begin = Date.now();
  const stale = await connect(owner.key, owner, "host");
  assert.equal((await stale.read()).type, "expired");
  stale.ws.close();
  assert.ok(Date.now() - begin >= 9900);
});

test("a signed listener cannot flood the room with control messages", { timeout: 5000 }, async () => {
  const { host } = await listen();
  const unknown = random();
  for (let i = 0; i < 121; i++) host.send({ type: "reject", id: unknown });
  assert.equal((await host.read()).type, "closed");
});

test("new signed rooms cannot reset the shared TURN budget", { timeout: 8000 }, async t => {
  const ice = { urls: ["turn:127.0.0.1:3478?transport=udp"], username: random(), credential: random() };
  const service = runtime(ice);
  t.after(() => service.dispose());
  for (let i = 0; i < 4; i++) {
    const owner = identity();
    const host = await connect(owner.key, owner, "host", random(), service);
    host.send({ ...host.auth, turn: true });
    assert.equal((await host.read()).type, "listening");
    const guest = await connect(owner.key, identity(), "turn", random(), service);
    assert.equal(guest.turn, true);
    guest.send(guest.auth);
    assert.equal((await host.read()).mode, "turn");
    host.send({ type: "approve", id: guest.id, nonce: random() });
    const reply = await guest.read();
    assert.equal(reply.type, i === 3 ? "unavailable" : "ready");
    if (i !== 3) assert.deepEqual(reply.ice, [ice]);
    else assert.deepEqual(await host.read(), { type: "withdraw", id: guest.id });
    host.ws.close();
    guest.ws.close();
    if (i === 2) await service.unsafeEvictDurableObject("", "Room", { name: "turn-budget-v1" });
  }
});

test("workerd sends the provider request and refuses redirects", async t => {
  let requests = 0;
  const broker = brokerRuntime(req => {
    requests++;
    assert.equal(req.method, "POST");
    assert.equal(new URL(req.url).origin, "https://rtc.live.cloudflare.com");
    if (requests === 2) return Response.redirect("https://example.invalid/", 307);
    return Response.json({ iceServers: [{
      urls: ["turns:turn.cloudflare.com:443?transport=tcp"], username: random(), credential: random(),
    }] }, { status: 201 });
  });
  t.after(() => broker.dispose());
  assert.equal((await broker.dispatchFetch("http://localhost")).status, 204);
  assert.equal((await broker.dispatchFetch("http://localhost")).status, 503);
  assert.equal(requests, 2);
});
