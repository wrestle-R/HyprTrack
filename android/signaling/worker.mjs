const key32 = x => typeof x === "string" && /^[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]$/.test(x);
const payload = x => typeof x === "string" && x.length >= 38 && x.length <= 32768 && /^[A-Za-z0-9_-]+$/.test(x);
const raw = x => Uint8Array.from(atob(x.replaceAll("-", "+").replaceAll("_", "/")), c => c.charCodeAt(0));
const send = (ws, m) => ws.send(JSON.stringify(m));
const active = ws => ws.readyState === WebSocket.OPEN && ws.deserializeAttachment().expires > Date.now();
const deny = status => new Response(null, { status, headers: { "Cache-Control": "no-store" } });
const drop = ws => { if (ws.readyState === WebSocket.OPEN) ws.close(1008, "unavailable"); };

// This name cannot be a public room (a 32-byte Ed25519 key). Only a Room
// with an authenticated host can reach the reservation path via the binding.
const budgetName = "turn-budget-v1";
const turnEnabled = env => env.TURN_DISABLED !== "1" &&
  /^[a-f0-9]{32}$/.test(env.TURN_KEY_ID) && !!env.TURN_KEY_API_TOKEN;

async function counterID(env, value) {
  const bytes = new TextEncoder();
  const key = await crypto.subtle.importKey("raw", bytes.encode(env.TURN_KEY_API_TOKEN),
    { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  const tag = await crypto.subtle.sign("HMAC", key, bytes.encode("hyprtrack/counter/v1/" + value));
  return Array.from(new Uint8Array(tag, 16), b => b.toString(16).padStart(2, "0")).join("");
}

// Count the network, not each new client key. Normalize IPv6 before taking
// the /64 so switching interface identifiers cannot create new buckets.
function prefix(ip) {
  if (!ip) throw new Error("missing network");
  if (!ip.includes(":")) return ip.split(".").slice(0, 3).join(".");
  const [head, tail] = ip.split("::");
  const left = head ? head.split(":") : [];
  const right = tail ? tail.split(":") : [];
  return [...left, ...Array(8 - left.length - right.length).fill("0"), ...right].slice(0, 4).join(":");
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const room = request.headers.get("X-Room");
    const key = request.headers.get("X-Key");
    if (request.method !== "GET" || url.pathname !== "/v1" || url.search ||
        request.headers.get("Upgrade")?.toLowerCase() !== "websocket" ||
        request.headers.has("Origin") || !key32(room) || !key32(key)) return deny(404);
    try {
      const ip = request.headers.get("CF-Connecting-IP");
      if (!ip || !(await env.UPGRADES.limit({ key: "ip:" + ip })).success ||
          !(await env.UPGRADES.limit({ key: "room:" + room })).success) return deny(429);
      return await env.ROOMS.getByName(room).fetch(request);
    } catch {
      return deny(503);
    }
  },
};

async function proof(state, m) {
  if (m.type !== "auth" || !key32(m.nonce) || typeof m.signature !== "string" ||
      !/^[A-Za-z0-9_-]{86}$/.test(m.signature)) return false;
  if (state.key === state.room ? !["host", "attach"].includes(m.mode) : !["turn", "direct", "relay"].includes(m.mode)) return false;
  const transcript = ["hyprtrack/v1", state.room, state.key, state.id, m.nonce, m.mode].join("\n");
  const verifier = await crypto.subtle.importKey("raw", raw(state.key), "Ed25519", false, ["verify"]);
  return crypto.subtle.verify("Ed25519", verifier, raw(m.signature), new TextEncoder().encode(transcript));
}

export class Room {
  constructor(ctx, env) {
    this.ctx = ctx;
    this.env = env;
  }

  // Synchronous storage operations serialize a grant across all rooms and
  // Cloudflare locations. A reservation covers both short leases. Even if a
  // provider call fails, that reservation remains spent. No per-request rows.
  reserve(keys, now = Date.now()) {
    if (keys.length !== 3 || !keys.every(k => /^[0-9a-f]{32}$/.test(k))) return false;
    const sql = this.ctx.storage.sql;
    const day = Math.floor(now / 86400000);
    const month = new Date(now).toISOString().slice(0, 7);
    return this.ctx.storage.transactionSync(() => {
      sql.exec("CREATE TABLE IF NOT EXISTS allowance (id INTEGER PRIMARY KEY, state TEXT NOT NULL)");
      const row = sql.exec("SELECT state FROM allowance WHERE id=1").toArray()[0];
      const b = row ? JSON.parse(row.state) : {};
      if (b.month !== month) { b.month = month; b.total = 0; }
      if (b.day !== day) { b.day = day; b.daily = 0; b.byKey = {}; }
      if (now >= (b.reset || 0)) { b.reset = now + 60000; b.burst = 0; }
      if (b.total >= 480 || b.daily >= 40 || b.burst >= 3) return false;
      for (const k of new Set(keys)) if ((b.byKey[k] || 0) >= 12) return false;
      for (const k of new Set(keys)) b.byKey[k] = (b.byKey[k] || 0) + 1;
      b.total++; b.daily++; b.burst++;
      sql.exec("INSERT OR REPLACE INTO allowance VALUES(1, ?)", JSON.stringify(b));
      return true;
    });
  }

  async fetch(request) {
    if (request.method === "POST" && this.ctx.id.equals(this.env.ROOMS.idFromName(budgetName))) {
      if (!turnEnabled(this.env)) return deny(403);
      const keys = (await request.text()).split(",");
      return deny(this.reserve(keys) ? 204 : 429);
    }
    if (request.method !== "GET") return deny(404);
    const room = request.headers.get("X-Room");
    const key = request.headers.get("X-Key");
    if (this.ctx.getWebSockets().length >= 12) return deny(429);
    const host = this.host();
    if (key !== room && !host) return deny(404);
    const turn = turnEnabled(this.env) && (key === room || host.deserializeAttachment().turn === true);
    const network = turn ? await counterID(this.env, "network:" + prefix(request.headers.get("CF-Connecting-IP"))) : undefined;
    const [client, ws] = Object.values(new WebSocketPair());
    this.ctx.acceptWebSocket(ws);
    const id = btoa(String.fromCharCode(...crypto.getRandomValues(new Uint8Array(32))))
      .replaceAll("+", "-").replaceAll("/", "_").replaceAll("=", "");
    const expires = Date.now() + 10000;
    ws.serializeAttachment({ room, key, id, phase: "challenge", expires, network, turn });
    await this.wakeBy(expires);
    send(ws, { type: "challenge", id, turn });
    return new Response(null, { status: 101, webSocket: client });
  }

  host() {
    return this.ctx.getWebSockets().find(ws => active(ws) && ws.deserializeAttachment().phase === "host");
  }

  async wakeBy(deadline) {
    const scheduled = await this.ctx.storage.getAlarm();
    if (!scheduled || deadline < scheduled) await this.ctx.storage.setAlarm(deadline);
  }

  async alarm() {
    let next = Infinity;
    for (const ws of this.ctx.getWebSockets()) {
      if (active(ws)) {
        next = Math.min(next, ws.deserializeAttachment().expires);
      } else if (ws.readyState === WebSocket.OPEN) {
        // End the protocol immediately even when a proxy delays the close handshake.
        send(ws, { type: "expired" });
        drop(ws);
      }
    }
    if (Number.isFinite(next)) await this.wakeBy(next);
  }

  async webSocketMessage(ws, text) {
    try {
      if (!active(ws)) return drop(ws);
      const s = ws.deserializeAttachment();
      if (s.phase === "tunnel") return this.forward(ws, s, text);
      if (typeof text !== "string" || text.length > 34 * 1024) return drop(ws);
      const m = JSON.parse(text);
      switch (s.phase) {
        case "challenge":
          // Consume before awaiting signature verification. A second frame
          // cannot race the first or reuse this challenge on another socket.
          ws.serializeAttachment({ ...s, phase: "verifying" });
          if (!await proof(s, m) || !active(ws)) return drop(ws);
          if (m.mode === "attach") return this.attach(ws, s, m.nonce);
          if (m.mode === "host") {
            const old = this.host();
            if (old) drop(old);
            ws.serializeAttachment({ ...s, phase: "host", turn: s.turn && m.turn === true, expires: Date.now() + 3600000, limits: {} });
            return send(ws, { type: "listening", id: s.id });
          }
          return this.knock(ws, s, m);
        case "host":
          // Limit control traffic even from a self-registered room owner.
          if (!s.reset || s.reset <= Date.now()) {
            s.reset = Date.now() + 60000;
            s.frames = 0;
          }
          if (++s.frames > 120) return drop(ws);
          ws.serializeAttachment(s);
          return await this.route(ws, s, m);
        case "offer": {
          const host = this.host();
          if (!host || m.type !== "offer" || m.id !== s.id || !payload(m.data) ||
              s.listener !== host.deserializeAttachment().id) return drop(ws);
          ws.serializeAttachment({ ...s, phase: "forwarding" });
          let ice;
          if (s.mode === "turn") {
            try { ice = await this.issueRelay(); } catch {}
            if (!active(ws) || !active(host) || this.host()?.deserializeAttachment().id !== s.listener) return drop(ws);
            if (!ice) return this.unavailable(host, ws, s);
          }
          ws.serializeAttachment({ ...s, phase: "answer" });
          return send(host, { type: "offer", id: s.id, data: m.data, ice });
        }
        default:
          drop(ws);
      }
    } catch {
      drop(ws);
    }
  }

  knock(ws, s, m) {
    const host = this.host();
    if (!host) return drop(ws);
    const h = host.deserializeAttachment();
    if (m.mode === "turn" && (!s.turn || !h.turn)) return drop(ws);
    ws.serializeAttachment({ ...s, phase: "pending", mode: m.mode, listener: h.id, expires: Date.now() + 25000 });
    send(host, { type: "knock", id: s.id, key: s.key, nonce: m.nonce, mode: m.mode });
  }

  // The serialized listener attachment survives hibernation. Only the host
  // can approve a derived pair key. Unknown keys cannot consume the table.
  permit(host, state, key, relay) {
    const now = Date.now();
    // A completed direct exchange opens one short fallback window. This
    // verifies an attempt, not why an ICE check failed on the client.
    const limits = Object.fromEntries(Object.entries(state.limits).filter(([, b]) => now < Math.max(b[0], b[3])));
    if (!limits[key] && Object.keys(limits).length >= 18) return false;
    // Window end, approvals, relay approvals, fallback expiry.
    const bucket = limits[key] ??= [now + 60000, 0, 0, 0];
    if (now >= bucket[0]) bucket.splice(0, 3, now + 60000, 0, 0);
    if (++bucket[1] > 8) return false;
    if (relay) {
      if (bucket[3] <= now || ++bucket[2] > 2) return false;
      bucket[3] = 0;
    }
    host.serializeAttachment({ ...state, limits });
    return true;
  }

  // Never exported as an HTTP endpoint. Called separately for each side of a
  // host-approved relay negotiation, after reserving the pair allowance.
  static async credentials(env, request = fetch) {
    const { TURN_KEY_ID: id, TURN_KEY_API_TOKEN: token } = env;
    if (!/^[a-f0-9]{32}$/.test(id) || !token) throw new Error("unavailable");
    const response = await request(
      `https://rtc.live.cloudflare.com/v1/turn/keys/${id}/credentials/generate-ice-servers`,
      {
        method: "POST",
        headers: { Authorization: `Bearer ${token}`, "Content-Type": "application/json" },
        body: JSON.stringify({ ttl: 300 }),
        // workerd rejects "error" at this compatibility date. Do not follow
        // redirects with a bearer token. The non-2xx check rejects them.
        redirect: "manual",
        signal: AbortSignal.timeout(4000),
      },
    );
    if (!response.ok) throw new Error("unavailable");
    const { iceServers } = await response.json();
    const server = iceServers.find(s => s.username && s.credential && Array.isArray(s.urls));
    const urls = server.urls.filter(url =>
      /^turn:turn\.cloudflare\.com:(3478|80)\?transport=(udp|tcp)$/.test(url)
      || /^turns:turn\.cloudflare\.com:(5349|443)\?transport=tcp$/.test(url));
    if (!urls.length || urls.length > 6 || typeof server.username !== "string" || typeof server.credential !== "string" ||
        server.username.length > 1024 || server.credential.length > 1024) {
      throw new Error("unavailable");
    }
    return [{ urls, username: server.username, credential: server.credential }];
  }

  async issueRelay() {
    if (!turnEnabled(this.env)) return null;
    return Room.credentials(this.env);
  }

  unavailable(host, ws, s) {
    ws.serializeAttachment({ ...s, phase: "done" });
    send(host, { type: "withdraw", id: s.id });
    send(ws, { type: "unavailable", id: s.id });
    ws.close(1000);
  }

  async route(host, h, m) {
    if (!key32(m.id)) return drop(host);
    const ws = this.socket(m.id);
    if (!ws) return; // The guest disconnected while the host was gathering ICE.
    const s = ws.deserializeAttachment();
    if (s.listener !== h.id) return;
    if (m.type === "reject") return drop(ws);
    if (m.type === "approve" && s.phase === "pending" && key32(m.nonce)) {
      const relay = s.mode === "relay";
      if (!this.permit(host, h, s.key, relay)) return drop(ws);
      ws.serializeAttachment({ ...s, phase: "issuing" });
      if (relay) {
        ws.serializeAttachment({ ...s, phase: "attach", hostNonce: m.nonce });
        return send(host, { type: "attach", id: s.id });
      }
      let ice;
      if (s.mode === "turn") {
        try {
          const roomTag = await counterID(this.env, "room:" + s.room);
          const result = await this.env.ROOMS.getByName(budgetName).fetch("https://internal/reserve", {
            method: "POST", body: [roomTag, h.network, s.network].join(","),
          });
          if (result.status === 204 && active(host) && active(ws)) ice = await this.issueRelay();
        } catch { /* No provider or storage details on the wire. */ }
        if (!active(ws) || !active(host) || this.host()?.deserializeAttachment().id !== s.listener) return drop(ws);
        if (!ice) return this.unavailable(host, ws, s);
      }
      ws.serializeAttachment({ ...s, phase: "offer" });
      return send(ws, { type: "ready", id: s.id, nonce: m.nonce, ice });
    }
    if (m.type === "answer" && s.phase === "answer" && payload(m.data)) {
      if (s.mode === "direct" && h.limits[s.key]) {
        h.limits[s.key][3] = Date.now() + 40000;
        host.serializeAttachment(h);
      }
      ws.serializeAttachment({ ...s, phase: "done" });
      send(ws, { type: "answer", id: s.id, data: m.data });
      return ws.close(1000);
    }
    drop(ws);
  }

  socket(id) {
    return this.ctx.getWebSockets().find(ws => active(ws) && ws.deserializeAttachment().id === id);
  }

  // The desktop signs a second challenge bound to this exact guest session.
  // Its signaling socket never carries link traffic. The clients additionally
  // authenticate the tunnel end to end before starting the engine's pinned TLS.
  attach(ws, state, guestID) {
    const guest = this.socket(guestID);
    const host = this.host();
    if (!guest || !host) return drop(ws);
    const s = guest.deserializeAttachment();
    if (s.phase !== "attach" || s.listener !== host.deserializeAttachment().id) return drop(ws);
    const expires = Date.now() + 300000;
    const limits = { phase: "tunnel", expires, bytes: 0, frames: 0, outstanding: 0 };
    ws.serializeAttachment({ ...limits, id: state.id, peer: guestID });
    guest.serializeAttachment({ ...limits, id: guestID, peer: state.id });
    send(ws, { type: "attached", id: guestID });
    send(guest, { type: "ready", id: guestID, nonce: s.hostNonce, tunnel: true });
  }

  forward(ws, s, message) {
    const peer = this.socket(s.peer);
    if (!peer || !(message instanceof ArrayBuffer) || !message.byteLength ||
        message.byteLength > 16385 || ++s.frames > 2048) return drop(ws);
    const other = peer.deserializeAttachment();
    if (other.phase !== "tunnel" || other.peer !== s.id) return drop(ws);
    const type = new Uint8Array(message, 0, 1)[0];
    if (type === 0 && message.byteLength === 1) {
      if (--other.outstanding < 0) return drop(ws);
      peer.serializeAttachment(other);
    } else if (type === 1 && message.byteLength > 1) {
      s.bytes += message.byteLength - 1;
      if (++s.outstanding > 4 || s.bytes > 8 * 1024 * 1024) return drop(ws);
    } else {
      return drop(ws);
    }
    ws.serializeAttachment(s);
    peer.send(message);
  }

  webSocketClose(ws, code) {
    const s = ws.deserializeAttachment();
    if (s.phase === "tunnel") {
      const other = this.socket(s.peer);
      if (other) drop(other);
    }
    // Hibernating sockets need a reply even in CLOSING state.
    if (code === 1000 || code === 1008) ws.close(code);
    else ws.close();
  }
  webSocketError(ws) { drop(ws); }
}
