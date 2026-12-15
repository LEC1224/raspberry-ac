import { DurableObject } from "cloudflare:workers";
import { expandPlans } from "./plan.mjs";

function error(status, message) {
  return Response.json({ error: message }, { status, headers: { "cache-control": "no-store" } });
}

function matches(value, expected) {
  if (!expected || !value || value.length !== expected.length) return false;
  const encoder = new TextEncoder();
  const a = encoder.encode(value), b = encoder.encode(expected);
  return a.length === b.length && crypto.subtle.timingSafeEqual(a, b);
}

// Only the provisioned board may become the upstream. The app supplies two
// independent relay credentials and still has to authenticate to the ESP32.
export default {
  async fetch(request, env) {
    const { pathname, search } = new URL(request.url);
    const h = request.headers;
    if (h.has("Origin")) return error(403, "Browser access disabled");
    if (pathname === "/device") {
      if (search || request.method !== "GET" || h.get("Upgrade")?.toLowerCase() !== "websocket" ||
          !matches(h.get("Authorization"), "Bearer " + env.BOARD) || !env.BOARD)
        return error(403, "Denied");
      return env.LIVE.getByName("controller").fetch(request);
    }
    if (!matches(h.get("CF-Access-Client-Id"), env.CLIENT) ||
        !matches(h.get("CF-Access-Client-Secret"), env.SECRET)) return error(403, "Denied");

    const post = request.method === "POST";
    const route = pathname + search;
    if (!(post ? /^\/v1\/(commands|energy\/(config|pause)|stats\/config)$/.test(route) :
        request.method === "GET" && /^\/v1\/(info|state|energy|stats|stats\/export\?after_id=\d{1,10}&limit=50)$/.test(route)))
      return error(404, "Unsupported path");
    const auth = h.get("Authorization") || "";
    if (route !== "/v1/info" && !/^Bearer [0-9a-f]{64}$/.test(auth)) return error(401, "Pair on Wi-Fi");
    if (post && (!/^\d+$/.test(h.get("Content-Length") || "") || Number(h.get("Content-Length"))>2048 ||
                 !h.get("Content-Type")?.startsWith("application/json"))) return error(413, "Invalid body");
    const body = post ? await request.text() : "";
    if (body.length > 2048) return error(413, "Invalid body");
    return env.LIVE.getByName("controller").forward(route, auth, body, post);
  },
};

export class Controller extends DurableObject {
  pending = new Map();

  async fetch(request) {
    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") return error(400, "WebSocket required");
    for (const old of this.ctx.getWebSockets()) {
      this.drop(old);
      old.close(1000, "Reconnected");
    }
    const [client, server] = Object.values(new WebSocketPair());
    this.ctx.acceptWebSocket(server);
    return new Response(null, { status: 101, webSocket: client });
  }

  async forward(route, auth, body, post) {
    const board = this.ctx.getWebSockets().find(ws => ws.readyState === WebSocket.OPEN);
    if (!board) return error(503, "ESP32 offline");
    if (this.pending.size) return error(503, "ESP32 busy");
    const id = crypto.randomUUID();
    const expires = Math.floor(Date.now()/1000) + 4;
    const message = JSON.stringify({ id, route, auth, body, post, expires });
    if (new TextEncoder().encode(message).length > 3072) return error(413, "Oversized request");
    return new Promise(resolve => {
      const timer = setTimeout(() => this.finish(id, error(504, "No reply. Check settings before retrying.")), 5800);
      this.pending.set(id, { board, resolve, timer, chunks: [], length: 0 });
      try { board.send(message); }
      catch { this.drop(board); }
    });
  }

  finish(id, response) {
    const task = this.pending.get(id);
    if (!task) return;
    this.pending.delete(id);
    clearTimeout(task.timer);
    task.resolve(response);
  }

  webSocketMessage(ws, message) {
    if (typeof message !== "string" || message.length > 2200) return this.drop(ws);
    const id = message.slice(0, 36);
    const task = this.pending.get(id);
    if (!task || task.board !== ws) return;
    const code = Number(message.slice(36, 39));
    if (code === 0 && task.status) {
      let payload;
      try { payload = expandPlans(task.chunks.join("")); }
      catch { return this.finish(id, error(502, "Invalid controller response")); }
      return this.finish(id, new Response(payload, {
        status: task.status,
        headers: { "content-type": "application/json", "cache-control": "no-store" },
      }));
    }
    task.length += message.length;
    if (task.length > 128*1024 || !Number.isInteger(code) || code<200 || code>599 ||
        (task.status && task.status !== code)) return this.drop(ws);
    task.status = code;
    task.chunks.push(message.slice(39));
  }

  drop(ws) {
    for (const [id, task] of this.pending)
      if (task.board === ws) this.finish(id, error(503, "Disconnected. Check settings before retrying."));
  }
  webSocketClose(ws) { this.drop(ws); }
  webSocketError(ws) { this.drop(ws); }
}
