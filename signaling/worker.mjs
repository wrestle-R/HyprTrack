// Realtime bills egress after the shared allowance. Rate limits on requests
// or expiring keys cannot bound egress. There is deliberately no deployment
// flag, request field or secret that can bypass this policy.
function providerGuaranteesFreeEgress() {
  return false;
}

const key32 = x => typeof x === "string" && /^[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]$/.test(x);
const payload = x => typeof x === "string" && x.length >= 38 && x.length <= 32768 && /^[A-Za-z0-9_-]+$/.test(x);
const raw = x => Uint8Array.from(atob(x.replaceAll("-", "+").replaceAll("_", "/")), c => c.charCodeAt(0));
const send = (ws, m) => ws.send(JSON.stringify(m));
const active = ws => ws.readyState === WebSocket.OPEN && ws.deserializeAttachment().expires > Date.now();
const deny = status => new Response(null, { status, headers: { "Cache-Control": "no-store" } });
const drop = ws => { if (ws.readyState === WebSocket.OPEN) ws.close(1008, "unavailable"); };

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
  if (state.key === state.room ? !["host", "attach"].includes(m.mode) : !["direct", "relay"].includes(m.mode)) return false;
  const transcript = ["hyprtrack/v1", state.room, state.key, state.id, m.nonce, m.mode].join("\n");
  const verifier = await crypto.subtle.importKey("raw", raw(state.key), "Ed25519", false, ["verify"]);
  return crypto.subtle.verify("Ed25519", verifier, raw(m.signature), new TextEncoder().encode(transcript));
}

export class Room {
  constructor(ctx, env) {
    this.ctx = ctx;
    this.env = env;
  }

  async fetch(request) {
    const room = request.headers.get("X-Room");
    const key = request.headers.get("X-Key");
    if (this.ctx.getWebSockets().length >= 12) return deny(429);
    if (key !== room && !this.host()) return deny(404);
    const [client, ws] = Object.values(new WebSocketPair());
    this.ctx.acceptWebSocket(ws);
    const id = btoa(String.fromCharCode(...crypto.getRandomValues(new Uint8Array(32))))
      .replaceAll("+", "-").replaceAll("/", "_").replaceAll("=", "");
    const expires = Date.now() + 10000;
    ws.serializeAttachment({ room, key, id, phase: "challenge", expires });
    await this.wakeBy(expires);
    send(ws, { type: "challenge", id });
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
            ws.serializeAttachment({ ...s, phase: "host", expires: Date.now() + 3600000, limits: {} });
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
          ws.serializeAttachment({ ...s, phase: "answer" });
          let ice;
          if (s.mode === "relay") {
            ice = await this.issueRelay();
            if (!ice || !active(ws) || !active(host)) return drop(ws);
          }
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
  // host-approved relay negotiation, only under a provider-enforced zero-cost cap.
  static async credentials(env, request = fetch) {
    const { TURN_KEY_ID: id, TURN_KEY_API_TOKEN: token } = env;
    if (!/^[a-f0-9]{32}$/.test(id) || !token) throw new Error("unavailable");
    const response = await request(
      `https://rtc.live.cloudflare.com/v1/turn/keys/${id}/credentials/generate-ice-servers`,
      {
        method: "POST",
        headers: { Authorization: `Bearer ${token}`, "Content-Type": "application/json" },
        body: JSON.stringify({ ttl: 300 }),
        redirect: "error",
        signal: AbortSignal.timeout(4000),
      },
    );
    if (!response.ok) throw new Error("unavailable");
    const { iceServers } = await response.json();
    const server = iceServers.find(s => s.username && s.credential && Array.isArray(s.urls));
    const urls = server.urls.filter(url =>
      /^turn:turn\.cloudflare\.com:(3478|80)\?transport=(udp|tcp)$/.test(url)
      || /^turns:turn\.cloudflare\.com:(5349|443)\?transport=tcp$/.test(url));
    if (!urls.length || typeof server.username !== "string" || typeof server.credential !== "string") {
      throw new Error("unavailable");
    }
    return [{ urls, username: server.username, credential: server.credential }];
  }

  async issueRelay() {
    if (!providerGuaranteesFreeEgress()) return null;
    return Room.credentials(this.env);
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
      let ice;
      if (relay) {
        try {
          ice = await this.issueRelay();
          if (!active(ws) || !active(host)) return drop(ws);
          if (ice === null) {
            ws.serializeAttachment({ ...s, phase: "attach", hostNonce: m.nonce });
            return send(host, { type: "attach", id: s.id });
          }
        } catch { return drop(ws); }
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
