import type { Adapter, AgentTurn } from "./types.js";

export interface OpenAICompatOptions {
  id: string;
  kind: string;
  name: string;
  characterId?: string;
  vendor?: string;
  auth?: "subscription" | "api-key" | "local";
  baseUrl: string;
  apiKey?: string;
  model: string;
  headers?: Record<string, string>;
  /** extra JSON fields per request (e.g. OpenClaw's `user` for session continuity) */
  extra?: (turn: AgentTurn) => Record<string, unknown>;
  /** send only the latest user message (agent keeps its own memory) */
  stateful?: boolean;
  fetchImpl?: typeof fetch;
  timeoutMs?: number;
}

/** Any OpenAI-style /chat/completions endpoint: OpenRouter, xAI Grok, OpenClaw gateway. */
export class OpenAICompatAdapter implements Adapter {
  id: string;
  kind: string;
  name: string;
  characterId: string;
  vendor?: string;
  auth?: "subscription" | "api-key" | "local";
  constructor(private o: OpenAICompatOptions) {
    this.id = o.id;
    this.kind = o.kind;
    this.name = o.name;
    this.characterId = o.characterId ?? o.id;
    this.vendor = o.vendor ?? o.id;
    this.auth = o.auth ?? "api-key";
  }

  async available() {
    return !!this.o.apiKey;
  }

  async send(turn: AgentTurn, onStatus: (s: { state: "thinking" }) => void): Promise<string> {
    onStatus({ state: "thinking" });
    const messages = [
      { role: "system", content: turn.system },
      ...(this.o.stateful ? [] : turn.history),
      { role: "user", content: turn.text },
    ];
    const signal = turn.signal ?? AbortSignal.timeout(this.o.timeoutMs ?? 120_000);
    const res = await (this.o.fetchImpl ?? fetch)(`${this.o.baseUrl.replace(/\/$/, "")}/chat/completions`, {
      method: "POST",
      signal,
      headers: {
        "content-type": "application/json",
        ...(this.o.apiKey ? { authorization: `Bearer ${this.o.apiKey}` } : {}),
        ...this.o.headers,
      },
      body: JSON.stringify({ model: this.o.model, messages, ...(this.o.extra?.(turn) ?? {}) }),
    });
    if (!res.ok) {
      const detail = (await res.text().catch(() => "")).slice(0, 300);
      throw new Error(`${this.name} returned ${res.status}${detail ? `: ${detail}` : ""}`);
    }
    const j = (await res.json()) as { choices?: { message?: { content?: string | { type: string; text?: string }[] } }[] };
    const c = j.choices?.[0]?.message?.content;
    const text = typeof c === "string" ? c : Array.isArray(c) ? c.map((p) => p.text ?? "").join("") : "";
    if (!text.trim()) throw new Error(`${this.name} returned an empty reply`);
    return text;
  }
}

export function openRouter(o: { apiKey?: string; model?: string; fetchImpl?: typeof fetch } = {}) {
  return new OpenAICompatAdapter({
    id: "openrouter",
    kind: "openrouter",
    name: "OpenRouter",
    baseUrl: "https://openrouter.ai/api/v1",
    apiKey: o.apiKey ?? process.env.OPENROUTER_API_KEY,
    model: o.model ?? process.env.OPENROUTER_MODEL ?? "openrouter/auto",
    headers: { "HTTP-Referer": "https://github.com/tylerwarburton/opencoms", "X-Title": "OpenComs" },
    fetchImpl: o.fetchImpl,
  });
}

export function grok(o: { apiKey?: string; model?: string; fetchImpl?: typeof fetch } = {}) {
  return new OpenAICompatAdapter({
    id: "grok",
    kind: "grok",
    name: "Grok (API key)",
    baseUrl: process.env.XAI_BASE_URL ?? "https://api.x.ai/v1",
    apiKey: o.apiKey ?? process.env.XAI_API_KEY,
    model: o.model ?? process.env.XAI_MODEL ?? "grok-4.7",
    fetchImpl: o.fetchImpl,
  });
}

/**
 * OpenClaw gateway's OpenAI-compatible endpoint. Must be enabled in OpenClaw:
 *   gateway.http.endpoints.chatCompletions.enabled = true
 * The `user` field gives each OpenComs thread a stable OpenClaw session.
 *
 * One gateway can run several agents. The one in `agent` keeps the id
 * "openclaw"; the others show up beside it as "openclaw:<agent>".
 */
export function openClaw(o: { url?: string; token?: string; agent?: string; names?: Record<string, string>; fetchImpl?: typeof fetch } = {}): Adapter {
  const token = o.token ?? process.env.OPENCLAW_GATEWAY_TOKEN;
  const main = o.agent ?? process.env.OPENCLAW_AGENT ?? "default";
  const base = `${(o.url ?? process.env.OPENCLAW_GATEWAY_URL ?? "http://127.0.0.1:18789").replace(/\/$/, "")}/v1`;
  const f = o.fetchImpl ?? fetch;
  const make = (agent: string, id: string, name: string) =>
    new OpenAICompatAdapter({
      id,
      kind: "openclaw",
      name,
      vendor: "openclaw",
      auth: "local",
      baseUrl: base,
      apiKey: token,
      model: `openclaw/${agent}`,
      stateful: true,
      extra: (turn) => ({ user: `opencoms:${turn.thread}` }),
      fetchImpl: o.fetchImpl,
      timeoutMs: 600_000,
    });
  const a: Adapter = make(main, "openclaw", o.names?.[main] ?? "OpenClaw");
  // Kept between checks: an agent that stays must be the same object.
  const known = new Map<string, Adapter>();
  let others: string[] = [];
  // Available when the gateway answers /v1/models (token may be optional with auth mode "none").
  a.available = async () => {
    try {
      const r = await f(`${base}/models`, { headers: token ? { authorization: `Bearer ${token}` } : {}, signal: AbortSignal.timeout(1500) });
      if (r.ok) others = agentIds(await r.json().catch(() => undefined)).filter((id) => id !== (main === "default" ? "main" : main));
      return r.ok;
    } catch {
      return false;
    }
  };
  a.siblings = () =>
    others.map((id) => {
      if (!known.has(id)) known.set(id, make(id, `openclaw:${id}`, o.names?.[id] ?? id.charAt(0).toUpperCase() + id.slice(1)));
      return known.get(id)!;
    });
  return a;
}

/** Agents in the gateway's model list, without its aliases for the default one. */
function agentIds(list: unknown): string[] {
  const data = (list as { data?: { id?: unknown }[] } | undefined)?.data;
  if (!Array.isArray(data)) return [];
  return data.flatMap(({ id }) => (typeof id === "string" && id.startsWith("openclaw/") && id !== "openclaw/default" ? [id.slice("openclaw/".length)] : []));
}
