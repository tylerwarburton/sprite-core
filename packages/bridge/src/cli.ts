#!/usr/bin/env node
import { parseArgs } from "node:util";
import { createInterface } from "node:readline";
import { join } from "node:path";
import { showPairing } from "./qr.js";
import { generateKeyPair, startRelay, type AgentMsgBody, type AskBody, type Envelope, type StatusBody } from "@opencoms/relay";
import { allAdapters, detectAdapters } from "./adapters/index.js";
import { Bridge } from "./bridge.js";
import { assignCharacters, defaultCharactersDir, loadCharacters } from "./characters.js";
import { configDir, loadConfig, saveConfig, workDir, type BridgeConfig } from "./config.js";
import { DeviceClient } from "./device.js";
import { BodyCrypto } from "./link.js";
import { createPair, lanAddress, lanAddresses, newCode } from "./pairing.js";
import { startQuickTunnel } from "./tunnel.js";
import { chooseRelay, relayReachable } from "./relay-choice.js";
import { linkAccount, showAccounts } from "./accounts/link-flow.js";
import { accountById } from "./accounts/index.js";
import { unlinkChatGpt } from "./accounts/chatgpt-auth.js";

const HELP = `OpenComs bridge: your AI agents on your watch.

Usage
  npx opencoms setup claude chatgpt   Link your AI subscriptions, then pair your phone (one command)
  npx opencoms link <account>   Use your own subscription: claude | chatgpt | grok | copilot
  npx opencoms accounts         Which subscriptions are linked on this computer
  npx opencoms unlink chatgpt   Remove the ChatGPT sign-in (also disconnect it in ChatGPT settings)
  npx opencoms [start]          Pair (QR) and run, through the OpenComs relay (any network). --local for same-Wi-Fi.
  npx opencoms agents           Show which agents were found on this machine
  npx opencoms say "text"       Send a message to your wrist
  npx opencoms ask "question" [--options "Yes,No"]
  npx opencoms simulate <opencoms://pair?...>   Terminal stand-in for the phone app
  npx opencoms relay            Run a standalone relay (self-hosting)
  npx opencoms mcp-url          Print your personal MCP connector URL
  npx opencoms reset            Forget the pairing

Options
  --relay <url>     Use your own relay (e.g. https://relay.example.com)
  --local           Same-Wi-Fi mode: run the relay inside the bridge on your LAN
  --tunnel          Like --local, but reachable from anywhere over free HTTPS (needs cloudflared).
                    Also makes the MCP connector URL work in the Claude and ChatGPT apps.
  --port <n>        LAN relay port (default 8787)
  --host <ip>       Address to advertise in the QR (default: your LAN IP)
  --e2e / --no-e2e  End-to-end encryption (default: on for hosted relays, off for --local)
  --agent <id>      Default agent (openrouter, openclaw, claude-code, codex, grok, echo)
  --characters <dir>  Folder of characters/<id>/character.json
  --new             Make a new pairing even if one exists
  --yes             link/setup: don't ask before installing or signing in
  --no-browser      don't open the pairing QR page in your browser
  --codex           link chatgpt: use the Codex CLI instead of Sign in with ChatGPT

Your subscriptions (no API keys, uses the plan you already pay for):
  Claude       Pro/Max/Team    Claude Code on this computer, signed in (\`claude auth login\`)
  ChatGPT      Plus/Pro        Sign in with ChatGPT (plan usage), or Codex CLI (\`codex login\`)
  Grok         SuperGrok/X Premium+   Grok Build CLI (\`grok login\`)
  Copilot      GitHub Copilot  Copilot CLI (\`copilot login\`)
  Gemini       not possible: Google forbids other apps using its subscription sign-in; use an AI Studio key

Also found automatically:
  OpenClaw     gateway on 127.0.0.1:18789 with chatCompletions enabled (OPENCLAW_GATEWAY_URL/TOKEN)
  OpenRouter   OPENROUTER_API_KEY            (model: OPENROUTER_MODEL, default openrouter/auto)
  Grok API     XAI_API_KEY                   (model: XAI_MODEL, default grok-4.7)
  Echo         always on, for testing pairing`;

const { values: flags, positionals } = parseArgs({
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
    new: { type: "boolean" },
    name: { type: "string" },
    yes: { type: "boolean", short: "y" },
    "no-browser": { type: "boolean" },
    codex: { type: "boolean" },
    help: { type: "boolean", short: "h" },
  },
});

const cmd = positionals[0] ?? "start";
const log = (m: string) => console.log(`${new Date().toLocaleTimeString()}  ${m}`);

function showQr(link: string) {
  showPairing(link, { browser: !flags["no-browser"], help: true });
}

// `npx opencoms accounts | head` closes stdout early: exit quietly instead of crashing.
process.stdout.on("error", (e: NodeJS.ErrnoException) => {
  if (e.code === "EPIPE") process.exit(0);
  throw e;
});

async function main() {
  if (flags.help || cmd === "help") return console.log(HELP);
  const cfg = loadConfig();
  if (!cfg.keys) {
    cfg.keys = generateKeyPair();
    saveConfig(cfg);
  }

  switch (cmd) {
    case "start":
      return start(cfg);
    case "accounts":
      return showAccounts();
    case "link":
    case "setup": {
      const ids = positionals.slice(1).flatMap((x) => x.split(",")).filter(Boolean);
      if (!ids.length && cmd === "link") return showAccounts();
      let linked = 0;
      for (const id of ids) if (await linkAccount(id, { yes: flags.yes, codex: flags.codex, cfg: cfg.agents ?? {}, workDir: workDir() })) linked++;
      if (ids.length && linked < ids.length) console.log(`\n${linked} of ${ids.length} linked. Fix the ones above and run the same command again.`);
      if (cmd === "setup") {
        console.log("\nNow pair your phone:");
        return start(cfg);
      }
      if (!linked) process.exitCode = 1;
      return;
    }
    case "unlink": {
      const a = accountById(positionals[1] ?? "");
      if (a?.id === "chatgpt") {
        unlinkChatGpt();
        return console.log("ChatGPT sign-in removed from this computer. To fully revoke it: ChatGPT > Settings > Security and login > Login connections > OpenComs > Disconnect.");
      }
      if (a?.login) return console.log(`${a.name} uses its own CLI sign-in. Sign out with: ${a.bin} logout`);
      return console.log("Usage: npx opencoms unlink chatgpt");
    }
    case "agents": {
      const found = await detectAdapters(allAdapters(cfg.agents, workDir()));
      for (const { adapter, ok } of found)
        console.log(`${ok ? "✓" : "·"} ${adapter.name.padEnd(15)} ${adapter.id.padEnd(11)} ${adapter.auth === "subscription" ? "your plan" : adapter.auth ?? ""}${ok ? "" : "  (not found)"}`);
      return;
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
    case "mcp-url":
      if (!cfg.pairing?.mcpUrl) return console.log("Not paired yet. Run `npx opencoms` first.");
      console.log(cfg.pairing.mcpUrl);
      if (cfg.pairing.mcpUrl.startsWith("http://")) console.log("(This is a LAN URL; Claude/ChatGPT connectors need a hosted https relay.)");
      return;
    case "reset":
      delete cfg.pairing;
      saveConfig(cfg);
      return console.log("Pairing forgotten. Run `npx opencoms` to pair again.");
    default:
      console.log(HELP);
      process.exitCode = 1;
  }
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
  let choice = chooseRelay(flags, cfg.relayUrl);
  if (choice.mode !== "local" && !(await relayReachable(choice.url))) {
    if (choice.mode === "hosted") {
      log(`Can't reach the OpenComs relay (${choice.url}) right now, so using same-Wi-Fi mode for this run.`);
      choice = { mode: "local", tunnel: false };
    } else {
      log(`Can't reach ${choice.url}/healthz. Check the URL, or run with --local for same-Wi-Fi mode.`);
    }
  }
  const local = choice.mode === "local";
  const secure = flags.e2e ? true : flags["no-e2e"] ? false : !local;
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
  if (!cfg.pairing || flags.new || cfg.pairing.relayUrl !== relayUrl || cfg.pairing.secure !== secure) {
    const p = await createPair(relayUrl, { secure, bridgePub: cfg.keys!.pub });
    cfg.pairing = { relayUrl, pair: p.pair, bridgeToken: p.bridgeToken, secure, mcpUrl: p.mcpUrl };
    saveConfig(cfg);
    showQr(p.link);
  } else if (!cfg.pairing.deviceName || cmd === "setup") {
    // setup always shows a code: the phone may have been reset or reinstalled
    showQr(await newCode(cfg.pairing, cfg.keys!.pub));
  }
  const pairing = cfg.pairing;
  if (!secure) log("End-to-end encryption is OFF for this LAN pairing (use --e2e once the phone app supports it).");

  const found = await detectAdapters(allAdapters(cfg.agents, workDir()));
  const adapters = found.filter((f) => f.ok).map((f) => f.adapter);
  const chars = loadCharacters(flags.characters ?? defaultCharactersDir());
  assignCharacters(adapters, chars);
  log(`agents: ${adapters.map((a) => a.name + (a.auth === "subscription" ? " (your plan)" : "")).join(", ")}`);
  if (adapters.length === 1) log("Only the Echo test agent is on. Link a subscription: `npx opencoms link claude` (or chatgpt, grok, copilot).");

  const crypto = new BodyCrypto(secure, pairing.pair, cfg.keys!.priv, pairing.devicePub);
  const bridge = new Bridge({
    relayUrl,
    pair: pairing.pair,
    token: pairing.bridgeToken,
    crypto,
    adapters,
    defaultAgent: flags.agent ?? cfg.defaultAgent ?? adapters.find((a) => a.id !== "echo")?.id,
    characterPrompt: (id) => chars.get(id)?.behavior,
    log,
    onDeviceJoined: ({ deviceName, devicePub }) => {
      const c = loadConfig();
      if (c.pairing) {
        c.pairing.deviceName = deviceName;
        if (devicePub) c.pairing.devicePub = devicePub;
        saveConfig(c);
      }
      log(`✓ Paired with ${deviceName}. Say something on your watch.`);
    },
  });
  bridge.link.setOnState((s) => log(s === "open" ? "connected to relay" : "relay connection lost, retrying…"));
  await bridge.start();
  log(`MCP connector URL: ${pairing.mcpUrl}`);
  console.log('Type "qr" + Enter to show a new pairing QR, "say <text>" to ping your wrist, Ctrl+C to quit.');

  const rl = createInterface({ input: process.stdin });
  rl.on("line", async (line) => {
    const l = line.trim();
    try {
      if (l === "qr") showQr(await newCode(pairing, cfg.keys!.pub));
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

async function sayOrAsk(cfg: BridgeConfig, kind: "say" | "ask", text: string) {
  const p = cfg.pairing;
  if (!p) throw new Error("Not paired yet. Run `npx opencoms` first.");
  if (!text) throw new Error(`Usage: npx opencoms ${kind} "text"`);
  const bridge = new Bridge({ relayUrl: p.relayUrl, pair: p.pair, token: p.bridgeToken, crypto: new BodyCrypto(p.secure, p.pair, cfg.keys!.priv, p.devicePub), adapters: [] });
  await bridge.start();
  if (kind === "say") {
    await bridge.say(text, flags.agent ?? "echo");
    console.log("sent");
  } else {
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
  const agents = await d.agents();
  let agent = flags.agent ?? agents.find((a) => a.id !== "echo")?.id ?? agents[0]?.id ?? "echo";
  console.log(`Agents: ${agents.map((a) => a.id).join(", ")}. Talking to ${agent}. Type "/agent <id>" to switch.`);
  d.onEnvelope((e: Envelope) => {
    if (e.type === "status") console.log(`  [${e.agent}] ${(e.body as StatusBody).state}${(e.body as StatusBody).note ? ": " + (e.body as StatusBody).note : ""}`);
    if (e.type === "msg.agent") {
      const b = e.body as AgentMsgBody;
      console.log(`\n${e.agent}: ${b.segments.map((s) => (s.emotion ? `(${s.emotion}) ` : "") + s.text).join(" ")}\n  notification: "${b.summary}"\n`);
    }
    if (e.type === "ask") {
      const b = e.body as AskBody;
      console.log(`\n? ${b.text}${b.options ? "  [" + b.options.join(" / ") + "]" : ""}  (answer with "/answer ${b.questionId} <choice>")\n`);
    }
  });
  const rl = createInterface({ input: process.stdin, prompt: "> " });
  rl.prompt();
  rl.on("line", async (line) => {
    const l = line.trim();
    if (l.startsWith("/agent ")) agent = l.slice(7).trim();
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
