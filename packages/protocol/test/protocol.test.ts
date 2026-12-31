import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync, readdirSync } from "node:fs";
import { join, dirname } from "node:path";
import { fileURLToPath } from "node:url";
import Ajv2020 from "ajv/dist/2020.js";
import {
  agentReply, encodeEnvelope, makeEnvelope, parseEmotionMarkers, stripEmotionMarkers,
  summarize, ulid, ULID_RE, MAX_SUMMARY_CHARS, MESSAGE_TYPES, SETUP_VENDORS, DEVICE_ACTIONS, DEVICE_PAGES,
} from "../src/index.ts";

const here = dirname(fileURLToPath(import.meta.url));
const root = join(here, "..");
const schema = JSON.parse(readFileSync(join(root, "schema/envelope.schema.json"), "utf8"));
const ajv = new (Ajv2020 as unknown as typeof Ajv2020.default)({ allErrors: true, strict: false });
const validate = ajv.compile(schema);

const load = (dir: string) =>
  readdirSync(join(root, "fixtures", dir)).map((f) => ({ f, json: JSON.parse(readFileSync(join(root, "fixtures", dir, f), "utf8")) }));

for (const { f, json } of load("valid")) {
  test(`valid fixture ${f}`, () => assert.ok(validate(json), JSON.stringify(validate.errors)));
}
for (const { f, json } of load("invalid")) {
  test(`invalid fixture ${f} is rejected`, () => assert.equal(validate(json), false));
}

test("schema type enum matches MESSAGE_TYPES", () => {
  assert.deepEqual([...schema.properties.type.enum].sort(), [...MESSAGE_TYPES].sort());
});

test("the schema knows the same device actions and pages", () => {
  const each = schema.$defs.DeviceDo.oneOf.map((o: { properties: Record<string, { const?: string; enum?: string[] }> }) => o.properties);
  assert.deepEqual(each.map((p: { action: { const: string } }) => p.action.const), [...DEVICE_ACTIONS]);
  assert.deepEqual(each.find((p: { action: { const: string } }) => p.action.const === "open").page.enum, [...DEVICE_PAGES]);
});

test("the phone can link every setup vendor, and the bridge can report it", () => {
  for (const vendor of SETUP_VENDORS) {
    const link = makeEnvelope("setup.do", { session: "s_1", action: "link", vendor }, { pair: "p_x", from: "phone" });
    const state = makeEnvelope("setup.state", { session: "s_1", control: "ok", vendors: [{ id: vendor, state: "off" }], job: { vendor, step: "testing" } }, { pair: "p_x", from: "bridge" });
    for (const env of [link, state]) assert.ok(validate(env), `${vendor}: ${JSON.stringify(validate.errors)}`);
  }
});

test("the phone can turn starting with the computer on and off", () => {
  for (const on of [true, false]) {
    const ask = makeEnvelope("setup.do", { session: "s_1", action: "startup", on }, { pair: "p_x", from: "phone" });
    const state = makeEnvelope("setup.state", { session: "s_1", control: "ok", vendors: [], startup: { on, note: "why not" } }, { pair: "p_x", from: "bridge" });
    for (const env of [ask, state]) assert.ok(validate(env), JSON.stringify(validate.errors));
  }
});

test("ulid is 26 crockford chars and time-sortable", () => {
  const a = ulid(1000), b = ulid(2000);
  assert.match(a, ULID_RE);
  assert.ok(a.slice(0, 10) < b.slice(0, 10));
});

test("makeEnvelope produces schema-valid msg.user", () => {
  const env = makeEnvelope("msg.user", { text: "hi" }, { pair: "p_x", from: "watch", agent: "echo" });
  assert.ok(validate(env), JSON.stringify(validate.errors));
  assert.equal(JSON.parse(encodeEnvelope(env)).id, env.id);
});

test("encodeEnvelope enforces 256 KB limit", () => {
  const env = makeEnvelope("msg.user", { text: "x".repeat(300 * 1024) }, { pair: "p", from: "phone" });
  assert.throws(() => encodeEnvelope(env), /limit/);
});

test("parseEmotionMarkers splits into segments", () => {
  const s = parseEmotionMarkers("<<<happy>>> Done! <<<focused-2>>> Next up: tests.");
  assert.deepEqual(s, [
    { text: "Done!", emotion: "happy" },
    { text: "Next up: tests.", emotion: "focused" },
  ]);
});

test("parseEmotionMarkers uses default emotion before first marker", () => {
  assert.deepEqual(parseEmotionMarkers("Hello <<<sad>>> bye", "talking"), [
    { text: "Hello", emotion: "talking" },
    { text: "bye", emotion: "sad" },
  ]);
});

test("stripEmotionMarkers removes markers", () => {
  assert.equal(stripEmotionMarkers("<<<happy>>>Yes <<<sad-3>>> no"), "Yes no");
});

test("summarize caps length on a word boundary", () => {
  const long = "word ".repeat(60);
  const s = summarize(long);
  assert.ok(s.length <= MAX_SUMMARY_CHARS);
  assert.ok(s.endsWith("…"));
});

test("agentReply yields a schema-valid msg.agent", () => {
  const body = agentReply("<<<happy>>> All green. <<<thinking>>> Want me to ship it?");
  const env = makeEnvelope("msg.agent", body, { pair: "p", from: "bridge", agent: "echo" });
  assert.ok(validate(env), JSON.stringify(validate.errors));
  assert.equal(body.text, "All green. Want me to ship it?");
});
