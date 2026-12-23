// OpenClaw plugin: one route, POST /opencoms/voice, behind the gateway's own sign-in.
// It trades the ElevenLabs key on this server for single-use passes and lists the
// voices. It has no tools, so agents can't use it, and it never returns the key.
import { readFile } from "node:fs/promises";
import { homedir } from "node:os";
import { join } from "node:path";

const API = "https://api.elevenlabs.io";
const MAX = { listen: 3, speak: 6 };
/** ElevenLabs lets a pass live 15 minutes. */
const PASS_SECONDS = 900;
/** A forgotten open microphone stops costing credit after this. */
const MAX_LISTEN_SECONDS = 300;
const PER_MINUTE = 30;

export default {
  id: "opencoms-voice",
  name: "OpenComs voice",
  description: "Hands OpenComs short-lived ElevenLabs passes. The key stays on this server.",
  register(api) {
    api.registerHttpRoute({ path: "/opencoms/voice", auth: "gateway", match: "exact", handler: createHandler({ config: api.pluginConfig ?? {} }) });
  },
};

export function createHandler({ config = {}, env = process.env, fetchImpl = fetch, now = Date.now } = {}) {
  let recent = [];
  return async (req, res) => {
    const answer = (status, body) => {
      res.statusCode = status;
      res.setHeader("content-type", "application/json");
      res.setHeader("cache-control", "no-store");
      res.end(JSON.stringify(body));
      return true;
    };
    if (req.method !== "POST") return answer(405, { error: "Use POST." });
    recent = recent.filter((t) => t > now() - 60_000);
    if (recent.length >= PER_MINUTE) return answer(429, { error: "Too many voice requests. Try again in a minute." });
    recent.push(now());

    let ask;
    try {
      ask = parse(await readBody(req));
    } catch (e) {
      return answer(400, { error: e.message });
    }
    const key = await readKey(config, env);
    if (!key) return answer(404, { error: "No ElevenLabs key on the server." });

    const call = async (method, path) => {
      const r = await fetchImpl(API + path, { method, headers: { "xi-api-key": key }, signal: AbortSignal.timeout(8_000) });
      if (!r.ok) throw new Error(await reason(r));
      return r.json();
    };
    const passes = (n, path) => Promise.all(Array.from({ length: n }, async () => (await call("POST", path)).token));
    try {
      const [listen, speak, voices] = await Promise.all([
        passes(ask.listen, `/v1/single-use-token/realtime_scribe?max_session_duration_seconds=${MAX_LISTEN_SECONDS}`),
        passes(ask.speak, "/v1/single-use-token/tts_websocket"),
        ask.voices ? call("GET", "/v2/voices?page_size=100") : undefined,
      ]);
      return answer(200, {
        listen,
        speak,
        expiresIn: PASS_SECONDS,
        ...(voices ? { voices: (voices.voices ?? []).map((v) => ({ id: v.voice_id, name: v.name })) } : {}),
      });
    } catch (e) {
      return answer(502, { error: ["TimeoutError", "TypeError"].includes(e?.name) ? "The server couldn't reach ElevenLabs." : String(e?.message ?? e).replaceAll(key, "[key]") });
    }
  };
}

function parse(text) {
  const b = JSON.parse(text || "{}");
  if (!b || typeof b !== "object" || Array.isArray(b)) throw new Error("Expected a JSON object.");
  const count = (k) => {
    const n = b[k] ?? 0;
    if (!Number.isInteger(n) || n < 0 || n > MAX[k]) throw new Error(`"${k}" must be 0 to ${MAX[k]}.`);
    return n;
  };
  return { listen: count("listen"), speak: count("speak"), voices: b.voices === true };
}

async function readBody(req) {
  let text = "";
  for await (const chunk of req) {
    text += chunk;
    if (text.length > 4_096) throw new Error("Request too large.");
  }
  return text;
}

/** Read each time, so a changed key works without a restart. */
async function readKey(config, env) {
  const name = config.keyName ?? "ELEVENLABS_API_KEY";
  if (!config.keyFile) return env[name];
  const file = config.keyFile.replace(/^~(?=\/)/, homedir());
  const text = await readFile(file.startsWith("/") ? file : join(homedir(), file), "utf8").catch(() => "");
  for (const line of text.split(/\r?\n/)) {
    const m = /^\s*(?:export\s+)?([A-Za-z_]\w*)\s*=\s*(.*?)\s*$/.exec(line);
    if (m?.[1] === name) return m[2].replace(/^(["'])(.*)\1$/, "$2") || undefined;
  }
  return undefined;
}

async function reason(r) {
  const d = (await r.json().catch(() => undefined))?.detail;
  if (d?.status === "missing_permissions") return "The ElevenLabs key isn't allowed to do this.";
  if (r.status === 401 || r.status === 403) return "ElevenLabs refused the key.";
  return `ElevenLabs answered with error ${r.status}.`;
}
