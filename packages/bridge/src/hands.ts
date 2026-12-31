import { randomBytes } from "node:crypto";
import { createServer, type Server } from "node:http";
import type { AddressInfo } from "node:net";
import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { StreamableHTTPServerTransport } from "@modelcontextprotocol/sdk/server/streamableHttp.js";
import { z } from "zod";

/** One thing to do on the phone or watch (SPEC.md §3, "Doing things on the device"). */
export type DeviceAction = { action: string } & Record<string, unknown>;
export interface DeviceLook { device: "watch" | "phone"; screen?: string; battery?: number; charging?: boolean; volume?: number; alarm?: number; zone?: string }
/** silent: the device didn't answer. nobody: no message of the person is being answered */
export interface DeviceAnswer { state: "done" | "waiting" | "off" | "cant" | "late" | "silent" | "nobody"; look?: DeviceLook }

/** Where an agent finds its tools for the device, and the key that says which agent it is. */
export interface HandsAddress { url: string; key: string }
/** What an agent's own program calls the server. Not "opencoms": the person may have that one connected (reach.ts). */
export const HANDS = "phone_and_watch";
/** The key goes to an agent's program in this variable, because other programs can read its arguments. */
export const HANDS_KEY = "OPENCOMS_DEVICE_KEY";

/** The one thing that happens on this computer, so it never goes to a device. */
export const NEW_CHAT = "new_chat";

export const PAGES = ["settings", "wifi", "bluetooth", "sound", "display", "battery", "notifications", "location", "apps", "storage", "date", "accessibility"] as const;

const label = z.string().trim().min(1).max(80).optional().describe("A short name");
const when = z.string().regex(/^\d{4}-(0[1-9]|1[0-2])-(0[1-9]|[12]\d|3[01])(T([01]\d|2[0-3]):[0-5]\d)?$/);

/** Few words on purpose: an agent gets them with every message. */
const TOOLS = {
  start_timer: { action: "timer", description: "Start a timer on the user's phone or watch.", input: { seconds: z.number().int().min(1).max(86_400), label } },
  set_alarm: { action: "alarm", description: "Set an alarm for the next time it is this late.", input: { time: z.string().regex(/^([01]\d|2[0-3]):[0-5]\d$/).describe("24 hours, like 07:30"), label } },
  navigate: { action: "navigate", description: "Open directions on the user's phone.", input: { to: z.string().trim().min(1).max(200).describe("A place or address") } },
  open_page: { action: "open", description: "Open a settings page on the user's phone.", input: { page: z.enum(PAGES) } },
  add_connection: {
    action: "open", fixed: { page: "connect" },
    description: "Open the page where the user adds an MCP server (a connector) for you, filled in. They check it, type the key and press Add. Never ask for the key. Without a url the page is empty: don't guess one.",
    input: { url: z.string().regex(/^https?:\/\/[^\s]{1,1990}$/).optional(), name: z.string().regex(/^[A-Za-z0-9]{1,32}$/).optional().describe("Letters and digits"), header: z.string().regex(/^[A-Za-z0-9-]{1,64}$/).optional().describe("Only if the key goes in a header of its own, like X-API-Key") },
  },
  add_event: { action: "event", description: "Fill in a calendar entry on the user's phone. They save it.", input: { title: z.string().trim().min(1).max(200), start: when.describe("Local time, 2027-01-05T19:00, or 2027-01-05 for a whole day"), end: when.optional(), place: z.string().trim().min(1).max(200).optional(), notes: z.string().trim().min(1).max(2000).optional() } },
  write_text: { action: "text", description: "Fill in a text message on the user's phone. They send it.", input: { text: z.string().trim().min(1).max(2000), to: z.string().regex(/^\+?[0-9][0-9 ().-]{1,30}$/).optional().describe("A phone number you know. Without it they pick who gets it") } },
  play_music: { action: "music", description: "Play, pause or skip music on the user's phone.", input: { press: z.enum(["play", "pause", "next", "previous"]), find: z.string().trim().min(1).max(200).optional().describe("Only with play: a song, artist or kind of music") } },
  set_volume: { action: "volume", description: "Set how loud music and your voice are on the user's phone.", input: { percent: z.number().int().min(0).max(100) } },
  do_not_disturb: { action: "quiet", description: "Switch Do Not Disturb on the user's phone on or off.", input: { on: z.boolean() } },
  start_new_chat: { action: NEW_CHAT, description: "Forget this conversation and start a new chat, only when the user asks for it. It starts after your reply.", input: {} },
  look_at_device: { action: "look", description: "See the user's battery, volume, next alarm, time zone and which OpenComs page is open.", input: {} },
} as const;

const SAYS: Record<DeviceAnswer["state"], string> = {
  done: "Done.",
  waiting: "It is ready on their screen, and they press the last button themselves. Tell them that, and don't say it is done.",
  off: "The user hasn't allowed this. Tell them it is a switch on your page in the OpenComs app.",
  cant: "This device can't do that. Nothing happened.",
  late: "It reached the device too late, so nothing happened.",
  silent: "The device didn't answer, so it may not have happened. Say so.",
  nobody: "You can only do this while you answer a message from the user. Nothing happened.",
};

function said(a: DeviceAnswer): string {
  if (a.state !== "done" || !a.look) return SAYS[a.state];
  const { alarm, zone, ...rest } = a.look;
  // A model reads a clock better than a number of milliseconds.
  const at = alarm === undefined ? {} : { nextAlarm: clock(alarm, zone) };
  return JSON.stringify({ ...rest, ...at, ...(zone ? { zone } : {}) });
}

function clock(ms: number, zone?: string) {
  try {
    return new Date(ms).toLocaleString("en-US", { timeZone: zone, dateStyle: "medium", timeStyle: "short" });
  } catch {
    return new Date(ms).toISOString();
  }
}

/**
 * The tools with which an agent uses the phone or watch, for the agent's own
 * program: an MCP server that only this computer can reach. Each agent has a
 * key of its own, so a call always counts for the agent that made it.
 */
export class Hands {
  private server?: Server;
  private url?: string;
  private keys = new Map<string, string>();

  constructor(private act: (agent: string, a: DeviceAction) => Promise<DeviceAnswer>) {}

  start(): Promise<void> {
    if (this.server) return Promise.resolve();
    const s = createServer((req, res) => {
      const agent = this.agentOf(req.headers.authorization);
      // A page in the person's browser can reach this address too, and always says where it comes from.
      if (!agent || req.headers.origin !== undefined) return void res.writeHead(401).end();
      const mcp = this.tools(agent);
      const transport = new StreamableHTTPServerTransport({ sessionIdGenerator: undefined, enableJsonResponse: true });
      res.on("close", () => {
        void transport.close();
        void mcp.close();
      });
      mcp.connect(transport).then(() => transport.handleRequest(req, res)).catch(() => res.headersSent || res.writeHead(500).end());
    });
    this.server = s;
    return new Promise((resolve, reject) => {
      s.once("error", (e) => {
        this.server = undefined;
        reject(e);
      });
      s.listen(0, "127.0.0.1", () => {
        s.unref();
        this.url = `http://127.0.0.1:${(s.address() as AddressInfo).port}/mcp`;
        resolve();
      });
    });
  }

  stop() {
    this.server?.close();
    this.server?.closeAllConnections();
    this.server = undefined;
    this.url = undefined;
  }

  /** Undefined while it isn't running. */
  for(agent: string): HandsAddress | undefined {
    if (!this.url) return;
    if (!this.keys.has(agent)) this.keys.set(agent, randomBytes(24).toString("base64url"));
    return { url: this.url, key: this.keys.get(agent)! };
  }

  private agentOf(auth = "") {
    return [...this.keys].find(([, key]) => auth === `Bearer ${key}`)?.[0];
  }

  private tools(agent: string) {
    const mcp = new McpServer({ name: HANDS, version: "1" });
    for (const [name, t] of Object.entries(TOOLS)) {
      const annotations = { readOnlyHint: t.action === "look", destructiveHint: false, openWorldHint: false };
      mcp.registerTool(name, { description: t.description, inputSchema: t.input as z.ZodRawShape, annotations }, async (input: Record<string, unknown>) => {
        const { url, ...rest } = input;
        // The name and header are nothing without an address.
        const fields = "fixed" in t ? { ...t.fixed, ...(url ? { url, ...rest } : {}) } : input;
        // The other keys go to whatever is playing.
        if (t.action === "music" && input.press !== "play") delete input.find;
        const a = await this.act(agent, { ...fields, action: t.action });
        // An app from before the page could be filled in says it's done, because all it did was open it.
        const text = a.state === "done" && "fixed" in t && url ? "The page is open, but empty. Tell them the name and address to type." : said(a);
        return { content: [{ type: "text" as const, text }], ...(a.state === "done" || a.state === "waiting" ? {} : { isError: true }) };
      });
    }
    return mcp;
  }
}

const num = (v: unknown, max: number) => (typeof v === "number" && v >= 0 && v <= max ? Math.round(v) : undefined);
const str = (v: unknown, max: number) => (typeof v === "string" && v ? v.slice(0, max) : undefined);

/** What a device answered, with nothing in it that OpenComs doesn't know. */
export function readAnswer(body: unknown): DeviceAnswer {
  const b = (body ?? {}) as { state?: unknown; look?: Record<string, unknown> };
  const state = (["done", "waiting", "off", "cant", "late"] as const).find((s) => s === b.state) ?? "cant";
  const l = b.look;
  if (!l || typeof l !== "object") return { state };
  const look = {
    device: l.device === "watch" ? "watch" : "phone", screen: str(l.screen, 80), battery: num(l.battery, 100),
    charging: typeof l.charging === "boolean" ? l.charging : undefined, volume: num(l.volume, 100), alarm: num(l.alarm, 8.64e15), zone: str(l.zone, 64),
  };
  return { state, look: JSON.parse(JSON.stringify(look)) as DeviceLook };
}
