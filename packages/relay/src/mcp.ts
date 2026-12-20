import type { IncomingMessage, ServerResponse } from "node:http";
import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { StreamableHTTPServerTransport } from "@modelcontextprotocol/sdk/server/streamableHttp.js";
import { z } from "zod";
import { summarize, ulid, type AgentMsgBody, type AskBody, type UserMsgBody } from "./envelope.js";
import type { Hub } from "./hub.js";
import type { PairRecord } from "./store.js";

export const ASK_WAIT_MS = 30_000;
export const EMOTIONS = ["idle", "listening", "thinking", "talking", "happy", "sad", "surprised", "focused"] as const;

const text = (o: unknown) => ({ content: [{ type: "text" as const, text: typeof o === "string" ? o : JSON.stringify(o) }] });

/**
 * The six MCP tools of SPEC.md §4, bound to one pairing. The same tool set is
 * served by the bridge's local MCP server.
 */
export function buildMcpServer(hub: Hub, pair: PairRecord, opts: { askWaitMs?: number } = {}): McpServer {
  const server = new McpServer({ name: "opencoms", version: "0.1.0" });
  const agentId = (character?: string) => `mcp${character ? ":" + character : ""}`;

  const sendToWrist = (type: string, body: unknown, character?: string) => {
    const env = hub.mcpEnvelope(pair, type, body, agentId(character));
    hub.deliver(pair, "device", env);
    return env;
  };

  server.registerTool(
    "notify_me",
    {
      description:
        "Send a short message to the user's watch. Shows a notification with your character's face and reads it aloud. Keep it to 1-3 short sentences, conclusion first.",
      inputSchema: {
        text: z.string().min(1).max(4000),
        character: z.string().optional().describe("Character id to speak as (defaults to your connector's character)"),
        emotion: z.enum(EMOTIONS).optional(),
        image: z.string().url().optional().describe("Optional image URL to show with the message"),
      },
    },
    async ({ text: t, character, emotion, image }) => {
      if (!hub.spendBudget(pair)) return { ...text("Daily notification budget used up; message not sent."), isError: true };
      const body: AgentMsgBody = { text: t, segments: [{ text: t, ...(emotion ? { emotion } : {}) }], summary: summarize(t) };
      if (image) body.attachments = [{ kind: "image", url: image }];
      const env = sendToWrist("msg.agent", body, character);
      return text({ messageId: env.id, delivered: hub.isOnline(pair.id, "device") ? "live" : "queued+push" });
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
      },
    },
    async ({ question, options, expires_in_s, default: def, character }) => {
      if (!hub.spendBudget(pair)) return { ...text("Daily notification budget used up; question not sent."), isError: true };
      const questionId = "q_" + ulid();
      const expiresAt = Date.now() + expires_in_s * 1000;
      const body: AskBody = { questionId, text: question, options, allowFreeText: !options?.length, expiresAt, default: def };
      hub.registerAsk(pair.id, questionId, expiresAt);
      sendToWrist("ask", body, character);
      const ans = await hub.waitAnswer(pair.id, questionId, Math.min(opts.askWaitMs ?? ASK_WAIT_MS, expires_in_s * 1000));
      if (ans) return text({ questionId, status: "answered", choice: ans.choice, text: ans.text });
      return text({ questionId, status: "pending" });
    },
  );

  server.registerTool(
    "get_answer",
    { description: "Get the user's answer to an earlier ask_me question.", inputSchema: { questionId: z.string() } },
    async ({ questionId }) => {
      const r = hub.getAnswer(pair.id, questionId);
      if (!r.known) return { ...text({ questionId, status: "unknown" }), isError: true };
      if (r.answer) return text({ questionId, status: "answered", choice: r.answer.choice, text: r.answer.text });
      return text({ questionId, status: r.expired ? "expired" : "pending" });
    },
  );

  server.registerTool(
    "check_inbox",
    {
      description: "Get messages the user sent you from their watch while you weren't running. Each message is returned once.",
      inputSchema: {},
    },
    async () => {
      const msgs = hub.drainMcpInbox(pair.id).map((e) => ({
        messageId: e.id,
        at: new Date(e.ts).toISOString(),
        to: e.agent,
        thread: e.thread,
        text: (e.body as UserMsgBody)?.text ?? "",
      }));
      return text({ messages: msgs });
    },
  );

  server.registerTool(
    "reply",
    {
      description: "Reply to a message from check_inbox. Shows on the watch as a reply.",
      inputSchema: { messageId: z.string(), text: z.string().min(1).max(4000), character: z.string().optional() },
    },
    async ({ messageId, text: t, character }) => {
      const body: AgentMsgBody = { text: t, segments: [{ text: t }], summary: summarize(t), replyTo: messageId };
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

/** Handle one Streamable HTTP MCP request (stateless mode: a fresh server per request). */
export async function handleMcpRequest(hub: Hub, pair: PairRecord, req: IncomingMessage, res: ServerResponse, body: unknown, opts?: { askWaitMs?: number }) {
  const server = buildMcpServer(hub, pair, opts);
  const transport = new StreamableHTTPServerTransport({ sessionIdGenerator: undefined, enableJsonResponse: true });
  res.on("close", () => {
    void transport.close();
    void server.close();
  });
  await server.connect(transport);
  await transport.handleRequest(req, res, body);
}
