// Phone requests use a fixed list of ESP32 routes. Neither pairing nor
// credential import is ever proxied, including by the private gateway.
export function allowed(method, route) {
  if (method === "POST") return /^\/v1\/(commands|energy\/(config|pause)|stats\/config)$/.test(route);
  return method === "GET" && /^\/v1\/(info|state|energy|stats|stats\/export\?after_id=\d{1,10}&limit=50)$/.test(route);
}

export function error(status, message) {
  return Response.json({ error: message }, { status, headers: { "cache-control": "no-store" } });
}

export function matches(value, expected) {
  if (!expected || !value || value.length !== expected.length) return false;
  const encoder = new TextEncoder();
  const a = encoder.encode(value), b = encoder.encode(expected);
  return a.length === b.length && crypto.subtle.timingSafeEqual(a, b);
}

// This entry point has no board credential or WebSocket upgrade handler.
export default {
  async fetch(request, env) {
    const h = request.headers;
    if (h.has("Origin") || h.has("Upgrade")) return error(403, "Denied");
    if (!matches(h.get("CF-Access-Client-Id"), env.CLIENT) ||
        !matches(h.get("CF-Access-Client-Secret"), env.SECRET)) return error(403, "Denied");

    const { pathname, search } = new URL(request.url);
    const route = pathname + search;
    if (!allowed(request.method, route)) return error(404, "Unsupported path");
    const post = request.method === "POST";
    const auth = h.get("Authorization") || "";
    if (route !== "/v1/info" && !/^Bearer [0-9a-f]{64}$/.test(auth)) return error(401, "Pair on Wi-Fi");
    if (post && (!/^\d+$/.test(h.get("Content-Length") || "") || Number(h.get("Content-Length"))>2048 ||
                 !h.get("Content-Type")?.startsWith("application/json"))) return error(413, "Invalid body");
    const body = post ? await request.text() : "";
    if (body.length > 2048) return error(413, "Invalid body");
    return env.LIVE.getByName("controller").forward(route, auth, body, post);
  },
};
