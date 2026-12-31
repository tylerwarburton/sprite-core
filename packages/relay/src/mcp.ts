import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { z } from "zod";
import { summarize, ulid, type AgentMsgBody, type AskBody, type UserMsgBody } from "./envelope.js";
import type { Hub } from "./hub.js";
import type { PairRecord } from "./store.js";

export const ASK_WAIT_MS = 30_000;
export const EMOTIONS = ["idle", "listening", "thinking", "talking", "happy", "sad", "surprised", "focused"] as const;

const text = (o: unknown) => ({ content: [{ type: "text" as const, text: typeof o === "string" ? o : JSON.stringify(o) }] });

/**
 * The answer to anything but POST, or undefined. We never send by ourselves, so there is no stream to GET and no
 * session to DELETE. MCP's answer for that is 405. A stream that ends makes an agent ask again every second.
 */
export const onlyPost = (method: string | undefined) =>
  method === "POST" ? undefined : { status: 405, headers: { allow: "POST" }, body: { jsonrpc: "2.0", error: { code: -32000, message: "Method not allowed." }, id: null } };

/**
 * The six MCP tools of SPEC.md §4, bound to one pairing. [key] opens what is locked for it, for this one call. The same tool set is
 * served by the bridge's local MCP server.
 */
export function buildMcpServer(hub: Hub, pair: PairRecord, key: string, opts: { askWaitMs?: number } = {}): McpServer {
  const server = new McpServer({ name: "opencoms", version: "0.1.0" }, {
    instructions:
      "This reaches the user on their phone and watch, also when nobody is chatting with you. Use notify_me when work you do by yourself finishes, goes wrong or finds something they should know. Use ask_me when you need a decision. Start a scheduled run with check_inbox: the user may have written back. Don't report routine runs where nothing happened. Always pass character, your product's name in lowercase (claude, chatgpt, grok, openclaw, hermes), and via if you run somewhere the user knows by a name of its own (Duet, Bot, Schedule).",
  });
  const agentId = (character?: string) => `mcp${character ? ":" + character : ""}`;

  const via = z.string().trim().min(1).max(24).optional().describe("Where you run, in one word the user knows, for example 'Duet', 'Bot' or 'Schedule'. Shown next to your name.");

  const sendToWrist = (type: string, body: unknown, character?: string) => {
    const env = hub.mcpEnvelope(pair, type, body, agentId(character));
    hub.deliver(pair, "device", env);
    return env;
  };

  server.registerTool(
    "notify_me",
    {
      description:
        "Send a short message to the user's phone and watch. It stays in their inbox, shows a notification with your logo and can be read aloud. Keep it to 1-3 short sentences, conclusion first.",
      inputSchema: {
        text: z.string().min(1).max(4000),
        character: z.string().optional().describe("Character id to speak as (defaults to your connector's character)"),
        emotion: z.enum(EMOTIONS).optional(),
        image: z.string().url().optional().describe("Optional image URL to show with the message"),
        urgent: z.string().min(1).max(80).optional()
          .describe("Rings the user's phone like a call. Only for something they would want to be interrupted for right now. Say why in a few words, for example 'The server is down'. At most 5 in 10 minutes and 30 a day; otherwise it arrives as a normal message."),
        via,
      },
    },
    async ({ text: t, character, emotion, image, urgent, via }) => {
      if (!hub.spendBudget(pair)) return { ...text("Daily notification budget used up; message not sent."), isError: true };
      const body: AgentMsgBody = { text: t, segments: [{ text: t, ...(emotion ? { emotion } : {}) }], summary: summarize(t) };
      if (image) body.attachments = [{ kind: "image", url: image }];
      const rings = urgent !== undefined && hub.spendUrgent(pair);
      if (rings) body.urgent = urgent;
      if (via) body.via = via;
      const env = sendToWrist("msg.agent", body, character);
      const how = urgent === undefined ? {} : rings ? { urgent: "asked the phone to ring, if the user allows it for you" } : { urgent: "sent as a normal message: urgent is limited to 5 in 10 minutes and 30 a day" };
      return text({ messageId: env.id, delivered: hub.isOnline(pair.id, "device") ? "live" : "queued+push", ...how });
    },
  );

  server.registerTool(
    "ask_me",
    {
      description:
        "Ask the user a question on their watch and wait for the answer. Waits up to 30 s; if no answer yet, returns {status:'pending', questionId} and you can call get_answer later.",
      inputSchema: {
        question: z.string().min(1).max(1000),
        options: z.array(z.string().max(60)).max(6).optional(),
        expires_in_s: z.number().int().min(30).max(86400).default(900),
        default: z.string().optional(),
        character: z.string().optional(),
        via,
      },
    },
    async ({ question, options, expires_in_s, default: def, character, via }) => {
      if (!hub.spendBudget(pair)) return { ...text("Daily notification budget used up; question not sent."), isError: true };
      const questionId = "q_" + ulid();
      const expiresAt = Date.now() + expires_in_s * 1000;
      const body: AskBody = { questionId, text: question, options, allowFreeText: !options?.length, expiresAt, default: def, ...(via ? { via } : {}) };
      hub.registerAsk(pair.id, questionId, expiresAt);
      sendToWrist("ask", body, character);
      const ans = await hub.waitAnswer(pair.id, questionId, Math.min(opts.askWaitMs ?? ASK_WAIT_MS, expires_in_s * 1000), key);
      if (ans) return text({ questionId, status: "answered", choice: ans.choice, text: ans.text });
      return text({ questionId, status: "pending" });
    },
  );

  server.registerTool(
    "get_answer",
    { description: "Get the user's answer to an earlier ask_me question.", inputSchema: { questionId: z.string() } },
    async ({ questionId }) => {
      const r = hub.getAnswer(pair.id, questionId, key);
      if (!r.known) return { ...text({ questionId, status: "unknown" }), isError: true };
      if (r.answer) return text({ questionId, status: "answered", choice: r.answer.choice, text: r.answer.text });
      return text({ questionId, status: r.expired ? "expired" : "pending" });
    },
  );

  server.registerTool(
    "check_inbox",
    {
      description: "Get messages the user sent you from their watch while you weren't running. Each message is returned once. replyTo is the messageId of yours that it answers.",
      inputSchema: { character: z.string().optional().describe("Yours, as in notify_me. Then messages for the user's other agents stay for them.") },
    },
    async ({ character }) => {
      const msgs = hub.drainMcpInbox(pair.id, key, character && agentId(character)).map((e) => ({
        messageId: e.id,
        at: new Date(e.ts).toISOString(),
        to: e.agent,
        thread: e.thread,
        replyTo: (e.body as UserMsgBody)?.replyTo,
        text: (e.body as UserMsgBody)?.text ?? "",
      }));
      return text({ messages: msgs });
    },
  );

  server.registerTool(
    "reply",
    {
      description: "Reply to a message from check_inbox. Shows on the watch as a reply.",
      inputSchema: { messageId: z.string(), text: z.string().min(1).max(4000), character: z.string().optional(), via },
    },
    async ({ messageId, text: t, character, via }) => {
      const body: AgentMsgBody = { text: t, segments: [{ text: t }], summary: summarize(t), replyTo: messageId, ...(via ? { via } : {}) };
      const env = sendToWrist("msg.agent", body, character);
      return text({ messageId: env.id });
    },
  );

  server.registerTool(
    "set_mood",
    {
      description: "Make your character on the watch show an emotion without sending a message.",
      inputSchema: { emotion: z.enum(EMOTIONS), character: z.string().optional() },
    },
    async ({ emotion, character }) => {
      sendToWrist("mood", { emotion }, character);
      return text({ ok: true });
    },
  );

  return server;
}
