import http from "node:http";
import https from "node:https";
import type { Adapter, AgentTurn, ModelInfo } from "./types.js";
import type { ChatFile } from "../files.js";
import { changeOpenClaw } from "../connect.js";
import { askLocal } from "../connections.js";
import { model } from "../models.js";
import { dataUrl, pictures, readable, textWithFiles } from "./content.js";

export interface OpenAICompatOptions {
  id: string;
  kind: string;
  name: string;
  characterId?: string;
  vendor?: string;
  auth?: "subscription" | "api-key" | "local";
  baseUrl: string;
  apiKey?: string;
  /** left out: the first chat model the endpoint lists */
  model?: string;
  /** answers without a key, so whether it's there takes a look */
  local?: boolean;
  headers?: Record<string, string>;
  /** extra JSON fields per request (e.g. OpenClaw's `user` for session continuity) */
  extra?: (turn: AgentTurn) => Record<string, unknown>;
  /** kinds of attachment the endpoint accepts */
  takes?: string[];
  /** which of the endpoint's models the person can choose from. Left out: none */
  choose?: RegExp;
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
  takes?: string[];
  choice?: Adapter["choice"];
  models?: Adapter["models"];
  showsModel?: true;
  runs?: Adapter["runs"];
  constructor(private o: OpenAICompatOptions) {
    // OpenClaw and Hermes are agents themselves: the model behind them is theirs to tell.
    if (!o.stateful && (o.model || o.choose)) this.runs = () => this.using();
    if (o.choose) this.models = () => this.list(o.choose!);
    this.takes = o.takes;
    this.id = o.id;
    this.kind = o.kind;
    this.name = o.name;
    this.characterId = o.characterId ?? o.id;
    this.vendor = o.vendor ?? o.id;
    this.auth = o.auth ?? "api-key";
  }

  async available() {
    if (this.o.local) return this.list(/./).then(() => true, () => false);
    return !!this.o.apiKey;
  }

  private async list(which: RegExp) {
    const r = await (this.o.fetchImpl ?? fetch)(`${this.o.baseUrl.replace(/\/$/, "")}/models`, { headers: this.o.apiKey ? { authorization: `Bearer ${this.o.apiKey}` } : {}, signal: AbortSignal.timeout(this.o.local ? 3000 : 15_000) });
    if (!r.ok) throw new Error(`${this.name} returned ${r.status}`);
    const { data } = (await r.json()) as { data?: { id?: string }[] };
    if (!Array.isArray(data)) throw new Error(`${this.name} listed no models`);
    const ids = data.map((m) => m.id ?? "").filter((id) => which.test(id));
    return ids.flatMap((id) => model(id, undefined, undefined, undefined, id === (this.o.model ?? ids[0])));
  }

  private async firstModel() {
    const first = (await this.list(this.o.choose ?? /./))[0]?.id;
    if (!first) throw new Error(`${this.name} has no model to talk to yet`);
    return first;
  }

  private async using() {
    return this.choice?.().model ?? this.o.model ?? (await this.firstModel());
  }

  async send(turn: AgentTurn, onStatus: (s: { state: "thinking" }) => void): Promise<string> {
    onStatus({ state: "thinking" });
    const turns = [...(this.o.stateful ? [] : turn.history), { role: "user" as const, content: turn.text, files: turn.files }];
    const seen = pictures(turns);
    const files = !!this.o.takes?.includes("video"); // only OpenRouter takes more than pictures
    const asIs = (f: ChatFile) => files && (f.mime === "application/pdf" || f.kind === "video") && readable(f);
    const use = await this.using();
    const messages = [
      { role: "system", content: turn.system },
      ...turns.map((m) => {
        const parts = (m.files ?? []).flatMap((f): object[] => {
          if (seen.has(f)) return [{ type: "image_url", image_url: { url: dataUrl(f) } }];
          if (!asIs(f)) return [];
          return [f.kind === "video" ? { type: "video_url", video_url: { url: dataUrl(f) } } : { type: "file", file: { filename: f.name, file_data: dataUrl(f) } }];
        });
        const text = textWithFiles(m, (f) => seen.has(f) || asIs(f));
        return { role: m.role, content: parts.length ? [{ type: "text", text }, ...parts] : text };
      }),
    ];
    const limit = AbortSignal.timeout(this.o.timeoutMs ?? 120_000);
    const signal = turn.signal ? AbortSignal.any([turn.signal, limit]) : limit;
    // fetch gives up after 5 minutes without an answer, whatever the time limit says.
    const post = this.o.fetchImpl ?? ((this.o.timeoutMs ?? 0) > 300_000 ? patientFetch : fetch);
    const res = await post(`${this.o.baseUrl.replace(/\/$/, "")}/chat/completions`, {
      method: "POST",
      signal,
      headers: {
        "content-type": "application/json",
        ...(this.o.apiKey ? { authorization: `Bearer ${this.o.apiKey}` } : {}),
        ...this.o.headers,
      },
      body: JSON.stringify({ model: use, messages, ...(this.o.extra?.(turn) ?? {}) }),
    }).catch((e: Error) => {
      throw e.name === "TimeoutError" ? new Error(`${this.name} took too long, so I stopped waiting`) : e;
    });
    if (!res.ok) {
      const detail = (await res.text().catch(() => "")).slice(0, 300);
      throw new Error(`${this.name} returned ${res.status}${detail ? `: ${detail}` : ""}`);
    }
    const j = (await res.json()) as { error?: { message?: string }; hermes?: { error?: string }; choices?: { finish_reason?: string; error?: { message?: string }; message?: { content?: string | { type: string; text?: string }[] } }[] };
    const c = j.choices?.[0]?.message?.content;
    const text = typeof c === "string" ? c : Array.isArray(c) ? c.map((p) => p.text ?? "").join("") : "";
    // OpenRouter and Hermes say 200 to an error that came up while the answer was being written.
    const error = j.error ?? j.choices?.[0]?.error;
    if (error || j.choices?.[0]?.finish_reason === "error") throw new Error(`${this.name} failed: ${(error?.message || j.hermes?.error || text.trim() || "no reason given").slice(0, 300)}`);
    if (!text.trim()) throw new Error(`${this.name} returned an empty reply`);
    return text;
  }
}

/** Like fetch for a POST with a text body, but waits as long as `signal` allows. */
export const patientFetch = ((input: string, init: { method?: string; headers?: Record<string, string>; body?: string; signal?: AbortSignal } = {}) =>
  new Promise<Response>((resolve, reject) => {
    const url = new URL(input);
    const req = (url.protocol === "https:" ? https : http).request(url, { method: init.method ?? "GET", headers: { ...init.headers, "content-length": Buffer.byteLength(init.body ?? "") } }, (res) => {
      const parts: Buffer[] = [];
      res.on("data", (d: Buffer) => parts.push(d));
      res.on("error", reject);
      res.on("end", () => resolve(new Response(Buffer.concat(parts), { status: res.statusCode ?? 502 })));
    });
    const stop = () => {
      reject(init.signal!.reason);
      req.destroy();
    };
    if (init.signal?.aborted) return stop();
    init.signal?.addEventListener("abort", stop, { once: true });
    req.on("close", () => init.signal?.removeEventListener("abort", stop));
    req.on("error", reject);
    // Routers forget a connection that stays quiet for minutes.
    req.on("socket", (s) => s.setKeepAlive(true, 30_000));
    req.end(init.body);
  })) as unknown as typeof fetch;

export function openRouter(o: { apiKey?: string; model?: string; fetchImpl?: typeof fetch } = {}) {
  return new OpenAICompatAdapter({
    id: "openrouter",
    kind: "openrouter",
    name: "OpenRouter",
    takes: ["image", "video", "file"],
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
    takes: ["image", "file"],
    baseUrl: process.env.XAI_BASE_URL ?? "https://api.x.ai/v1",
    apiKey: o.apiKey ?? process.env.XAI_API_KEY,
    model: o.model ?? process.env.XAI_MODEL ?? "grok-4.7",
    choose: /^grok-(?!.*(image|imagine|video|voice))/,
    fetchImpl: o.fetchImpl,
  });
}

/** Where OpenClaw listens unless it's told otherwise. */
export const OPENCLAW_URL = "http://127.0.0.1:18789";

/** Where the person's OpenClaw is, if they set one up. */
export function openClawGateway(o: { url?: string; token?: string } = {}): { url: string; token?: string } | undefined {
  const url = o.url ?? process.env.OPENCLAW_GATEWAY_URL;
  const token = o.token ?? process.env.OPENCLAW_GATEWAY_TOKEN;
  return url || token ? { url: (url ?? OPENCLAW_URL).replace(/\/$/, ""), token } : undefined;
}

/**
 * OpenClaw gateway's OpenAI-compatible endpoint. Must be enabled in OpenClaw:
 *   gateway.http.endpoints.chatCompletions.enabled = true
 * The `user` field gives each OpenComs thread a stable OpenClaw session.
 *
 * One gateway can run several agents. The main one has the id "openclaw"; the
 * others show up beside it as "openclaw:<agent>". Which one is main, and what
 * they're called, comes from the gateway itself, so a rename there shows up
 * here. `agent` picks another main one; `names` fills in for agents the
 * gateway gives no name for.
 */
export function openClaw(o: { url?: string; token?: string; agent?: string; names?: Record<string, string>; fetchImpl?: typeof fetch } = {}): Adapter {
  const token = o.token ?? process.env.OPENCLAW_GATEWAY_TOKEN;
  const chosen = o.agent ?? process.env.OPENCLAW_AGENT;
  const base = (o.url ?? process.env.OPENCLAW_GATEWAY_URL ?? OPENCLAW_URL).replace(/\/$/, "");
  const f = o.fetchImpl ?? fetch;
  // OpenClaw's own "default" alias stops working once it has several agents.
  let main = chosen && chosen !== "default" ? chosen : undefined;
  const make = (agent: () => string, id: string, name: string) => {
    const x: Adapter = new OpenAICompatAdapter({
      id,
      kind: "openclaw",
      name,
      vendor: "openclaw",
      auth: "local",
      baseUrl: `${base}/v1`,
      apiKey: token,
      model: "openclaw/default",
      stateful: true,
      takes: ["image", "file"],
      extra: (turn) => ({ model: `openclaw/${agent()}`, user: `opencoms:${turn.thread}` }),
      fetchImpl: o.fetchImpl,
      // A task answers only when it's done. The usual web server in front of OpenClaw waits an hour at most.
      timeoutMs: 59 * 60_000,
    });
    x.showsModel = true;
    x.models = () => modelOf(agent());
    x.connections = () => askLocal("openclaw", base);
    x.changeConnection = changeOpenClaw();
    return x;
  };
  const a: Adapter = make(() => main ?? "default", "openclaw", (main && o.names?.[main]) || "OpenClaw");
  a.primary = true;
  // Kept between checks: an agent that stays must be the same object.
  const known = new Map<string, Adapter>();
  const names = new Map<string, string>();
  let others: string[] = [];

  /** JSON from the gateway, or undefined if it won't say. */
  const ask = async (path: string, body?: unknown, ms = 1500): Promise<unknown> => {
    const r = await f(`${base}${path}`, {
      method: body ? "POST" : "GET",
      headers: { ...(token ? { authorization: `Bearer ${token}` } : {}), ...(body ? { "content-type": "application/json" } : {}) },
      ...(body ? { body: JSON.stringify(body) } : {}),
      signal: AbortSignal.timeout(ms),
    }).catch(() => undefined);
    return r?.ok ? await r.json().catch(() => undefined) : undefined;
  };

  /** What an agent answers a new conversation from OpenComs with. Asking doesn't start one. */
  const modelOf = async (agent: string) => {
    const r = (await ask("/tools/invoke", { tool: "session_status", sessionKey: `agent:${agent}:openai-user:opencoms:status`, args: {} }, 10_000)) as
      | { result?: { details?: { statusText?: unknown } } }
      | undefined;
    if (!r) throw new Error("OpenClaw didn't say");
    return statusModel(r.result?.details?.statusText);
  };

  // Available when the gateway answers /v1/models (token may be optional with auth mode "none").
  a.available = async () => {
    const [models, page] = await Promise.all([ask("/v1/models"), ask("/control-ui-config.json")]);
    if (models === undefined) return false;
    const ids = agentIds(models);
    // The settings OpenClaw's own web page starts with: its main agent and what that's called.
    const { assistantAgentId: mainId, assistantName } = (page ?? {}) as { assistantAgentId?: unknown; assistantName?: unknown };
    if (!chosen || chosen === "default") {
      if (typeof mainId === "string" && ids.includes(mainId)) main = mainId;
      else if (ids.length === 1) main = ids[0];
    }
    // The agents the main one can hand work to, with their names.
    if (main && ids.length > 1) {
      const list = (await ask("/tools/invoke", { tool: "agents_list", agentId: main, args: {} })) as { result?: { details?: { agents?: unknown } } } | undefined;
      const agents = list?.result?.details?.agents;
      if (Array.isArray(agents)) for (const x of agents as { id?: unknown; name?: unknown }[]) learn(x?.id, x?.name);
    }
    // "Assistant" is what OpenClaw says when the agent has no name.
    if (assistantName !== "Assistant") learn(mainId, assistantName);
    others = ids.filter((id) => id !== (main ?? "main"));
    a.name = (main && nameOf(main)) || "OpenClaw";
    for (const [id, x] of known) x.name = nameOf(id) ?? capitalized(id);
    return true;
  };
  const learn = (id: unknown, name: unknown) => {
    if (typeof id !== "string" || typeof name !== "string" || !name.trim()) return;
    // An agent without a name of its own is listed under its id.
    if (name.trim() === id) names.delete(id);
    else names.set(id, name.trim().slice(0, 40));
  };
  const nameOf = (id: string) => names.get(id) ?? o.names?.[id];
  a.siblings = () =>
    others.map((id) => {
      if (!known.has(id)) known.set(id, make(() => id, `openclaw:${id}`, nameOf(id) ?? capitalized(id)));
      return known.get(id)!;
    });
  a.member = (id) => (id === main ? a : known.get(id));
  return a;
}

const capitalized = (id: string) => id.charAt(0).toUpperCase() + id.slice(1);

/** The model and thinking in OpenClaw's status text, the only place that has both. Nothing if it reads differently one day. */
export function statusModel(text: unknown): ModelInfo[] {
  if (typeof text !== "string") return [];
  const id = /^\W*Model: (\S+)/m.exec(text)?.[1];
  const thinks = /^\W*Modes:.*?\bthink ([a-z]{1,16})\b/m.exec(text)?.[1];
  // "openrouter/x-ai/grok-4.7": who serves it is in the id, the name is the end.
  return model(id, id?.split("/").at(-1), undefined, undefined, true).map((m) => ({ ...m, ...(thinks ? { thinks: thinks === "off" ? "none" : thinks } : {}) }));
}

/** Agents in the gateway's model list, without its aliases for the default one. */
function agentIds(list: unknown): string[] {
  const data = (list as { data?: { id?: unknown }[] } | undefined)?.data;
  if (!Array.isArray(data)) return [];
  return data.flatMap(({ id }) => (typeof id === "string" && id.startsWith("openclaw/") && id !== "openclaw/default" ? [id.slice("openclaw/".length)] : []));
}
