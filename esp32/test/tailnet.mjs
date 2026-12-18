import assert from "node:assert/strict";
import { timingSafeEqual } from "node:crypto";
import { Readable } from "node:stream";
import { test } from "node:test";
import phone from "../relay/phone.mjs";
import { handler, validate } from "../relay/tailnet.mjs";

// The Workers runtime adds timingSafeEqual to SubtleCrypto.
crypto.subtle.timingSafeEqual ??= timingSafeEqual;
const config = {
  listen: "100.64.0.1", phone: "100.64.0.2",
  host: "esp32-ac-gateway-0123456789.sample.workers.dev",
  CLIENT: "a".repeat(32), SECRET: "b".repeat(64), instance: "c".repeat(32),
};
const token = "Bearer " + "d".repeat(64);
const info = { platform:"esp32", product:"raspberry-ac", api_version:1, instance_id:config.instance };

async function call(exchange, options = {}) {
  const { url="/v1/info", method="GET", headers={}, body="", peer=config.phone, local=config.listen } = options;
  const req = Object.assign(Readable.from(body ? [Buffer.from(body)] : []), {
    socket: { remoteAddress:peer, localAddress:local }, url, method,
    headers: { host:config.listen + ":8765", ...headers },
  });
  const result = {};
  await handler(config, exchange)(req, {
    writeHead(status) { result.status = status; },
    end(json) { result.data = JSON.parse(json); },
  });
  return result;
}

test("restrict the listener, upstream and phone", () => {
  for (const bad of [{listen:"0.0.0.0"}, {phone:"192.168.1.1"}, {listen:"100.128.0.1"},
    {phone:config.listen}, {host:"http://example.test"}, {host:config.host+".example.test"}, {SECRET:""}])
    assert.throws(() => validate({...config, ...bad}));
});

test("reject other sources and LAN-only actions before any forwarding", async () => {
  let total = 0;
  for (const options of [{peer:"100.64.0.9"}, {local:"192.168.1.2"}, {headers:{origin:"null"}},
    {headers:{host:"other"}}, {url:"/device"}, {url:"/v1/pair",method:"POST"}, {url:"/v1/remote"},
    {url:"/v1/state"}, {url:"/v1/commands",method:"POST",headers:{authorization:token}},
    {url:"/v1/info?other"}, {url:"https://example.test/v1/info"}, {url:"/v1/stats/export?after_id=0&limit=51"}]) {
    const reply = await call(() => total++, options);
    assert.ok(reply.status >= 400 && reply.status < 500);
  }
  assert.equal(total,0);
});

test("identity is checked without forwarding any phone token or arbitrary headers", async () => {
  let sent;
  const reply = await call(async options => {
    sent = options;
    return {status:200, data:info};
  }, {headers:{authorization:token, cookie:"omit", "cf-access-client-id":"other"}});
  assert.equal(reply.status,200);
  assert.equal(sent.hostname,config.host);
  assert.deepEqual(sent.headers, {"CF-Access-Client-Id":config.CLIENT,"CF-Access-Client-Secret":config.SECRET});
  assert.equal((await call(async () => ({status:200,data:{...info, instance_id:"different"}}))).status,502);
});

test("the gateway denies missing credentials and cannot establish a board socket", async () => {
  const env = {...config, LIVE:{getByName(){assert.fail("no board calls");}}};
  const creds = {"CF-Access-Client-Id":config.CLIENT,"CF-Access-Client-Secret":config.SECRET};
  for (const [url, headers, code] of [
    ["/v1/info", {}, 403], ["/v1/state", creds, 401], ["/device", creds, 404],
    ["/device", {...creds,Upgrade:"websocket"}, 403], ["/v1/remote",creds,404],
  ]) assert.equal((await phone.fetch(new Request("https://example.test"+url,{headers}),env)).status,code);
});

test("the two hops preserve paired requests and never retry a command", async () => {
  const commands = [];
  const env = {...config, LIVE:{getByName(name) {
    assert.equal(name,"controller");
    return {forward(...args) {commands.push(args);return Response.json({sent:true});}};
  }}};
  const mock = async (options,body) => {
    const req = new Request("https://"+options.hostname+options.path,{...options,body});
    const result = await phone.fetch(req,env);
    return {status:result.status,data:await result.json()};
  };
  const headers = {authorization:token};
  for (const url of ["/v1/state","/v1/energy","/v1/stats","/v1/stats/export?after_id=7&limit=50"]) {
    assert.equal((await call(mock,{url,headers})).status,200);
    assert.deepEqual(commands.pop(),[url,token,"",false]);
  }
  const body = JSON.stringify({command:"test-only",request_id:"fixture"});
  const post = {url:"/v1/commands", method:"POST", body, headers:{...headers,
    "content-type":"application/json","content-length":String(Buffer.byteLength(body))}};
  assert.equal((await call(mock,post)).status,200);
  assert.deepEqual(commands,[[post.url,token,body,true]]);
  let attempts = 0;
  const lost = await call(async () => { attempts++;throw new Error("unconfirmed"); },post);
  assert.equal(lost.status,502);
  assert.equal(attempts,1);
});
