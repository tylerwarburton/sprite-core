import type { StatusBody } from "@opencoms/relay";
import type { Adapter, AgentTurn } from "./types.js";
import { microsoftAccount, microsoftReady, microsoftToken } from "../accounts/microsoft365-auth.js";

const API = "https://graph.microsoft.com/beta/copilot/conversations";

export interface Microsoft365Options {
  fetchImpl?: typeof fetch;
  token?: () => Promise<string>;
  linked?: () => boolean;
  timeoutMs?: number;
  timeZone?: string;
}

/**
 * Microsoft 365 Copilot on the person's work or school account, through Microsoft's Copilot Chat API (Graph, beta).
 * It answers with words only and does nothing on this computer.
 * Written from Microsoft's documentation, not yet tried with a real account.
 */
export class Microsoft365Adapter implements Adapter {
  id = "microsoft365";
  kind = "microsoft365";
  name = "Microsoft 365 Copilot";
  characterId = "agent";
  vendor = "microsoft365";
  auth = "subscription" as const;
  /** Microsoft's conversation for each of ours */
  sessions = new Map<string, string>();
  constructor(private o: Microsoft365Options = {}) {}

  async available() {
    return (this.o.linked ?? (() => microsoftReady() && !!microsoftAccount()))();
  }

  async send(turn: AgentTurn, onStatus: (s: StatusBody) => void): Promise<string> {
    onStatus({ state: "thinking" });
    const token = await (this.o.token ?? (() => microsoftToken(this.o.fetchImpl)))();
    const limit = AbortSignal.timeout(this.o.timeoutMs ?? 300_000);
    const signal = turn.signal ? AbortSignal.any([turn.signal, limit]) : limit;
    const post = (path: string, body: object) =>
      (this.o.fetchImpl ?? fetch)(`${API}${path}`, { method: "POST", signal, headers: { authorization: `Bearer ${token}`, "content-type": "application/json" }, body: JSON.stringify(body) });
    const ask = async (conversation: string, fresh: boolean) =>
      post(`/${encodeURIComponent(conversation)}/chat`, {
        message: { text: turn.text },
        locationHint: { timeZone: this.o.timeZone ?? Intl.DateTimeFormat().resolvedOptions().timeZone ?? "UTC" },
        // There is no system prompt. A new conversation also hasn't heard what was said before.
        additionalContext: [turn.system, ...(fresh ? turn.history.map((m) => `Earlier in this chat, ${m.role === "user" ? "the user" : "you"} said: ${m.content}`) : [])].filter(Boolean).map((text) => ({ text })),
      });

    let known = this.sessions.get(turn.thread);
    let res = known ? await ask(known, false) : undefined;
    if (!res || res.status === 404) {
      const made = await post("", {});
      if (!made.ok) throw await refusal(made);
      known = ((await made.json()) as { id?: string }).id;
      if (!known) throw new Error("Microsoft 365 Copilot didn't start a conversation.");
      this.sessions.set(turn.thread, known);
      res = await ask(known, true);
    }
    if (!res.ok) throw await refusal(res);
    const j = (await res.json()) as { state?: string; messages?: { text?: string }[] };
    if (j.state === "disengagedForRai") {
      this.sessions.delete(turn.thread); // Microsoft ended it, so the next message needs a new one
      throw new Error("Microsoft 365 Copilot ended this conversation. Ask in another way.");
    }
    // The question comes back first, then the answer.
    const reply = (j.messages?.length ?? 0) > 1 ? plain(j.messages!.at(-1)!.text ?? "") : "";
    if (!reply) throw new Error("Microsoft 365 Copilot returned an empty reply");
    return reply;
  }
}

/** Without Microsoft's own marks: <Person>Ada</Person>[^1^] becomes Ada. */
export const plain = (text: string) => text.replace(/<\/?[A-Z][A-Za-z]*>/g, "").replace(/\[\^\d+\^\]/g, "").trim();

async function refusal(res: Response): Promise<Error> {
  const body = await res.text().catch(() => "");
  if (res.status === 401) return new Error("Microsoft didn't accept the sign-in. Link Microsoft 365 Copilot again in the phone app.");
  if (res.status === 403) return new Error("Microsoft doesn't let this account use Copilot here. It needs a Microsoft 365 Copilot license, and an admin's OK for OpenComs.");
  if (res.status === 429) return new Error("Microsoft 365 Copilot is getting too many messages (429). Wait a minute.");
  let why = "";
  try {
    why = (JSON.parse(body) as { error?: { message?: string } }).error?.message ?? "";
  } catch {
    // not JSON
  }
  return new Error(`Microsoft 365 Copilot returned ${res.status}${why ? `: ${why.slice(0, 200)}` : ""}`);
}
