import { readFileSync } from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";
import JSON5 from "json5";
import { AcpTalker, type AcpAgent } from "./acp.js";
import type { CliOptions } from "./claude-code.js";
import { saysNoPlan } from "../sign-ins.js";
import { type Change, type Changer, changeGemini, changeKimi, changeOpenCode, kimiFile, openCodeFiles, serversIn } from "../connect.js";
import { askGemini, changeable, kimiFiles, openCodeConnections, printed } from "../connections.js";
import { onPath } from "./spawn.js";
import type { Adapter, AgentConnection, AgentMode, AgentTurn } from "./types.js";

/** What differs between the coding agents that OpenComs only talks to through the Agent Client Protocol. */
interface Spec {
  id: string;
  name: string;
  bin: string;
  args: string[];
  modes: AcpAgent["modeOption"];
  mustSetMode?: true;
  env?: () => Record<string, string>;
  stuck?: AcpAgent["stuck"];
  /** what it is connected to */
  connections: (o: Options) => Promise<AgentConnection[]>;
  change: (o: Options) => Changer;
  /** the command that signs it in, on the computer */
  signIn: string;
  /** why it wouldn't ask even when told to, and what the person can do about it */
  wontAsk?: () => string | undefined;
}

type Options = CliOptions & { idleMs?: number };

class AcpAdapter implements Adapter {
  id: string;
  kind: string;
  name: string;
  characterId: string;
  vendor: string;
  auth = "subscription" as const;
  readonly sessions = new Map<string, string>();
  askFirst?: Adapter["askFirst"];
  mode?: Adapter["mode"];
  onModeRefused?: Adapter["onModeRefused"];
  private talker?: AcpTalker;

  constructor(private spec: Spec, private o: Options = {}) {
    this.id = this.kind = this.characterId = this.vendor = spec.id;
    this.name = spec.name;
  }

  offers(): AgentMode[] {
    return (["ask", "auto", "full"] as const).filter((m) => this.spec.modes.values[m] !== undefined);
  }

  available() {
    return onPath(this.o.bin ?? this.spec.bin);
  }

  connections() {
    return this.spec.connections(this.o);
  }

  async changeConnection(c: Change) {
    await this.spec.change(this.o)(c);
    this.talker?.renew();
  }

  close() {
    this.talker?.close();
    this.talker = undefined;
  }

  async send(turn: AgentTurn, onStatus: Parameters<Adapter["send"]>[1]): Promise<string> {
    onStatus({ state: "thinking" });
    const { spec, o } = this;
    const wontAsk = this.mode?.() === "full" ? undefined : spec.wontAsk?.();
    if (wontAsk) throw new Error(wontAsk);
    this.talker ??= new AcpTalker({
      name: spec.name, bin: o.bin ?? spec.bin, args: spec.args, cwd: o.cwd, timeoutMs: o.timeoutMs, idleMs: o.idleMs,
      env: spec.env?.(), modeOption: spec.modes, mustSetMode: spec.mustSetMode, stuck: spec.stuck, retryMs: 0,
    }, this);
    const said = await this.talker.send(turn, turn.system, onStatus);
    if (said !== undefined) return said;
    const why = this.talker.why ?? "no reason given";
    if (!saysNoPlan(why) && /auth(entication)?[ _]required|not (logged|signed) in/i.test(why)) throw new Error(`${spec.name} is not signed in. On the computer, run: ${spec.signIn}`);
    throw new Error(`${spec.name} failed: ${why.slice(0, 300)}`);
  }
}

/** Looking around is free, except for files that usually hold keys. All else goes to the person. */
const OPENCODE_ASKS = {
  "*": "ask",
  read: { "*": "allow", "*.env": "ask", "*.env.*": "ask", "*.env.example": "allow" },
  glob: "allow", grep: "allow", list: "allow", todowrite: "allow", todoread: "allow", skill: "allow",
  // Its helpers have rules of their own, which may be freer.
  task: "deny",
};

/**
 * OpenCode does everything without asking unless its settings say otherwise,
 * and those can be set in several files, for each of its agents. So OpenComs
 * brings two agents of its own, for its own process only, and checks that the
 * right one is in use before each message.
 */
export function openCodeConfig(own = process.env.OPENCODE_CONFIG_CONTENT): string {
  let theirs: Record<string, any> = {};
  try {
    const c = own ? JSON5.parse(own) : {};
    if (c && typeof c === "object") theirs = c;
  } catch {
    // OpenCode couldn't read it either
  }
  const agent = (description: string, permission: object) => ({ description, mode: "primary", permission });
  return JSON.stringify({
    ...theirs,
    default_agent: "opencoms",
    agent: { ...theirs.agent, opencoms: agent("Asks on your phone first", OPENCODE_ASKS), "opencoms-full": agent("Never asks", { "*": "allow" }) },
  });
}

/** OpenCode's log is the only place where it says that its model can't be reached: it keeps trying, at most 30 seconds apart. */
export function openCodeStuck(line: string): string | undefined {
  // The one that thinks of a title fails too, for the same reason.
  if (!line.includes('message="stream error"') || !line.includes("Cannot connect to API") || line.includes("small=true")) return;
  const model = /\bmodelID=(\S+)/.exec(line)?.[1];
  const from = /\bproviderID=(\S+)/.exec(line)?.[1];
  return `OpenCode can't reach its AI model${model ? ` ${model}${from ? ` (${from})` : ""}` : ""}.`.slice(0, 200);
}

/** OpenCode (`opencode acp`), with whichever AI the person set up in it. */
export class OpenCodeAdapter extends AcpAdapter {
  constructor(o: Options = {}) {
    super({
      id: "opencode", name: "OpenCode", bin: "opencode", args: ["acp", "--print-logs", "--log-level", "ERROR"], stuck: openCodeStuck, signIn: "opencode auth login",
      modes: { id: "mode", values: { ask: "opencoms", full: "opencoms-full" } }, mustSetMode: true,
      env: () => ({ OPENCODE_CONFIG_CONTENT: openCodeConfig() }),
      connections: async (x) => {
        const found = openCodeConnections(await printed(x.bin ?? "opencode", ["mcp", "list"], { runner: x.runner, cwd: x.cwd, env: { OPENCODE_CONFIG_CONTENT: openCodeConfig() } }));
        const mine = new Set(openCodeFiles().flatMap((f) => Object.keys(serversIn(f, "mcp"))));
        return changeable(found, (n) => mine.has(n));
      },
      change: () => changeOpenCode(),
    }, o);
  }
}

/** Kimi Code (`kimi acp`), signed in with the person's own Kimi account. Its names for the modes are Default, YOLO and Auto. */
export class KimiCodeAdapter extends AcpAdapter {
  constructor(o: Options = {}) {
    super({
      id: "kimi", name: "Kimi Code", bin: "kimi", args: ["acp"], signIn: "kimi login", connections: async (x) => {
        const mine = serversIn(kimiFile(), "mcpServers");
        return changeable(kimiFiles(x.cwd), (n) => Object.hasOwn(mine, n));
      },
      change: () => changeKimi(),
      modes: { id: "mode", values: { ask: "default", auto: "yolo", full: "auto" } }, mustSetMode: true,
    }, o);
  }
}

/**
 * Gemini through Google's own Antigravity CLI (`agy acp`), signed in with the
 * person's Google account. Google's terms allow running the unmodified tool
 * this way, and forbid taking its sign-in out of it, which OpenComs never does.
 * It can only be told to stop asking when it starts, so there is no Full auto.
 */
export class GeminiAdapter extends AcpAdapter {
  constructor(o: Options & { settings?: string } = {}) {
    super({
      id: "gemini", name: "Gemini", bin: "agy", args: ["acp"], signIn: "agy login", connections: (x) => askGemini({ ...x, settings: o.settings }),
      change: (x) => changeGemini({ bin: x.bin, cwd: x.cwd, runner: x.runner }),
      modes: { id: "mode", values: { ask: "default", auto: "auto" } }, mustSetMode: true,
      wontAsk: () => agyWontAsk(o.settings),
    }, o);
  }
}

/** This one setting of the person's own beats the mode: with it, agy does everything without a question. */
export function agyWontAsk(file = join(homedir(), ".gemini", "antigravity-cli", "settings.json")): string | undefined {
  let s: { toolPermission?: unknown } | undefined;
  try {
    s = JSON5.parse(readFileSync(file, "utf8").replace(/^\uFEFF/, ""));
  } catch {
    return; // none, or agy can't read it either
  }
  if (s?.toolPermission !== "always-proceed") return;
  return "Gemini is set to do everything without asking. On the computer, run agy, type /config and set Tool Permission to request-review.";
}
