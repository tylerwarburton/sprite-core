#!/usr/bin/env node
import { parseArgs } from "node:util";
import { createInterface } from "node:readline";
import { createInterface as createPrompt } from "node:readline/promises";
import { createRequire } from "node:module";
import { join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { showPairing } from "./qr.js";
import { generateKeyPair, startRelay, type AgentMsgBody, type AskBody, type Envelope, type StatusBody } from "@opencoms/relay";
import { inWords, isRule, isToolName, isWhole, opened, switched } from "./tool-rules.js";
import { allAdapters, linkedAdapters, lookAgain, openClawGateway } from "./adapters/index.js";
import { ModelDesk } from "./models.js";
import { ApprovalDesk } from "./approvals.js";
import { SimulatedApprovals } from "./simulate-approvals.js";
import { OpenClawApprovals, type ApprovalsState } from "./openclaw-approvals.js";
import { Bridge, type BridgeOptions } from "./bridge.js";
import { addInstallDirs, SetupHost, type SetupVendor } from "./setup.js";
import { openPage, pageAddress, reachTools, setReach } from "./reach.js";
import { keepLine, logPath, readLog } from "./log-file.js";
import { collectInfo, showInfo } from "./info.js";
import { findNewer } from "./update/release.js";
import { isRunning, takeOver } from "./single.js";
import { answers } from "./port.js";
import { makeAwake } from "./awake.js";
import { findStartup } from "./startup.js";
import { assignCharacters, defaultCharactersDir, loadCharacters } from "./characters.js";
import { configDir, filesDir, loadConfig, saveConfig, updateConfig, keepActing, workDir, type BridgeConfig, type PairState } from "./config.js";
import { DeviceClient } from "./device.js";
import { BodyCrypto } from "./link.js";
import { agentAddress, createPair, lanAddress, lanAddresses, leavePair, newCode, PairingGone, type PairCode } from "./pairing.js";
import { startQuickTunnel } from "./tunnel.js";
import { afterMove, chooseRelay, currentAddress, keepRelay, newAddress, relayReachable } from "./relay-choice.js";
import { linkAccount, showAccounts, testAgent } from "./accounts/link-flow.js";
import { accountById } from "./accounts/index.js";
import { isLocalAgent, localAddress } from "./accounts/local.js";
import { canUpdate, connectLauncher, type LauncherLink } from "./update/worker.js";
import { launch, LAUNCHED } from "./update/launcher.js";
import { Updater } from "./update/updater.js";
import { MICROSOFT, studioAddress } from "./accounts/microsoft-auth.js";
import { chatGptLinked, unlinkChatGpt } from "./accounts/chatgpt-auth.js";
import { renewSignIn } from "./accounts/renew.js";
import { SignIns } from "./sign-ins.js";

const HELP = `OpenComs bridge: your AI agents on your watch.

Usage
  npx opencoms                  Run this, scan the code, and set up the rest in the phone app.
                                Keep it running while you use the AIs on this computer.

Without the phone
  npx opencoms link <account>   Use your own subscription: claude | chatgpt | grok | copilot |
                                opencode | kimi | microsoft365 | copilot-studio | gemini,
                                or an agent here: openclaw | hermes | ollama | lmstudio
  npx opencoms accounts         Which subscriptions are linked on this computer
  npx opencoms unlink <account> Stop using that subscription
  npx opencoms setup            Show a new pairing code, then run
  npx opencoms info             Everything at a glance: phone, relay, each agent and what it can do, and
                                what needs a look. No keys in it, so you can pass it on. --test
                                sends each agent a short message to see whether it answers
  npx opencoms tools allow <server__tool>   Let Grok use a connected (MCP) tool; it can't ask first.
                                "server__*" stands for a whole server. \`tools\` alone lists them, \`tools refuse\` takes one back.
                                \`tools allow commands\` lets it run commands and change files
  npx opencoms say "text"       Send a message to your phone and watch, from any script or agent.
                                --agent <id> says who it's from. --urgent "why" can ring the phone
                                like a call, if you allowed that agent to in Settings > Calls
  npx opencoms ask "question" [--options "Yes,No"]
  npx opencoms simulate <opencoms://pair?...>   Terminal stand-in for the phone app
  npx opencoms relay            Run a standalone relay (self-hosting)
  npx opencoms mcp-url          Print your personal MCP connector URL (--new replaces it)
  npx opencoms reach on|off     Let your other chats with agents (Claude Code, Codex, Grok...) on this
                                computer message you too. Run it again after replacing the address
  npx opencoms screen <address>  A page that shows this computer's screen, for finishing sign-ins from
                                the phone when nobody sits here (https only; \`screen off\` ends it)
  npx opencoms logs             What OpenComs noted on this computer, without your messages
  npx opencoms reset            Forget the pairing

Options
  --relay <url>     Use your own relay (e.g. https://relay.example.com)
  --local           Same-Wi-Fi mode: run the relay inside the bridge on your LAN
  --tunnel          Like --local, but reachable from anywhere over free HTTPS (needs cloudflared).
                    Also makes the MCP connector URL work in the Claude and ChatGPT apps.
  --port <n>        LAN relay port (default 8787)
  --host <ip>       Address to advertise in the QR (default: your LAN IP)
  --e2e / --no-e2e  End-to-end encryption (default: on)
  --agent <id>      Default agent (openrouter, openclaw, claude-code, codex, grok, echo)
  --characters <dir>  Folder of characters/<id>/character.json
  --new             Make a new pairing even if one exists, with a new key. The former one stops working
  --version         Show which version runs here
  --no-update       Stay on this version (or set OPENCOMS_NO_UPDATE=1). Normally OpenComs updates
                    itself between messages, and goes back if a new version doesn't work.
  --yes             link/setup: don't ask before installing or signing in
  --no-browser      don't open the pairing QR page in your browser
  --url <address>   link openclaw, hermes, ollama or lmstudio when it runs on another computer;
                    asks for its token or key
  --codex           link chatgpt: use the Codex CLI instead of Sign in with ChatGPT

Your subscriptions (no API keys, uses the plan you already pay for):
  Claude       Pro/Max/Team    Claude Code on this computer, signed in (\`claude auth login\`)
  ChatGPT      Plus/Pro        Sign in with ChatGPT (plan usage)
               every plan      Codex CLI (\`codex login\`): link chatgpt --codex
  Grok         X, SuperGrok or Cursor  Grok Build CLI (\`grok login\`)
  Copilot      GitHub Copilot  Copilot CLI (\`copilot login\`)
  OpenCode     what you set up in it   OpenCode (\`opencode auth login\`)
  Kimi Code    Kimi membership Kimi Code (\`kimi login\`)
  Gemini       Google AI Pro/Ultra or free  Google's Antigravity CLI (\`agy login\`)

Agents that run on this computer (link them in the phone app or with \`link\`):
  Hermes       its API server on 127.0.0.1:8642 (API_SERVER_ENABLED and API_SERVER_KEY in Hermes' .env)
  Ollama       127.0.0.1:11434 or OLLAMA_HOST
  LM Studio    its server on 127.0.0.1:1234 (\`lms server start\`)

Also found automatically:
  OpenClaw     gateway on 127.0.0.1:18789 with chatCompletions enabled (OPENCLAW_GATEWAY_URL/TOKEN)
  OpenRouter   OPENROUTER_API_KEY            (model: OPENROUTER_MODEL, default openrouter/auto)
  Grok API     XAI_API_KEY                   (model: XAI_MODEL, default grok-4.7)
  Echo         always on, for testing pairing`;

const readArgs = () => parseArgs({
  allowPositionals: true,
  options: {
    relay: { type: "string" },
    local: { type: "boolean" },
    tunnel: { type: "boolean" },
    port: { type: "string" },
    host: { type: "string" },
    e2e: { type: "boolean" },
    "no-e2e": { type: "boolean" },
    agent: { type: "string" },
    characters: { type: "string" },
    options: { type: "string" },
    urgent: { type: "string" },
    new: { type: "boolean" },
    name: { type: "string" },
    yes: { type: "boolean", short: "y" },
    "no-browser": { type: "boolean" },
    codex: { type: "boolean" },
    url: { type: "string" },
    client: { type: "string" },
    tenant: { type: "string" },
    "no-update": { type: "boolean" },
    test: { type: "boolean" },
    background: { type: "boolean" }, // started by the computer (startup.ts)
    help: { type: "boolean", short: "h" },
    version: { type: "boolean", short: "v" },
  },
});

function argsOrExit() {
  try {
    return readArgs();
  } catch (e) {
    console.error(`${(e as Error).message.split(". ")[0]}.\nSee npx opencoms --help`);
    process.exit(2);
  }
}
const { values: flags, positionals } = argsOrExit();

const cmd = positionals[0] ?? "start";
const BRIDGE_VERSION = (createRequire(import.meta.url)("../package.json") as { version: string }).version;
/** `kept` goes to the log file instead of `m` when `m` holds something someone wrote. */
const log = (m: string, kept = m) => {
  console.log(`${new Date().toLocaleTimeString()}  ${m}`);
  if (cmd === "start" || cmd === "setup") keepLine(kept);
};

function showQr(link: string) {
  showPairing(link, { browser: !flags["no-browser"], help: true });
}

// `npx opencoms accounts | head` closes stdout early: exit quietly instead of crashing.
process.stdout.on("error", (e: NodeJS.ErrnoException) => {
  if (e.code === "EPIPE") process.exit(0);
  throw e;
});

async function main() {
  const updates = canUpdate(import.meta.url) && !flags["no-update"] && !process.env.OPENCOMS_NO_UPDATE;
  if (updates && !process.env[LAUNCHED]) {
    const longRunning = !flags.help && !flags.version && (cmd === "start" || cmd === "setup");
    const code = await launch({ own: { version: BRIDGE_VERSION, cli: fileURLToPath(import.meta.url) }, args: process.argv.slice(2), longRunning, background: flags.background, log });
    if (code !== null) process.exit(code);
  }
  if (flags.help || cmd === "help") return console.log(HELP);
  if (flags.version) return console.log(BRIDGE_VERSION);
  const cfg = loadConfig();
  if (!cfg.keys) {
    cfg.keys = generateKeyPair();
    cfg.acts = [];
    cfg.quick = true; // only on a computer that is new to OpenComs: nobody's AI changes with an update
    saveConfig(cfg);
  }

  await addInstallDirs();
  switch (cmd) {
    case "start":
      return start(cfg);
    case "accounts":
      return showAccounts();
    case "link":
    case "setup": {
      const ids = positionals.slice(1).flatMap((x) => x.split(",")).filter(Boolean);
      if (!ids.length && cmd === "link") return showAccounts();
      if (ids.length === 1 && MICROSOFT[accountById(ids[0]!)?.id ?? ""] && (flags.url || flags.client || flags.tenant)) {
        const wrong = saveMicrosoft(accountById(ids[0]!)!.id, flags);
        if (wrong) {
          process.exitCode = 1;
          return console.log(wrong);
        }
      } else if (flags.url && !(ids.length === 1 && (await saveAddress(ids[0]!, flags.url)))) {
        process.exitCode = 1;
        return console.log("Usage: npx opencoms link <openclaw|hermes|ollama|lmstudio> --url <its address>");
      }
      let linked = 0;
      for (const id of ids) {
        if (!(await linkAccount(id, { yes: flags.yes, codex: flags.codex, cfg: loadConfig().agents ?? {}, workDir: workDir() }))) continue;
        linked++;
        updateConfig((c) => (c.accounts = { ...c.accounts, [accountById(id)!.id]: "on" }));
      }
      if (ids.length && linked < ids.length) console.log(`\n${linked} of ${ids.length} linked. Fix the ones above and run the same command again.`);
      if (cmd === "setup") {
        console.log("\nNow pair your phone:");
        return start(loadConfig());
      }
      if (!linked) process.exitCode = 1;
      return;
    }
    case "unlink": {
      const a = accountById(positionals[1] ?? "");
      if (a?.planLink || a?.local) updateConfig((c) => (c.accounts = { ...c.accounts, [a.id]: "off" }));
      if (a?.id === "chatgpt") {
        unlinkChatGpt();
        return console.log("ChatGPT sign-in removed from this computer. To fully revoke it: ChatGPT > Settings > Security and login > Login connections > OpenComs > Disconnect.");
      }
      if (a && MICROSOFT[a.id]) {
        MICROSOFT[a.id]!.unlink();
        return console.log(`${a.name} sign-in removed from this computer. To revoke it at Microsoft too: myapps.microsoft.com > OpenComs > Manage your application.`);
      }
      if (a?.login) return console.log(`OpenComs won't use ${a.name} any more. You're still signed in to ${a.name}'s own app on this computer.`);
      if (a?.local) return console.log(`OpenComs won't use ${a.name} any more. ${a.name} itself is unchanged.`);
      return console.log("Usage: npx opencoms unlink <claude|chatgpt|grok|copilot|opencode|kimi|microsoft365|copilot-studio|gemini|openclaw|hermes|ollama|lmstudio>");
    }
    case "agents": // its name until 0.1.27
    case "info": {
      const s = findStartup(PACKAGE);
      const facts = await collectInfo(cfg, {
        version: BRIDGE_VERSION,
        running: isRunning,
        startsByItself: s && (() => s.isOn()),
        newer: updates ? async () => (await findNewer(BRIDGE_VERSION))?.version : undefined,
        test: flags.test,
      });
      return console.log(showInfo(facts));
    }
    case "tools": {
      const [, act, ...names] = positionals;
      if (act === "allow" || act === "refuse") {
        const commands = names.includes("commands");
        const bad = names.filter((n) => n !== "commands" && !isToolName(n) && !isWhole(n));
        if (!names.length || bad.length) return console.log(`Name each tool exactly, as server__tool, or a whole server as "server__*"${bad.length ? `. Not a tool name: ${bad.join(", ")}` : ""}`);
        updateConfig((c) => {
          let now = c.tools?.["grok-build"] ?? [];
          for (const n of names) if (n !== "commands") now = switched(now, n, act === "allow");
          if (commands) c.acts = act === "allow" ? ["grok-build"] : [];
          c.tools = { ...c.tools, "grok-build": now };
        });
      }
      const { tools, acts, pairing } = loadConfig();
      const open = inWords(opened(tools?.["grok-build"] ?? []));
      console.log((acts ? acts.includes("grok-build") : !!pairing?.deviceName) ? "Grok may run commands and change files through OpenComs, without asking." : "Grok may not run commands or change files through OpenComs.");
      return console.log(open.length ? `Connected tools Grok may use through OpenComs, without asking:\n  ${open.join("\n  ")}` : "Grok may not use any connected tool through OpenComs.");
    }
    case "say":
    case "ask":
      return sayOrAsk(cfg, cmd, positionals.slice(1).join(" "));
    case "simulate":
      return simulate(positionals[1]);
    case "relay": {
      const port = Number(flags.port ?? process.env.PORT ?? 8787);
      const r = await startRelay({ port, publicUrl: process.env.PUBLIC_URL, dataFile: process.env.DATA_FILE, allowInsecure: process.env.ALLOW_INSECURE === "1" });
      return log(`relay listening on :${r.port}`);
    }
    case "mcp-url": {
      if (!cfg.pairing) return console.log("Not paired yet. Run `npx opencoms` first.");
      let url = cfg.pairing.mcpUrl;
      try {
        const now = await agentAddress(cfg.pairing, flags.new);
        if (now !== url) updateConfig((c) => void (c.pairing && (c.pairing.mcpUrl = now)));
        url = now;
      } catch (e) {
        if (flags.new || !url) {
          console.error(`Couldn't get ${flags.new ? "a new" : "the"} address: ${(e as Error).message}`);
          process.exit(1);
        }
        console.error("(Couldn't ask the relay, so this may be an old address.)");
      }
      console.log(url);
      if (url.startsWith("http://")) console.log("(This is a LAN URL; Claude/ChatGPT connectors need a hosted https relay.)");
      return;
    }
    case "reach": {
      const act = positionals[1];
      if (act !== "on" && act !== "off") return console.log("npx opencoms reach on    lets your other chats on this computer message you\nnpx opencoms reach off   takes that back");
      if (act === "on" && !cfg.pairing) return console.log("Not paired yet. Run `npx opencoms` first.");
      await addInstallDirs();
      const lines = await connectChats(act === "on");
      for (const l of lines) console.log(l.line);
      if (!lines.length) console.log("Found no agents here that can do this.");
      else if (act === "on") console.log("Start a new chat there and ask it: send me a test message with OpenComs.");
      if (lines.some((l) => !l.ok)) process.exitCode = 1;
      return;
    }
    case "startup": {
      const act = positionals[1];
      const s = findStartup(PACKAGE);
      if (!s) return console.log("This copy can't start with the computer. It works for `npx opencoms` on Windows, Mac and Linux with systemd.");
      if (act === "on" && !cfg.pairing?.deviceName) return console.log("Pair your phone first: run `npx opencoms`.");
      if (act === "on") await s.turnOn(startArgs());
      if (act === "off") await s.turnOff(await isRunning());
      return console.log((await s.isOn()) ? "OpenComs starts when you sign in to this computer." : "OpenComs doesn't start by itself.");
    }
    case "screen": {
      const to = positionals[1];
      if (!to) return console.log(cfg.screen ?? "npx opencoms screen <https address>   lets the phone open a page that shows this computer's screen, to finish a sign-in there\nnpx opencoms screen off               takes that back");
      if (to !== "off" && (!URL.canParse(to) || new URL(to).protocol !== "https:" || to.length > 300)) {
        process.exitCode = 1;
        return console.log("That has to be an address that starts with https://");
      }
      updateConfig((c) => (to === "off" ? delete c.screen : (c.screen = to)));
      return console.log(to === "off" ? "The phone doesn't offer this computer's screen any more." : "The phone offers it when a sign-in has to finish on this computer.");
    }
    case "logs": {
      const text = readLog();
      if (!text) return console.log("Nothing noted yet.");
      process.stdout.write(text);
      return console.error(`\nThe file: ${logPath()}`);
    }
    case "reset":
      await leave(cfg.pairing);
      delete cfg.pairing;
      cfg.keys = generateKeyPair();
      saveConfig(cfg);
      return console.log("Pairing forgotten. Run `npx opencoms` to pair again.");
    default:
      console.log(HELP);
      process.exitCode = 1;
  }
}

/** The folder of the package this runs from. */
const PACKAGE = resolve(fileURLToPath(new URL("..", import.meta.url)));

/** Ends a pairing at the relay too. */
async function leave(p: PairState | undefined) {
  if (p && !(await leavePair(p))) log("The relay couldn't be told to forget the former pairing. It does that by itself after 90 days without use.");
}

/** What this run was told that isn't saved anywhere else, for starting with the computer. */
function startArgs(): string[] {
  const relay = flags.relay ?? process.env.OPENCOMS_RELAY;
  return [
    ...(relay ? ["--relay", relay] : []),
    ...(flags.agent ? ["--agent", flags.agent] : []),
    ...(flags.characters ? ["--characters", resolve(flags.characters)] : []),
    ...(flags["no-update"] || process.env.OPENCOMS_NO_UPDATE ? ["--no-update"] : []),
  ];
}

/** Connects the person's other chats on this computer, or takes that back, and remembers which. */
async function connectChats(on: boolean, only?: SetupVendor) {
  const p = loadConfig().pairing;
  const lines = await setReach(on && p ? await agentAddress(p) : undefined, undefined, only);
  // Connected now, or not taken out. The ones that weren't asked stay as they are.
  const others = only ? (connectedChats() ?? []).filter((n) => !lines.some((l) => l.name === n)) : [];
  const agents = [...others, ...lines.filter((l) => l.ok === on).map((l) => l.name)];
  updateConfig((c) => (p && agents.length ? (c.reach = { pair: p.pair, agents }) : delete c.reach));
  return lines;
}

/** Moves a pairing to the relay's own address, once. `p` changes too, for whoever holds it. */
async function move(p: PairState): Promise<string | undefined> {
  const to = await newAddress(p);
  if (!to) return undefined;
  const change = (x: PairState) => {
    x.relayUrl = to;
    if (x.mcpUrl) x.mcpUrl = currentAddress(x.mcpUrl);
  };
  change(p);
  updateConfig((c) => c.pairing?.pair === p.pair && change(c.pairing));
  log(`The relay has its own address now: ${to}. Your phone stays paired.`);
  return to;
}

/** After a move: the chats on this computer that were connected may still have the former address. */
async function reconnectChats() {
  const names = connectedChats() ?? [];
  if (!names.length) return;
  await addInstallDirs();
  for (const t of await reachTools()) {
    if (!names.includes(t.name)) continue;
    try {
      for (const l of await connectChats(true, t.vendor)) log(l.line);
    } catch (e) {
      log(`${t.name} keeps the former address for now: ${(e as Error).message}`);
    }
  }
}

/** An address from an earlier pairing is dead, so those don't count. */
function connectedChats(): string[] | undefined {
  const { reach, pairing } = loadConfig();
  return reach && reach.pair === pairing?.pair ? reach.agents : undefined;
}

/** Where the person's own app registration at Microsoft goes, and for Copilot Studio the agent. None of it is secret. Returns what is wrong. */
function saveMicrosoft(id: string, o: { url?: string; client?: string; tenant?: string }): string | undefined {
  const guid = /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
  if (o.client && !guid.test(o.client)) return "The client ID looks like 00000000-0000-0000-0000-000000000000. In Microsoft Entra it's called Application (client) ID.";
  if (o.tenant && !guid.test(o.tenant) && !/^[a-z0-9-]+(\.[a-z0-9-]+)+$/i.test(o.tenant)) return "The tenant ID looks like 00000000-0000-0000-0000-000000000000. In Microsoft Entra it's called Directory (tenant) ID.";
  if (o.url && (id !== "copilot-studio" || !studioAddress(o.url))) return "That isn't a Copilot Studio connection string. Copy it whole, in quotes, from the agent's page: Channels > App.";
  const key = id === "copilot-studio" ? "copilotStudio" : "microsoft365";
  updateConfig((c) => {
    c.agents = { ...c.agents, [key]: { ...c.agents?.[key], ...(o.url ? { url: o.url } : {}), ...(o.client ? { clientId: o.client } : {}), ...(o.tenant ? { tenant: o.tenant } : {}) } };
  });
  return undefined;
}

/** For a local agent that isn't at its usual place. The key is typed in, so it doesn't stay in the terminal's history. */
async function saveAddress(vendor: string, url: string): Promise<boolean> {
  const id = accountById(vendor)?.id;
  if (!id || !isLocalAgent(id) || !/^https?:\/\/./i.test(url)) return false;
  let key = "";
  if (id !== "ollama") {
    const rl = createPrompt({ input: process.stdin, output: process.stdout });
    key = (await rl.question(`${accountById(id)!.name}'s ${id === "openclaw" ? "token" : "key"} (Enter for none): `)).trim();
    rl.close();
  }
  updateConfig((c) => {
    const old = c.agents?.[id];
    c.agents = { ...c.agents, [id]: { ...old, url, ...(key ? { [id === "openclaw" ? "token" : "apiKey"]: key } : {}) } };
  });
  return true;
}

/** Windows: is our inbound firewall rule already there? (netsh exits 1 when it isn't) */
async function hasFirewallRule(): Promise<boolean> {
  const { run } = await import("./adapters/spawn.js");
  const r = await run("netsh", ["advfirewall", "firewall", "show", "rule", "name=OpenComs"], { timeoutMs: 5000 }).catch(() => ({ code: 1, stdout: "" }));
  return r.code === 0 && /OpenComs/.test(r.stdout);
}

/**
 * Start the LAN relay on --port, or on 8787 and the next free port after it.
 * A bridge that is already running holds its port; say so instead of crashing.
 */
async function startLocalRelay(host: string) {
  const fixed = flags.port !== undefined;
  const first = Number(flags.port ?? 8787);
  for (let port = first; port < first + (fixed ? 1 : 10); port++) {
    try {
      // A Mac lets us listen here beside a program that has only part of the port, and phones may then reach that one.
      if (await answers(port, ["127.0.0.1", "::1", host])) throw Object.assign(new Error(), { code: "EADDRINUSE" });
      return await startRelay({ port, host: "0.0.0.0", publicUrl: `http://${host}:${port}`, dataFile: join(configDir(), "local-relay.json"), allowInsecure: true, log: () => {} });
    } catch (e) {
      if ((e as NodeJS.ErrnoException).code !== "EADDRINUSE") throw e;
      const other = await fetch(`http://127.0.0.1:${port}/healthz`, { signal: AbortSignal.timeout(1500) }).then((r) => r.ok, () => false);
      if (port === first) {
        log(
          other
            ? `Port ${port} is taken: another OpenComs bridge is already running (check your other terminal windows; Ctrl+C stops it).${fixed ? "" : " Using the next free port for this one."}`
            : `Port ${port} is taken by another program.${fixed ? "" : " Using the next free port."}`,
        );
      }
      if (fixed) throw new Error(`Port ${port} is in use. Stop the other program, or run without --port to pick a free one.`);
    }
  }
  throw new Error(`Ports ${first}-${first + 9} are all in use. Close the other OpenComs windows, or pass --port <n>.`);
}

async function start(cfg: BridgeConfig) {
  process.on("uncaughtExceptionMonitor", (e) => keepLine(`crashed: ${e.stack ?? e}`));
  log(`OpenComs ${BRIDGE_VERSION}`);
  const background = !!flags.background;
  // Nobody is there to scan a code.
  if (background && !cfg.pairing?.deviceName) process.exit(0);
  const launcher = await connectLauncher();
  const relaunched = !!launcher?.init.relaunched;
  // An older launcher (launcher.ts) still passes on --new after an update, and the phone is paired by then.
  if (relaunched && !launcher?.init.failed) flags.new = false;
  let running: Bridge | undefined;
  const lock = await takeOver({
    polite: background,
    onTakeover: () => {
      log("OpenComs was started again in another window, so this one stopped.");
      running?.stop();
      process.exit(0);
    },
  });
  if (!lock) process.exit(0); // already running
  if (lock.replaced) {
    log("OpenComs was already running in another window. That one has stopped; this one takes over.");
    cfg = loadConfig(); // it may have saved something since we started
  }
  const moved = !flags.new && !!cfg.pairing && !!(await move(cfg.pairing));
  let choice = afterMove(keepRelay(chooseRelay(flags, cfg.relayUrl), flags.new ? undefined : cfg.pairing), flags.new ? undefined : cfg.pairing);
  if (choice.mode !== "local" && !(await relayReachable(choice.url))) {
    if (cfg.pairing?.deviceName && cfg.pairing.relayUrl === choice.url) {
      // Another relay would mean pairing the phone again, over what may be a minute without internet.
      log(`Can't reach ${choice.url} right now. Your phone stays paired; still trying.`);
    } else if (choice.mode === "hosted") {
      log(`Can't reach the OpenComs relay (${choice.url}) right now, so using same-Wi-Fi mode for this run.`);
      choice = { mode: "local", tunnel: false };
    } else {
      log(`Can't reach ${choice.url}/healthz. Check the URL, or run with --local for same-Wi-Fi mode.`);
    }
  }
  const local = choice.mode === "local";
  const secure = flags.e2e || !flags["no-e2e"];
  let relayUrl = choice.mode === "local" ? "" : choice.url;
  if (choice.mode === "hosted") log(`Using the OpenComs relay at ${relayUrl} (end-to-end encrypted; works on any network).`);

  if (local) {
    const host = flags.host ?? lanAddress();
    const relay = await startLocalRelay(host);
    if (choice.mode === "local" && choice.tunnel) {
      const t = await startQuickTunnel(`http://127.0.0.1:${relay.port}`);
      relay.setPublicUrl(t.url);
      process.on("exit", () => t.child.kill());
      log(`Relay running on this computer, public at ${t.url} (works over mobile data too; new URL each run)`);
    } else {
      log(`LAN relay running at ${relay.url} (phone must be on the same Wi-Fi)`);
      const others = lanAddresses().filter((ip) => ip !== host);
      if (!flags.host && others.length) log(`Other addresses on this computer: ${others.join(", ")}. If the phone can't connect, rerun with --host <the one on your Wi-Fi>.`);
      log(`Check from the phone: open ${relay.url}/healthz in its browser. If it doesn't load, the phone can't reach this computer.`);
      if (process.platform === "win32" && !(await hasFirewallRule()))
        log(`Windows Firewall: the rule Windows makes for Node.js when you click Allow often covers only Public networks, so a phone on your home (Private) Wi-Fi is still blocked. Fix it once in an admin terminal:\n  netsh advfirewall firewall add rule name="OpenComs" dir=in action=allow protocol=TCP localport=${relay.port}`);
    }
    relayUrl = relay.url;
  } else if (flags.relay) {
    cfg.relayUrl = relayUrl;
  }

  // A pairing is tied to one relay; make a new one if the relay or encryption choice changed.
  // Shown once this can answer: finding the AIs takes a few seconds, and whoever scans the code expects a reply.
  let link: string | undefined;
  const pairAnew = async () => {
    // A key and addresses that got into the wrong hands mustn't outlive the pairing.
    const keys = generateKeyPair();
    const p = await createPair(relayUrl, { secure, bridgePub: keys.pub });
    const old = cfg.pairing;
    cfg.keys = keys;
    cfg.pairing = { relayUrl, pair: p.pair, bridgeToken: p.bridgeToken, secure, mcpUrl: p.mcpUrl, claim: p.claim };
    saveConfig(cfg);
    link = p.link;
    await leave(old);
  };
  if (!cfg.pairing || flags.new || cfg.pairing.relayUrl !== relayUrl || cfg.pairing.secure !== secure) {
    if (background) process.exit(0);
    await pairAnew();
  } else if ((relaunched || background) && cfg.pairing.deviceName) {
    // Just updated, or started by the computer: the phone is paired, and nobody is here to scan anything.
  } else if (!cfg.pairing.deviceName || (secure && !cfg.pairing.verified) || cmd === "setup") {
    // setup always shows a code: the phone may have been reset or reinstalled
    if (cfg.pairing.deviceName && !cfg.pairing.verified) log("Scan this code once with the phone app, so the phone can set up AIs on this computer. Chatting works either way.");
    const code = await newCode(cfg.pairing, cfg.keys!.pub).catch((e) => {
      // No phone was ever paired, so nothing is lost by starting over.
      if (e instanceof PairingGone && !cfg.pairing!.deviceName) return undefined;
      throw e;
    });
    if (code) {
      cfg.pairing.claim = code.claim;
      saveConfig(cfg);
      link = code.link;
    } else await pairAnew();
  }
  if (link) log("Getting ready to pair…");
  const pairing = cfg.pairing!;
  if (!secure) log("End-to-end encryption is OFF for this pairing, so the phone can't run setup here.");

  const every = allAdapters(cfg.agents, workDir(), filesDir());
  const allowedTools = (id: string) => (loadConfig().tools?.[id] ?? []).filter(isRule);
  const mayAct = (id: string) => !!loadConfig().acts?.includes(id);
  for (const a of every) if (a.listTools) (a.allowedTools = () => allowedTools(a.id)), (a.mayAct = () => mayAct(a.id));
  const chars = loadCharacters(flags.characters ?? defaultCharactersDir());
  const findAgents = async () => {
    lookAgain(every, loadConfig().agents);
    const adapters = await linkedAdapters(every, loadConfig().accounts);
    assignCharacters(adapters, chars);
    log(`agents: ${adapters.map((a) => a.name + (a.auth === "subscription" ? " (your plan)" : "")).join(", ")}`);
    if (adapters.length === 1) log("No AI is linked on this computer yet. Link one in the phone app.");
    return adapters;
  };
  const adapters = await findAgents();
  keepActing(cfg.pairing?.deviceName ? adapters.filter((a) => a.listTools).map((a) => a.id) : []);

  const crypto = cryptoFor(cfg, pairing);
  const updater = launcher && !(choice.mode === "local" && choice.tunnel) ? makeUpdater(launcher, () => bridge) : undefined;
  // The relay in this window has an address that can change, which would unpair the phone.
  const starter = local ? undefined : findStartup(PACKAGE);
  const awake = makeAwake();
  let online = false;
  const setup = new SetupHost({
    awake: awake && {
      isOn: awake.isOn,
      set: async (on) => {
        await awake.set(on);
        updateConfig((c) => (on ? (c.awake = true) : delete c.awake));
      },
    },
    updater,
    reach: {
      agents: connectedChats,
      tools: reachTools,
      set: async (on, only) => {
        await addInstallDirs();
        const failed = (await connectChats(on, only)).filter((l) => !l.ok).map((l) => l.line);
        if (failed.length) return failed.join(". ");
        return on && !connectedChats() ? "Found no agents there that can do this." : undefined;
      },
      page: async (vendor) => openPage(vendor, await pageAddress(vendor, await agentAddress(loadConfig().pairing!))),
    },
    startup: starter && { isOn: () => starter.isOn(), set: (on) => (on ? starter.turnOn(startArgs()) : starter.turnOff(background)) },
    allowed: () => secure && !!loadConfig().pairing?.verified,
    choices: () => loadConfig().accounts ?? {},
    choose: (id, v) => void updateConfig((c) => (c.accounts = { ...c.accounts, [id]: v })),
    refresh: async () => bridge.setAdapters(await findAgents()),
    using: () => bridge.vendors(),
    test: (id, signal) => testAgent(id === "chatgpt" && !chatGptLinked() ? "codex" : accountById(id)!.agents[0]!, loadConfig().agents ?? {}, workDir(), signal),
    usage: async (id) => bridge.usage(id),
    screen: () => loadConfig().screen,
    signIns: new SignIns(join(configDir(), "sign-ins.json")),
    agentOf: (id) => bridge.agentOf(id),
    renew: renewSignIn,
    tell: (text, agent) => bridge.say(text, agent),
    online: () => online,
    version: BRIDGE_VERSION,
    log,
  });
  const gateway = localAddress("openclaw", cfg.agents);
  // One at the usual address without a token needs no settings: it was just found.
  const known = openClawGateway(cfg.agents?.openclaw) || gateway.optIn || adapters.some((x) => x.kind === "openclaw");
  const claw = known ? { url: gateway.url, token: gateway.key } : undefined;
  const mayDecide = () => secure && !!loadConfig().pairing?.verified;
  const openclaw = claw && secure ? new OpenClawApprovals({
    ...claw,
    key: () => loadConfig().openclawKey,
    saveKey: (key) => void updateConfig((c) => (c.openclawKey = key)),
    allowed: mayDecide,
    agent: (id) => every.find((a) => a.member)?.member?.(id),
    version: BRIDGE_VERSION,
    log,
  }) : undefined;
  const approvals = new ApprovalDesk({
    allowed: mayDecide,
    openclaw,
    modes: { get: (id) => loadConfig().modes?.[id], set: (id, mode) => void updateConfig((c) => (c.modes = { ...c.modes, [id]: mode })) },
    tools: { get: allowedTools, set: (id, tools) => void updateConfig((c) => (c.tools = { ...c.tools, [id]: tools })) },
    acts: { get: mayAct, set: (id, on) => void updateConfig((c) => (c.acts = [...(c.acts ?? []).filter((x) => x !== id), ...(on ? [id] : [])])) },
    log,
  });
  const models = new ModelDesk({
    allowed: mayDecide,
    saved: { get: (id) => loadConfig().models?.[id], set: (id, c) => void updateConfig((x) => (x.models = { ...x.models, [id]: c })) },
    quick: cfg.quick,
    log,
  });
  const bridge: Bridge = new Bridge({
    relayUrl,
    move: async () => {
      const to = await move(pairing);
      if (to) void reconnectChats();
      return to;
    },
    pair: pairing.pair,
    token: pairing.bridgeToken,
    crypto,
    adapters,
    defaultAgent: flags.agent ?? cfg.defaultAgent,
    wishes: {
      get: (agent) => loadConfig().wishes?.[agent],
      set: (agent, words) => void updateConfig((c) => (c.wishes = { ...c.wishes, [agent]: words })),
    },
    hands: {
      get: (agent) => !!loadConfig().hands?.includes(agent),
      set: (agent, on) => void updateConfig((c) => (c.hands = [...(c.hands ?? []).filter((x) => x !== agent), ...(on ? [agent] : [])])),
    },
    log,
    setup,
    approvals,
    models,
    filesDir: filesDir(),
    outboxFile: join(configDir(), "outbox.json"),
    begunFile: join(configDir(), "begun.json"),
    chatsFile: join(configDir(), "chats.json"),
    memory: launcher?.init.memory as BridgeOptions["memory"],
    ...pairingHooks(cfg, pairing, (name) => log(`✓ Paired with ${name}. Do the rest in the phone app, and leave this running.`)),
  });
  running = bridge;
  bridge.link.setOnState((s) => ((online = s === "open"), log(s === "open" ? "connected to relay" : "relay connection lost, retrying…")));
  await bridge.start();
  launcher?.ready();
  if (updater) {
    updater.onChange = () => setup.announce();
    updater.start();
  }
  if (relaunched) log(`OpenComs ${BRIDGE_VERSION} is running.`);
  if (awake) {
    awake.onEnd = () => (log("staying awake ended by itself"), setup.announce());
    if (loadConfig().awake) awake.set(true).then(() => setup.announce(), (e) => log(`couldn't keep this computer awake: ${(e as Error).message}`));
  }
  void setup.state().catch(() => {}); // ready to answer the phone
  setup.watchSignIns();
  if (moved) void reconnectChats();
  log("For agents that run elsewhere: npx opencoms mcp-url");
  if (link) showQr(link);
  console.log('Type "qr" + Enter to show a new pairing QR, "say <text>" to ping your wrist, Ctrl+C to quit.');

  const rl = createInterface({ input: process.stdin });
  rl.on("line", async (line) => {
    const l = line.trim();
    try {
      if (l === "qr") {
        const code: PairCode = await newCode(pairing, cfg.keys!.pub);
        bridge.setClaim(code.claim);
        updateConfig((c) => c.pairing && (c.pairing.claim = code.claim));
        showQr(code.link);
      }
      else if (l.startsWith("say ")) await bridge.say(l.slice(4));
    } catch (e) {
      log((e as Error).message);
    }
  });
  process.on("SIGINT", () => {
    bridge.stop();
    process.exit(0);
  });
}

/** Not with --tunnel: its address changes with every start, which would unpair the phone. */
function makeUpdater(launcher: LauncherLink, bridge: () => Bridge) {
  return new Updater({
    version: BRIDGE_VERSION,
    busy: () => bridge().busy,
    lastActive: () => bridge().lastActive,
    failed: launcher.init.failed,
    log,
    restart: async (version, retry) => {
      const memory = bridge().memory();
      await new Promise((r) => setTimeout(r, 1000)); // the phone hears "updating" first
      bridge().stop();
      launcher.restart(version, memory, retry);
    },
  });
}

/** Remembers that the phone proves its headers, or a restart would forget it. */
function cryptoFor(cfg: BridgeConfig, p: PairState): BodyCrypto {
  const crypto = new BodyCrypto(p.secure, p.pair, cfg.keys!.priv, p.devicePub);
  crypto.proves = !!p.proves;
  crypto.onProves = () => updateConfig((c) => c.pairing?.pair === p.pair && (c.pairing.proves = true));
  return crypto;
}

/** What the bridge needs to let a phone finish pairing, and to remember it. */
function pairingHooks(cfg: BridgeConfig, p: PairState, onPaired: (name: string) => void): Pick<BridgeOptions, "bridgePub" | "claim" | "onDeviceJoined"> {
  return {
    bridgePub: cfg.keys!.pub,
    claim: p.claim,
    onDeviceJoined: ({ deviceName, devicePub, verified }) => {
      updateConfig((c) => {
        if (!c.pairing) return;
        c.pairing.deviceName = deviceName;
        c.pairing.verified = verified;
        // What one phone allowed doesn't carry over to another.
        if (devicePub !== c.pairing.devicePub) {
          if (c.modes || c.tools || c.acts?.length) log("This is a newly paired phone, so what agents may do by themselves was reset. Choose it again on each agent's page in the phone app.");
          delete c.modes;
          delete c.tools;
          c.acts = [];
        }
        if (devicePub) c.pairing.devicePub = devicePub;
        delete c.pairing.proves;
        delete c.pairing.claim;
      });
      onPaired(deviceName);
    },
  };
}

async function sayOrAsk(cfg: BridgeConfig, kind: "say" | "ask", text: string) {
  const p = cfg.pairing;
  if (!p) throw new Error("Not paired yet. Run `npx opencoms` first.");
  if (!text) throw new Error(`Usage: npx opencoms ${kind} "text"`);
  const bridge = new Bridge({ relayUrl: p.relayUrl, pair: p.pair, token: p.bridgeToken, crypto: cryptoFor(cfg, p), adapters: [], answersOnly: true });
  // The running bridge owns the phone's messages. `say` only sends; `ask` listens for its own answer.
  if (kind === "say") {
    await bridge.say(text, flags.agent ?? "echo", { urgent: flags.urgent });
    console.log("sent");
  } else {
    await bridge.start();
    const a = await bridge.ask(text, { options: flags.options?.split(",").map((s) => s.trim()), agent: flags.agent });
    console.log(a ? a.choice ?? a.text : "no answer (timed out)");
  }
  bridge.stop();
  process.exit(0);
}

async function simulate(link?: string) {
  if (!link) throw new Error("Usage: npx opencoms simulate 'opencoms://pair?...'");
  const d = await DeviceClient.claim(link, flags.name ?? "terminal simulator");
  console.log("Paired as a simulated phone.");
  const requests = new SimulatedApprovals(d, console.log);
  const agents = await d.agents();
  let agent = flags.agent ?? agents.find((a) => a.id !== "echo")?.id ?? agents[0]?.id ?? "echo";
  console.log(`Agents: ${agents.map((a) => a.id).join(", ")}. Talking to ${agent}. Type "/agent <id>" to switch.`);
  d.onEnvelope((e: Envelope) => {
    if (e.type === "status") console.log(`  [${e.agent}] ${(e.body as StatusBody).state}${(e.body as StatusBody).note ? ": " + (e.body as StatusBody).note : ""}`);
    if (e.type === "msg.agent") {
      const b = e.body as AgentMsgBody;
      console.log(`\n${e.agent}: ${b.segments.map((s) => (s.emotion ? `(${s.emotion}) ` : "") + s.text).join(" ")}\n  notification: "${b.summary}"\n`);
    }
    if (e.type === "approvals.state") requests.onState(e.body as ApprovalsState);
    if (e.type === "ask") {
      const b = e.body as AskBody;
      console.log(`\n? ${b.text}${b.options ? "  [" + b.options.join(" / ") + "]" : ""}  (answer with "/answer ${b.questionId} <choice>")\n`);
    }
  });
  // What was asked before this pairing.
  await d.send("approvals.get", {});
  const rl = createInterface({ input: process.stdin, prompt: "> " });
  rl.prompt();
  rl.on("line", async (line) => {
    const l = line.trim();
    if (await requests.command(l)) {
      // answered, or nothing to answer
    } else if (l.startsWith("/agent ")) agent = l.slice(7).trim();
    else if (l.startsWith("/answer ")) {
      const [, qid, ...rest] = l.split(" ");
      await d.send("answer", { questionId: qid, choice: rest.join(" ") });
    } else if (l) await d.send("msg.user", { text: l }, { agent });
    rl.prompt();
  });
}

main().catch((e) => {
  console.error((e as Error).message);
  process.exit(1);
});
