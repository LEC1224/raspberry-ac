// An optional private entry point for an already paired Android phone.
// Only the two gateway credentials are stored here. The ESP32 decides whether
// the phone's bearer token is valid. Never persist or log requests or responses.
import http from "node:http";
import https from "node:https";
import { isIPv4 } from "node:net";
import { readFileSync } from "node:fs";
import { pathToFileURL } from "node:url";
import { allowed } from "./phone.mjs";

const port = 8765;

function tailnet(ip) {
  return typeof ip === "string" && isIPv4(ip) && /^100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\./.test(ip);
}

export function validate(config) {
  if (!tailnet(config.listen) || !tailnet(config.phone) || config.listen === config.phone ||
      !/^esp32-ac-gateway-[a-z0-9]{10,20}\.[a-z0-9-]+\.workers\.dev$/.test(config.host) ||
      !/^[0-9a-f]{32}$/.test(config.instance) || !/^[0-9a-f]{32}$/.test(config.CLIENT) ||
      !/^[0-9a-f]{64}$/.test(config.SECRET))
    throw new Error("Invalid private relay configuration");
}

function send(res, status, value) {
  const body = JSON.stringify(value);
  res.writeHead(status, { "Content-Type": "application/json", "Cache-Control": "no-store",
    "Content-Length": Buffer.byteLength(body), "X-Content-Type-Options": "nosniff" });
  res.end(body);
}

// One outbound request, a fixed HTTPS destination, no redirects or retries.
async function exchange(options, body) {
  const reply = await new Promise((resolve, reject) => {
    const upstream = https.request(options, resolve);
    upstream.on("error", reject);
    upstream.end(body);
  });
  const chunks = [];
  let size = 0;
  if (reply.statusCode >= 300 && reply.statusCode < 400 ||
      !reply.headers["content-type"]?.startsWith("application/json")) {
    reply.destroy();
    throw new Error("Unexpected upstream reply");
  }
  for await (const chunk of reply) {
    size += chunk.length;
    if (size > 262144) throw new Error("Oversized reply");
    chunks.push(chunk);
  }
  return { status: reply.statusCode, data: JSON.parse(Buffer.concat(chunks).toString()) };
}

export function handler(config, request = exchange) {
  validate(config);
  return async (req, res) => {
    const fail = (status, error) => send(res, status, { error });
    const h = req.headers;
    if (req.socket.remoteAddress !== config.phone || req.socket.localAddress !== config.listen ||
        h.host !== config.listen + ":" + port || h.origin !== undefined || h.upgrade !== undefined ||
        h["transfer-encoding"] !== undefined) return fail(403, "Denied");
    if (!allowed(req.method, req.url)) return fail(404, "Unsupported path");
    const info = req.url === "/v1/info";
    if (!info && !/^Bearer [0-9a-f]{64}$/.test(h.authorization)) return fail(401, "Pair on Wi-Fi");
    const post = req.method === "POST";
    const length = Number(h["content-length"] || 0);
    if (!Number.isInteger(length) || (post ? length < 1 || length > 2048 ||
        !h["content-type"]?.startsWith("application/json") : length !== 0)) return fail(413, "Invalid body");

    try {
      const headers = { "CF-Access-Client-Id": config.CLIENT, "CF-Access-Client-Secret": config.SECRET };
      if (!info) headers.Authorization = h.authorization;
      let body;
      if (post) {
        const chunks = [];
        for await (const chunk of req) chunks.push(chunk);
        body = Buffer.concat(chunks);
        if (body.length !== length) return fail(400, "Incomplete request");
        headers["Content-Type"] = "application/json";
        headers["Content-Length"] = body.length;
      }
      if (res.destroyed) return;
      const { status, data } = await request({ hostname: config.host, path: req.url,
        method: req.method, headers, signal: AbortSignal.timeout(6800) }, body);
      if (info && status === 200 && (data.platform !== "esp32" || data.product !== "raspberry-ac" ||
          data.api_version !== 1 || data.instance_id !== config.instance)) return fail(502, "Different controller");
      send(res, status, data);
    } catch {
      if (!res.destroyed) fail(502, post ? "No confirmation. Check settings before retrying." : "Relay unavailable");
    }
  };
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const config = JSON.parse(readFileSync(new URL("./private.json", import.meta.url), "utf8"));
  const server = http.createServer({ requestTimeout: 8000, headersTimeout: 5000 }, handler(config));
  server.maxConnections = 12;
  server.on("error", err => {
    // At boot the Tailscale interface can appear after the task starts.
    if (err.code === "EADDRNOTAVAIL") setTimeout(listen, 5000);
    else throw err;
  });
  function listen() { server.listen(port, config.listen); }
  listen();
}
