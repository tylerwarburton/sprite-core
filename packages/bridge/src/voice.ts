import type { AgentConfig } from "./adapters/index.js";

/** Same limits as the protocol's schema. */
const MAX = { listen: 3, speak: 6 };
const PER_MINUTE = 30;

export interface VoiceState {
  ref: string;
  available: boolean;
  listen?: string[];
  speak?: string[];
  expiresIn?: number;
  voices?: { id: string; name: string }[];
  note?: string;
}

export interface VoiceHostOptions {
  /** passes spend the owner's credit, so only a phone that proved itself gets any */
  allowed: () => boolean;
  openclaw?: AgentConfig["openclaw"];
  fetchImpl?: typeof fetch;
  now?: () => number;
}

/**
 * Speech passes for the phone (SPEC.md §3, `voice.*`). The ElevenLabs key lives on
 * the OpenClaw server, where the plugin in integrations/openclaw-voice trades it
 * for passes. Neither this computer nor the phone ever sees the key.
 */
export class VoiceHost {
  private recent: number[] = [];
  private now: () => number;

  constructor(private o: VoiceHostOptions) {
    this.now = o.now ?? Date.now;
  }

  async get(ref: string, body: unknown): Promise<VoiceState> {
    const ask = parseVoiceGet(body);
    if (!ask) return { ref, available: true, note: "This computer didn't understand the request. Update OpenComs on it." };
    if (!this.o.allowed()) return { ref, available: false, note: "Scan a new code from your computer first." };
    const url = this.o.openclaw?.url ?? process.env.OPENCLAW_GATEWAY_URL;
    const token = this.o.openclaw?.token ?? process.env.OPENCLAW_GATEWAY_TOKEN;
    if (!url && !token) return { ref, available: false };
    this.recent = this.recent.filter((t) => t > this.now() - 60_000);
    if (this.recent.length >= PER_MINUTE) return { ref, available: true, note: "Too many voice requests. Try again in a minute." };
    this.recent.push(this.now());

    let r: Response;
    try {
      r = await (this.o.fetchImpl ?? fetch)(`${(url ?? "http://127.0.0.1:18789").replace(/\/$/, "")}/opencoms/voice`, {
        method: "POST",
        headers: { "content-type": "application/json", ...(token ? { authorization: `Bearer ${token}` } : {}) },
        body: JSON.stringify(ask),
        signal: AbortSignal.timeout(10_000),
      });
    } catch {
      return { ref, available: true, note: "Your computer couldn't reach the OpenClaw server." };
    }
    // No plugin there, or no key for it.
    if (r.status === 404) return { ref, available: false };
    const j = (await r.json().catch(() => undefined)) as Record<string, unknown> | undefined;
    if (!r.ok || !j) return { ref, available: true, note: typeof j?.error === "string" ? j.error.slice(0, 200) : `The OpenClaw server answered with error ${r.status}.` };
    const passes = (x: unknown, max: number) => (Array.isArray(x) ? x.filter((p): p is string => typeof p === "string" && p.length > 0 && p.length <= 4096).slice(0, max) : []);
    return {
      ref,
      available: true,
      listen: passes(j.listen, MAX.listen),
      speak: passes(j.speak, MAX.speak),
      ...(Number.isInteger(j.expiresIn) && (j.expiresIn as number) > 0 && (j.expiresIn as number) <= 3600 ? { expiresIn: j.expiresIn as number } : {}),
      ...(Array.isArray(j.voices) ? { voices: voices(j.voices) } : {}),
    };
  }
}

function voices(list: unknown[]) {
  return list
    .filter((v): v is { id: string; name: string } => typeof (v as { id?: unknown })?.id === "string" && typeof (v as { name?: unknown }).name === "string")
    .filter((v) => v.id && v.id.length <= 64 && v.name)
    .slice(0, 200)
    .map((v) => ({ id: v.id, name: v.name.slice(0, 120) }));
}

/** Counts and a yes or no, nothing else: null for anything the schema wouldn't accept. */
export function parseVoiceGet(body: unknown): { listen: number; speak: number; voices: boolean } | null {
  if (!body || typeof body !== "object" || Array.isArray(body)) return null;
  const b = body as Record<string, unknown>;
  if (Object.keys(b).some((k) => !["listen", "speak", "voices"].includes(k))) return null;
  const count = (k: "listen" | "speak") => {
    const n = b[k] ?? 0;
    return Number.isInteger(n) && (n as number) >= 0 && (n as number) <= MAX[k] ? (n as number) : null;
  };
  const listen = count("listen");
  const speak = count("speak");
  if (listen === null || speak === null || (b.voices !== undefined && typeof b.voices !== "boolean")) return null;
  return { listen, speak, voices: b.voices === true };
}
