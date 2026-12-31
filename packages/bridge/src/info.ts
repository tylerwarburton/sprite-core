import { join } from "node:path";
import { ACCOUNTS, type Account, type AccountStatus } from "./accounts/index.js";
import { awakeHelper } from "./awake.js";
import { testAgent } from "./accounts/link-flow.js";
import { allAdapters, detectAdapters, linkedAdapters } from "./adapters/index.js";
import type { Adapter, AgentMode, Choice } from "./adapters/types.js";
import { configDir, workDir, type BridgeConfig } from "./config.js";
import { scrub } from "./log-file.js";
import { ModelDesk, type AgentModels } from "./models.js";
import { HOSTED_RELAY_URL, FORMER_RELAY_URL, relayReachable } from "./relay-choice.js";
import { SignIns } from "./sign-ins.js";
import { opened } from "./tool-rules.js";

/** One agent the phone can talk to. */
export interface AgentFacts {
  id: string;
  name: string;
  auth?: Adapter["auth"];
  /** the account it uses is one this program links, or else its key comes from the environment or the config */
  account?: string;
  ready: boolean;
  /** what stands in its way, in words */
  problem?: string;
  signIn?: "ok" | "ending" | "ended";
  models?: AgentModels;
  /** what the person chose, also when the vendor doesn't offer it any more */
  chosen?: Choice;
  mode?: AgentMode;
  offers?: AgentMode[];
  cantAsk?: boolean;
  /** for one that can't ask: may it run commands, and which connected tools may it use, in a few words */
  acts?: boolean;
  tools?: string;
  takes: string[];
  sendsFiles: boolean;
  /** only after a real test message */
  test?: { ms: number; problem?: string };
}

export interface InfoFacts {
  version: string;
  /** a newer version that is out */
  newer?: string;
  system: string;
  running: boolean;
  /** undefined: this copy can't do that */
  startsByItself?: boolean;
  /** the person wants it awake while plugged in. Undefined: this computer can't */
  staysAwake?: boolean;
  phone?: { name?: string; secure: boolean; verified: boolean };
  relay?: { kind: "OpenComs relay" | "own relay" | "same Wi-Fi"; reachable: boolean; /** undefined: it couldn't be asked */ knowsUs?: boolean };
  /** other chats on this computer that may message the phone. stale: they have the address of an earlier pairing */
  reach: { agents: string[]; stale: boolean };
  defaultAgent?: string;
  agents: AgentFacts[];
  /** accounts and agents that aren't in use, and why */
  missing: { id: string; name: string; why: string; link: boolean; /** the person linked it, so this is a problem */ wanted: boolean }[];
}

/** An address the person typed in may hold a password. */
const clean = (text: string) => scrub(text.replace(/\/\/[^\s/@]+@/g, "//"));

const relayKind = (url: string) => (url === HOSTED_RELAY_URL || url === FORMER_RELAY_URL ? "OpenComs relay" : url.startsWith("https://") ? "own relay" : "same Wi-Fi");

/** Does the relay still have this pairing? Undefined when it can't say. */
async function relayKnows(p: NonNullable<BridgeConfig["pairing"]>): Promise<boolean | undefined> {
  try {
    const r = await fetch(`${p.relayUrl}/v0/pairs/${p.pair}/mcp-url`, { headers: { authorization: `Bearer ${p.bridgeToken}` }, signal: AbortSignal.timeout(6000) });
    return r.ok ? true : r.status === 401 || r.status === 404 ? false : undefined;
  } catch {
    return undefined;
  }
}

/** Some tools hang when they can't reach their vendor. */
const within = <T>(ms: number, p: Promise<T>): Promise<T | undefined> => {
  let stop = () => {};
  const late = new Promise<undefined>((r) => {
    const timer = setTimeout(r, ms);
    stop = () => clearTimeout(timer);
  });
  return Promise.race([p.catch(() => undefined), late]).finally(() => stop());
};

export interface InfoOptions {
  version: string;
  running: () => Promise<boolean>;
  startsByItself?: () => Promise<boolean>;
  newer?: () => Promise<string | undefined>;
  /** send each agent a short message */
  test?: boolean;
  /** replaced in tests */
  every?: Adapter[];
  accounts?: Account[];
  tryAgent?: (a: Adapter, choice: Choice) => Promise<string | null>;
}

/** Which connected tools are on, in a few words. */
function toolsLine(rules: string[]) {
  const { servers, tools, but } = opened(rules);
  return [...(servers.length ? [`all connected tools of ${servers.join(", ")}${but.length ? ` except ${but.length}` : ""}`] : []), ...(tools.length || !servers.length ? [`${tools.length} ${servers.length ? "single" : "connected"} tools`] : [])].join(" and ");
}

/** Looks, and changes nothing. */
export async function collectInfo(cfg: BridgeConfig, o: InfoOptions): Promise<InfoFacts> {
  const every = o.every ?? allAdapters(cfg.agents, workDir());
  const accounts = o.accounts ?? ACCOUNTS;
  const choices = cfg.accounts ?? {};
  const p = cfg.pairing;
  const [running, startsByItself, newer, reachable, knowsUs, statuses, found, linked] = await Promise.all([
    o.running(),
    o.startsByItself?.(),
    o.newer && within(8000, o.newer()),
    p && relayReachable(p.relayUrl),
    p && relayKnows(p),
    Promise.all(accounts.map(async (a) => [a.id, await a.status().catch((e): AccountStatus => ({ linked: false, detail: (e as Error).message }))] as const)).then((x) => new Map<string, AccountStatus>(x)),
    detectAdapters(every),
    linkedAdapters(every, choices),
  ]);
  const used = linked.filter((a) => a.kind !== "mock");
  const desk = new ModelDesk({ allowed: () => true, saved: { get: (id) => cfg.models?.[id], set: () => {} }, quick: cfg.quick });
  desk.agents = () => used;
  await within(25_000, desk.ready());
  const models = desk.state().agents;
  const signIns = new SignIns(join(configDir(), "sign-ins.json"));
  const answers = new Set(found.filter((f) => f.ok).map((f) => f.adapter.id));
  const accountOf = (a: Adapter) => accounts.find((x) => x.agents.includes(a.id) && (x.planLink || x.local));

  const agents = await Promise.all(
    used.map(async (a): Promise<AgentFacts> => {
      const account = accountOf(a);
      // One of several behind the same connection isn't in the list that was looked at.
      const ready = answers.has(a.id) || !every.includes(a);
      const status = account && statuses.get(account.id);
      let test: AgentFacts["test"];
      if (o.test && ready) {
        const from = Date.now();
        const why = await (o.tryAgent ?? ((x, c) => testAgent(x.id, cfg.agents ?? {}, workDir(), undefined, undefined, c)))(a, desk.choice(a));
        test = { ms: Date.now() - from, ...(why ? { problem: clean(why) } : {}) };
      }
      return {
        id: a.id,
        name: a.name,
        auth: a.auth,
        account: account?.id,
        ready,
        ...(ready && !status?.problem ? {} : { problem: clean(status?.problem ?? "not found") }),
        signIn: account && signIns.of(account.id)?.state,
        models: models.find((m) => m.agent === a.id),
        chosen: cfg.models?.[a.id],
        ...(a.offers ? { mode: cfg.modes?.[a.id] ?? a.ownMode?.() ?? "ask", offers: a.offers() } : {}),
        ...(a.cantAsk ? { cantAsk: true } : {}),
        ...(a.listTools ? { acts: !!cfg.acts?.includes(a.id), tools: toolsLine(cfg.tools?.[a.id] ?? []) } : {}),
        takes: a.takes ?? [],
        sendsFiles: !!a.localFiles,
        test,
      };
    }),
  );

  const missing = accounts
    .filter((x) => (x.planLink || x.local) && !used.some((a) => x.agents.includes(a.id)))
    .map((x) => {
      const s = statuses.get(x.id);
      const off = choices[x.id] === "off";
      return { id: x.id, name: x.name, link: x.ready?.() !== false, wanted: choices[x.id] === "on", why: off ? "turned off here" : whyNot(x, s) };
    });
  for (const a of every) a.close?.();
  return {
    version: o.version,
    newer,
    system: `${{ win32: "Windows", darwin: "Mac", linux: "Linux" }[process.platform as string] ?? process.platform}, Node.js ${process.versions.node}`,
    running,
    startsByItself,
    ...(awakeHelper() ? { staysAwake: !!cfg.awake } : {}),
    ...(p?.deviceName ? { phone: { name: p.deviceName, secure: p.secure, verified: !!p.verified } } : {}),
    ...(p ? { relay: { kind: relayKind(p.relayUrl), reachable: !!reachable, knowsUs } } : {}),
    reach: { agents: cfg.reach?.agents ?? [], stale: !!cfg.reach && cfg.reach.pair !== p?.pair },
    defaultAgent: cfg.defaultAgent,
    agents,
    missing,
  };
}

/** Never `detail` of one that is signed in: that may name the account. */
function whyNot(a: Account, s?: AccountStatus): string {
  if (s?.signedOut) return "not signed in";
  if (s?.signedIn || s?.linked) return "signed in, not linked";
  if (s?.unchecked) return "installed, not linked";
  if (a.local) return s?.installed ? "there, not linked" : "not found";
  return s?.installed === false ? "not installed" : s?.installed ? "installed, not signed in" : "not set up";
}

/** What is plainly wrong, worst first, each with what to do. */
export function findProblems(f: InfoFacts): string[] {
  const out: string[] = [];
  if (!f.phone) out.push("No phone is paired. Run `npx opencoms` and scan the code.");
  else {
    if (!f.running) out.push("OpenComs isn't running, so nothing here can answer the phone. Run `npx opencoms`.");
    if (f.relay?.knowsUs === false) out.push("The relay no longer knows this pairing. Run `npx opencoms --new` and scan the code.");
    if (f.phone.secure && !f.phone.verified) out.push("The phone can chat but can't change settings here. Run `npx opencoms setup` and scan the code once.");
    if (!f.phone.secure) out.push("Messages aren't encrypted. Run `npx opencoms --new` and scan the code.");
  }
  if (f.relay && !f.relay.reachable) out.push("The relay can't be reached from this computer. Check its internet, or a firewall.");
  if (!f.agents.length) out.push("No agent is linked. Link one in the phone app, or with `npx opencoms link <name>`.");
  for (const a of f.agents) {
    if (a.test?.problem) out.push(`${a.name} didn't answer the test: ${a.test.problem}`);
    else if (a.problem) out.push(`${a.name}: ${a.problem}`);
    if (a.signIn === "ended") out.push(`${a.name} is signed out. Sign in again from the phone.`);
    if (a.signIn === "ending") out.push(`${a.name}'s sign-in ends soon. Sign in again from the phone.`);
    const { models, chosen } = a;
    if (chosen?.model && models && !models.models.some((m) => m.id === chosen.model)) out.push(`${a.name}: the chosen model ${chosen.model} isn't offered any more, so ${models.model ?? "the usual one"} answers.`);
    if (a.cantAsk && a.mode !== "full") out.push(`${a.name}: a rule on this computer forbids it to ask, so it refuses what would need your OK.`);
  }
  for (const m of f.missing) if (m.wanted) out.push(`${m.name} was linked, but isn't in use: ${m.why}.`);
  if (f.defaultAgent && !f.agents.some((a) => a.id === f.defaultAgent) && f.defaultAgent !== "echo") out.push(`The default agent ${f.defaultAgent} isn't linked.`);
  if (f.reach.stale) out.push("Your other chats here still have the address of an earlier pairing. Run `npx opencoms reach on`.");
  if (f.newer) out.push(`Version ${f.newer} is out. Update from the phone, or restart OpenComs.`);
  return out;
}

const HOW = { subscription: "your plan", "api-key": "API key saved here", local: "runs by itself" } as const;
const MODES: Record<AgentMode, string> = { ask: "asks first", auto: "auto", full: "full auto" };

function modelLine(a: AgentFacts): string | undefined {
  const m = a.models;
  if (!m) return a.chosen?.model;
  const id = m.model ?? m.models.find((x) => x.isDefault)?.id;
  const name = m.models.find((x) => x.id === id)?.name ?? id ?? "its own setting";
  return [name, m.effort && `thinking ${m.effort}`, `${m.models.length} to choose from`].filter(Boolean).join(", ");
}

/** For the terminal, and to hand to someone who helps: no keys, addresses or account names in it. */
export function showInfo(f: InfoFacts): string {
  const row = (label: string, text: string) => `  ${label.padEnd(14)}${text}`;
  const lines = [`OpenComs ${f.version} on ${f.system}`, ""];
  lines.push(row("Running", f.running ? "yes" : "no"));
  if (f.startsByItself !== undefined) lines.push(row("Starts itself", f.startsByItself ? "yes, when you sign in" : "no"));
  if (f.staysAwake !== undefined) lines.push(row("Stays awake", f.staysAwake ? "yes, while plugged in" : "no, it sleeps as usual"));
  lines.push(row("Phone", f.phone ? [f.phone.name, f.phone.secure ? "encrypted" : "not encrypted", f.phone.verified ? "may change settings here" : "chat only"].join(", ") : "not paired"));
  if (f.relay) lines.push(row("Relay", `${f.relay.kind}, ${f.relay.reachable ? "reachable" : "not reachable"}${f.relay.knowsUs === undefined ? "" : f.relay.knowsUs ? ", knows this pairing" : ", doesn't know this pairing"}`));
  lines.push(row("Other chats", f.reach.agents.length && !f.reach.stale ? `${f.reach.agents.join(", ")} may message you` : "can't message you"));
  lines.push("", "Agents");
  for (const a of f.agents) {
    const state = a.test ? (a.test.problem ? "didn't answer" : `answered in ${(a.test.ms / 1000).toFixed(1)} s`) : a.ready ? "ready" : "not ready";
    lines.push(`${a.test?.problem || a.problem || a.signIn === "ended" ? "✗" : "✓"} ${a.name} (${a.id}): ${state}`);
    lines.push(row("  connected", a.auth ? HOW[a.auth] : "built in"));
    const model = modelLine(a);
    if (model) lines.push(row("  model", model));
    if (a.mode) lines.push(row("  permission", `${MODES[a.mode]}${a.offers!.length > 1 ? ` (can do: ${a.offers!.map((m) => MODES[m]).join(", ")})` : ""}`));
    if (a.acts !== undefined) lines.push(row("  permission", `can't ask first, ${a.acts ? "may" : "may not"} run commands, ${a.tools} allowed`));
    lines.push(row("  understands", ["text", ...a.takes].join(", ") + (a.sendsFiles ? "; can send files back" : "")));
  }
  if (!f.agents.length) lines.push("  none linked");
  if (f.missing.length) {
    lines.push("", "Not in use");
    for (const m of f.missing) lines.push(`· ${m.name}: ${m.why}${m.link ? `  (npx opencoms link ${m.id})` : ""}`);
  }
  const wrong = findProblems(f);
  lines.push("", wrong.length ? "Needs a look" : "Nothing looks wrong.");
  for (const w of wrong) lines.push(`! ${w}`);
  if (!f.agents.every((a) => a.test) && f.agents.length) lines.push("", "To see whether each one really answers: npx opencoms info --test   (sends each a short message, on your plan)");
  return lines.join("\n");
}
