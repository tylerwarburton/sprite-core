import { hostname, networkInterfaces } from "node:os";
import { run } from "../adapters/spawn.js";

/** Where an agent that runs by itself really is. `name`: the other machine, if known. */
export interface Place { on: "here" | "elsewhere"; name?: string }

type Ask = (cmd: string, args: string[]) => Promise<string>;
const ask: Ask = async (cmd, args) => (await run(cmd, args, { timeoutMs: 5000 })).stdout;

/** Programs that only pass a port on to another machine. */
const FORWARDS = /^(autossh|ssh|sshd|plink|putty|kitty|cloudflared|kubectl|ngrok|tailscaled?|socat|rinetd|wireproxy|chisel|frpc)(\.exe)?$/i;
/** Windows itself: it may listen for a forwarding set up with netsh. */
const SAYS_NOTHING = /^(svchost(\.exe)?|system)$/i;

const known = new Map<string, { at: number; place: Promise<Place | undefined> }>();

/** Asking the system who listens starts a program, and the phone asks every half minute. */
export function placeOf(url: string): Promise<Place | undefined> {
  const k = known.get(url);
  if (k && Date.now() - k.at < 5 * 60_000) return k.place;
  const place = findPlace(url).catch(() => undefined);
  known.set(url, { at: Date.now(), place });
  return place;
}

/** Undefined when this computer can't tell. */
export async function findPlace(url: string, o: { platform?: NodeJS.Platform; ask?: Ask; mine?: string[] } = {}): Promise<Place | undefined> {
  const u = new URL(url);
  const host = u.hostname.replace(/^\[|\]$/g, "").toLowerCase();
  if (!isMine(host, o.mine)) return { on: "elsewhere", name: friendly(host).slice(0, 80) };
  // A tunnel makes another machine's agent answer on this computer's own address.
  const program = await listener(Number(u.port) || (u.protocol === "https:" ? 443 : 80), o.platform ?? process.platform, o.ask ?? ask);
  if (!program || SAYS_NOTHING.test(program)) return undefined;
  return { on: FORWARDS.test(program) ? "elsewhere" : "here" };
}

export function isMine(host: string, mine = [hostname(), ...Object.values(networkInterfaces()).flatMap((all) => (all ?? []).map((a) => a.address))]): boolean {
  return host === "localhost" || host === "::1" || /^127\./.test(host) || mine.some((m) => m.toLowerCase() === host);
}

/** Tailscale's own names: "box.tail1234.ts.net" is the machine "box". */
const friendly = (host: string) => (host.endsWith(".ts.net") ? host.split(".")[0]! : host);

/** The name of the program that listens on `port` here. Undefined when it belongs to someone else on this computer, or nothing does. */
async function listener(port: number, platform: NodeJS.Platform, ask: Ask): Promise<string | undefined> {
  if (platform === "win32") {
    // The state is in the language of this Windows, but only a listening line has no far end.
    const line = (await ask("netstat", ["-ano", "-p", "TCP"])).split(/\r?\n/).map((l) => l.trim().split(/\s+/)).find((c) => c[1]?.endsWith(`:${port}`) && c[2] === "0.0.0.0:0");
    const pid = line?.at(-1);
    if (!pid || !/^\d+$/.test(pid)) return undefined;
    return /^"([^"]+)"/m.exec(await ask("tasklist", ["/FI", `PID eq ${pid}`, "/FO", "CSV", "/NH"]))?.[1];
  }
  if (platform === "linux") return /users:\(\("([^"]+)"/.exec(await ask("ss", ["-ltnpH", `sport = :${port}`]))?.[1];
  return /^c(.+)$/m.exec(await ask("lsof", ["-nP", `-iTCP:${port}`, "-sTCP:LISTEN", "-Fc"]))?.[1];
}
