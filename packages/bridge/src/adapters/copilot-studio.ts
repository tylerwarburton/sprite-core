import type { StatusBody } from "@opencoms/relay";
import type { Adapter, AgentTurn } from "./types.js";
import { copilotStudio, studioAddress } from "../accounts/microsoft-auth.js";
import { loadConfig } from "../config.js";

export interface CopilotStudioOptions {
  fetchImpl?: typeof fetch;
  token?: () => Promise<string>;
  linked?: () => boolean;
  url?: string;
  timeoutMs?: number;
}

/** The parts we read of what Copilot Studio sends (a Bot Framework activity). */
interface Activity {
  type?: string;
  text?: string;
  from?: { role?: string };
  conversation?: { id?: string };
  attachments?: { contentType?: string }[];
  suggestedActions?: { actions?: { title?: string }[] };
}

/**
 * One agent built in Microsoft Copilot Studio, asked as the signed-in person. The requests are those of Microsoft's
 * own client (npm @microsoft/agents-copilotstudio-client 1.10.2, MIT).
 * Its maker wrote its instructions, so it doesn't get ours, and it does nothing on this computer.
 * Not yet tried with a real account.
 */
export class CopilotStudioAdapter implements Adapter {
  id = "copilot-studio";
  kind = "copilot-studio";
  name = "Copilot Studio";
  characterId = "agent";
  vendor = "copilot-studio";
  auth = "subscription" as const;
  readonly ownNote = true;
  /** Microsoft's conversation for each of ours */
  sessions = new Map<string, string>();
  constructor(private o: CopilotStudioOptions = {}) {}

  async available() {
    return (this.o.linked ?? (() => copilotStudio.ready() && !!copilotStudio.account()))();
  }

  async send(turn: AgentTurn, onStatus: (s: StatusBody) => void): Promise<string> {
    onStatus({ state: "thinking" });
    const at = studioAddress(this.o.url ?? loadConfig().agents?.copilotStudio?.url);
    if (!at) throw new Error("No Copilot Studio agent is set up on this computer.");
    const token = await (this.o.token ?? (() => copilotStudio.token(this.o.fetchImpl)))();
    const limit = AbortSignal.timeout(this.o.timeoutMs ?? 300_000);
    const signal = turn.signal ? AbortSignal.any([turn.signal, limit]) : limit;
    const post = (conversation: string | undefined, body: object) => {
      const url = new URL(at);
      if (conversation) url.pathname += `/${encodeURIComponent(conversation)}`;
      return (this.o.fetchImpl ?? fetch)(url.href, {
        method: "POST", signal, redirect: "error",
        headers: { authorization: `Bearer ${token}`, "content-type": "application/json", accept: "text/event-stream" },
        body: JSON.stringify(body),
      });
    };
    const ask = (conversation: string) => post(conversation, { activity: { type: "message", text: turn.text, conversation: { id: conversation } } });

    let known = this.sessions.get(turn.thread);
    let res = known ? await ask(known) : undefined;
    // Only when Microsoft doesn't know the conversation: anything else may have reached the agent, and it can act.
    if (!res || res.status === 404) {
      await res?.body?.cancel();
      const made = await post(undefined, { emitStartConversationEvent: false });
      if (!made.ok) throw await refusal(made);
      const hello = await activities(made);
      known = made.headers.get("x-ms-conversationid") || hello.map((a) => a.conversation?.id).find(Boolean);
      if (!known) throw new Error("Copilot Studio didn't start a conversation.");
      this.sessions.set(turn.thread, known);
      res = await ask(known);
    }
    if (!res.ok) throw await refusal(res);
    return answer(await activities(res));
  }
}

/** Everything the agent sent until it said it's done. */
async function activities(res: Response): Promise<Activity[]> {
  const found: Activity[] = [];
  if (!res.body) return found;
  const decoder = new TextDecoder();
  let rest = "";
  for await (const chunk of res.body) {
    rest += decoder.decode(chunk, { stream: true });
    const blocks = rest.split(/\r?\n\r?\n/);
    rest = blocks.pop()!;
    for (const block of blocks) {
      const lines = block.split(/\r?\n/);
      const field = (name: string) => lines.filter((l) => l.startsWith(`${name}:`)).map((l) => l.slice(name.length + 1).replace(/^ /, "")).join("\n");
      const event = field("event");
      if (event === "end") return found; // leaving the loop closes the connection
      if (event !== "activity") continue;
      try {
        found.push(JSON.parse(field("data")) as Activity);
      } catch {
        // not one we can read
      }
    }
  }
  return found;
}

/** What to show: the agent may answer in several messages, and offer choices to tap. */
function answer(all: Activity[]): string {
  const said = all.filter((a) => a.type === "message" && a.from?.role !== "user");
  const text = said
    .map((a) => [a.text?.trim(), ...(a.suggestedActions?.actions ?? []).flatMap((x) => (x.title ? [`- ${x.title}`] : []))].filter(Boolean).join("\n"))
    .filter(Boolean)
    .join("\n\n");
  // Copilot Studio reports its own failures as a message.
  const code = /\bError code: (\w+)/i.exec(text)?.[1];
  if (code && /\bConversation ID: /i.test(text)) throw new Error(`The Copilot Studio agent failed (${code}). Its maker can see why in Copilot Studio.`);
  const cards = said.flatMap((a) => a.attachments ?? []).map((a) => a.contentType ?? "");
  if (cards.some((c) => /card\.(oauth|signin)$/.test(c))) throw new Error("This agent wants you to sign in to another service, which OpenComs can't show. Ask its maker to turn that off or sign you in another way.");
  if (text) return text;
  throw new Error(cards.length ? "The Copilot Studio agent answered with a card OpenComs can't show." : "The Copilot Studio agent returned an empty reply");
}

async function refusal(res: Response): Promise<Error> {
  await res.body?.cancel().catch(() => {});
  if (res.status === 401) return new Error("Microsoft didn't accept the sign-in. Link Copilot Studio again in the phone app.");
  if (res.status === 403) return new Error("Microsoft doesn't let this account use that agent. Its maker has to share it with you, and the app registration needs the CopilotStudio.Copilots.Invoke permission.");
  if (res.status === 404) return new Error("Copilot Studio can't find that agent. Check that it is published and that its connection string is right.");
  if (res.status === 402) return new Error("The organization has no Copilot Credits left for this agent.");
  if (res.status === 429) return new Error("The Copilot Studio agent is getting too many messages (429). Wait a minute.");
  return new Error(`Copilot Studio returned ${res.status}`);
}
