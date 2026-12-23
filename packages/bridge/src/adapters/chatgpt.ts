import type { Adapter, AgentTurn } from "./types.js";
import type { ChatFile } from "../files.js";
import { dataUrl, pictures, readable, textWithFiles } from "./content.js";
import { chatGptAccessToken, chatGptLinked, RESOURCE } from "../accounts/chatgpt-auth.js";

export interface ChatGptOptions {
  model?: string;
  fetchImpl?: typeof fetch;
  token?: () => Promise<string>;
  linked?: () => boolean;
  timeoutMs?: number;
}

/**
 * ChatGPT on the person's own Plus/Pro plan ("Sign in with ChatGPT", plan
 * usage). Responses API with store:false + stream:true, history sent each turn
 * (previous_response_id isn't allowed in this mode).
 */
export class ChatGptAdapter implements Adapter {
  id = "chatgpt";
  kind = "openai";
  name = "ChatGPT";
  characterId = "chatgpt";
  vendor = "chatgpt";
  auth = "subscription" as const;
  readonly takes = ["image", "file"];
  private model?: string;
  constructor(private o: ChatGptOptions = {}) {
    this.model = o.model ?? process.env.CHATGPT_MODEL;
  }

  async available() {
    return (this.o.linked ?? chatGptLinked)();
  }

  private f() {
    return this.o.fetchImpl ?? fetch;
  }

  /** Pick a model the account can list: prefer fast "mini" ones for the watch. */
  async pickModel(token: string): Promise<string> {
    if (this.model) return this.model;
    const r = await this.f()(`${RESOURCE}/models`, { headers: { authorization: `Bearer ${token}` } });
    if (!r.ok) throw new Error(`ChatGPT model list failed (${r.status})`);
    const j = (await r.json()) as { data?: { id?: string; slug?: string; visibility?: string }[]; models?: { slug?: string; visibility?: string }[] };
    const all = (j.data ?? j.models ?? []).filter((m) => (m.visibility ?? "list") === "list").map((m) => m.slug ?? (m as { id?: string }).id ?? "").filter(Boolean);
    const pick = all.find((m) => /mini|fast|instant/i.test(m)) ?? all[0];
    if (!pick) throw new Error("No ChatGPT models are available on this plan.");
    this.model = pick;
    return pick;
  }

  async send(turn: AgentTurn, onStatus: (s: { state: "thinking" }) => void): Promise<string> {
    onStatus({ state: "thinking" });
    const token = await (this.o.token ?? (() => chatGptAccessToken(this.o.fetchImpl)))();
    const model = await this.pickModel(token);
    const turns = [...turn.history, { role: "user" as const, content: turn.text, files: turn.files }];
    const seen = pictures(turns);
    const isPdf = (f: ChatFile) => f.mime === "application/pdf" && readable(f);
    const input = turns.map((m) => {
      const parts = (m.files ?? []).flatMap((f): object[] =>
        seen.has(f) ? [{ type: "input_image", image_url: dataUrl(f) }] : isPdf(f) ? [{ type: "input_file", filename: f.name, file_data: dataUrl(f) }] : [],
      );
      const text = textWithFiles(m, (f) => seen.has(f) || isPdf(f));
      return { role: m.role, content: parts.length ? [...parts, { type: "input_text", text }] : text };
    });
    const res = await this.f()(`${RESOURCE}/responses`, {
      method: "POST",
      signal: turn.signal ?? AbortSignal.timeout(this.o.timeoutMs ?? 900_000),
      headers: { authorization: `Bearer ${token}`, "content-type": "application/json", accept: "text/event-stream" },
      body: JSON.stringify({ model, instructions: turn.system, input, store: false, stream: true }),
    });
    if (!res.ok || !res.body) {
      const detail = (await res.text().catch(() => "")).slice(0, 300);
      throw new Error(`ChatGPT returned ${res.status}${detail ? `: ${detail}` : ""}`);
    }
    return readResponseStream(res.body);
  }
}

const LIMIT_MSG: Record<string, string> = {
  subscription_sharing_usage_limit_exceeded: "You've hit your ChatGPT plan's limit for OpenComs. Raise it in ChatGPT Settings > Usage, or wait for it to reset.",
  subscription_sharing_usage_unavailable: "ChatGPT plan usage isn't available right now for this account (needs Plus or Pro).",
};

/** Parse a Responses API SSE stream; success only on response.completed. */
export async function readResponseStream(body: ReadableStream<Uint8Array>): Promise<string> {
  const dec = new TextDecoder();
  let buf = "";
  let text = "";
  let done = false;
  const handle = (data: string) => {
    if (!data || data === "[DONE]") return;
    let ev: any;
    try {
      ev = JSON.parse(data);
    } catch {
      return;
    }
    switch (ev.type) {
      case "response.output_text.delta":
        text += ev.delta ?? "";
        break;
      case "response.completed": {
        done = true;
        if (!text) {
          const out = ev.response?.output ?? [];
          text = out.flatMap((o: any) => o.content ?? []).filter((c: any) => c.type === "output_text").map((c: any) => c.text).join("");
        }
        break;
      }
      case "response.failed":
      case "error": {
        const err = ev.response?.error ?? ev.error ?? ev;
        throw new Error(LIMIT_MSG[err?.code] ?? `ChatGPT failed: ${err?.message ?? err?.code ?? "unknown error"}`);
      }
      case "response.incomplete":
        throw new Error(`ChatGPT stopped early (${ev.response?.incomplete_details?.reason ?? "incomplete"}).`);
    }
  };
  const reader = body.getReader();
  for (;;) {
    const { value, done: end } = await reader.read();
    if (end) break;
    buf += dec.decode(value, { stream: true });
    let i;
    while ((i = buf.indexOf("\n\n")) >= 0) {
      const block = buf.slice(0, i);
      buf = buf.slice(i + 2);
      handle(block.split("\n").filter((l) => l.startsWith("data:")).map((l) => l.slice(5).trimStart()).join("\n"));
    }
  }
  if (buf.trim()) handle(buf.split("\n").filter((l) => l.startsWith("data:")).map((l) => l.slice(5).trimStart()).join("\n"));
  if (!done) throw new Error("ChatGPT's reply was cut off. Try again.");
  if (!text.trim()) throw new Error("ChatGPT returned an empty reply");
  return text;
}
