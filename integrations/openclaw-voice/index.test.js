import { test } from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { Readable } from "node:stream";
import plugin, { createHandler } from "./index.js";

const KEY = "sk_secret_value";

function eleven(fail) {
  const calls = [];
  let n = 0;
  const fetchImpl = async (url, o) => {
    calls.push({ url, method: o.method, key: o.headers["xi-api-key"] });
    if (fail) return new Response(JSON.stringify(fail.body ?? {}), { status: fail.status });
    if (url.includes("/v2/voices")) return Response.json({ voices: [{ voice_id: "v1", name: "Darian - Laid-back", samples: ["private"] }] });
    return Response.json({ token: `pass_${++n}` });
  };
  return { calls, fetchImpl };
}

async function post(handler, body, method = "POST") {
  const req = Object.assign(Readable.from([typeof body === "string" ? body : JSON.stringify(body)]), { method });
  const res = { headers: {}, setHeader(k, v) { this.headers[k] = v; }, end(t) { this.text = t; } };
  assert.equal(await handler(req, res), true);
  return { status: res.statusCode, text: res.text, json: JSON.parse(res.text) };
}

test("registers one route behind the gateway's sign-in, and no tools", () => {
  const routes = [];
  plugin.register({ registerHttpRoute: (r) => routes.push(r) }); // anything else would throw
  assert.equal(routes.length, 1);
  assert.equal(routes[0].auth, "gateway");
});

test("gives passes and voices, never the key", async () => {
  const e = eleven();
  const r = await post(createHandler({ env: { ELEVENLABS_API_KEY: KEY }, fetchImpl: e.fetchImpl }), { listen: 1, speak: 2, voices: true });
  assert.equal(r.status, 200);
  assert.equal(r.json.listen.length, 1);
  assert.equal(r.json.speak.length, 2);
  assert.equal(new Set([...r.json.listen, ...r.json.speak]).size, 3);
  assert.equal(r.json.expiresIn, 900);
  assert.deepEqual(r.json.voices, [{ id: "v1", name: "Darian - Laid-back" }]);
  assert.ok(!r.text.includes(KEY));
  assert.ok(e.calls.every((c) => c.key === KEY && c.url.startsWith("https://api.elevenlabs.io/")));
});

test("reads the key from an env file, fresh each time", async () => {
  const file = join(mkdtempSync(join(tmpdir(), "voice-")), "shared.env");
  const e = eleven();
  const h = createHandler({ config: { keyFile: file }, env: {}, fetchImpl: e.fetchImpl });
  assert.equal((await post(h, { speak: 1 })).status, 404);
  writeFileSync(file, `# keys\nOTHER=x\nexport ELEVENLABS_API_KEY="${KEY}"\n`);
  assert.equal((await post(h, { speak: 1 })).status, 200);
  assert.equal(e.calls[0].key, KEY);
});

test("refuses odd requests before using the key", async () => {
  const e = eleven();
  const h = createHandler({ env: { ELEVENLABS_API_KEY: KEY }, fetchImpl: e.fetchImpl });
  for (const b of [{ speak: 100 }, { listen: -1 }, { speak: "2" }, "not json", "[]", "x".repeat(5_000)]) assert.equal((await post(h, b)).status, 400);
  assert.equal((await post(h, "", "GET")).status, 405);
  assert.equal(e.calls.length, 0);
});

test("limits requests per minute", async () => {
  let t = 1_000_000;
  const h = createHandler({ env: { ELEVENLABS_API_KEY: KEY }, fetchImpl: eleven().fetchImpl, now: () => t });
  for (let i = 0; i < 30; i++) assert.equal((await post(h, { speak: 1 })).status, 200);
  assert.equal((await post(h, { speak: 1 })).status, 429);
  t += 61_000;
  assert.equal((await post(h, { speak: 1 })).status, 200);
});

test("says why ElevenLabs refused, without the key", async () => {
  const run = (fail) => post(createHandler({ env: { ELEVENLABS_API_KEY: KEY }, fetchImpl: eleven(fail).fetchImpl }), { speak: 1 });
  assert.match((await run({ status: 401, body: { detail: { status: "missing_permissions", message: KEY } } })).json.error, /isn't allowed/);
  assert.match((await run({ status: 401 })).json.error, /refused the key/);
  const broken = await post(createHandler({ env: { ELEVENLABS_API_KEY: KEY }, fetchImpl: async () => { throw new Error(`bad header ${KEY}`); } }), { speak: 1 });
  assert.equal(broken.status, 502);
  assert.ok(!broken.text.includes(KEY));
});
