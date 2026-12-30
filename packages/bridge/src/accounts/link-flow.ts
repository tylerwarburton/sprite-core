import { createInterface } from "node:readline/promises";
import { ACCOUNTS, accountById, runInteractive, type Account } from "./index.js";
import { signInWithChatGpt } from "./chatgpt-auth.js";
import { MICROSOFT } from "./microsoft-auth.js";
import { allAdapters } from "../adapters/index.js";
import { loadConfig } from "../config.js";
import { onPath } from "../adapters/spawn.js";
import type { AgentConfig, Choice } from "../adapters/index.js";

const say = (m = "") => console.log(m);

async function confirm(q: string, yes: boolean): Promise<boolean> {
  if (yes || !process.stdin.isTTY) return true;
  const rl = createInterface({ input: process.stdin, output: process.stdout });
  const a = (await rl.question(`${q} [Y/n] `)).trim().toLowerCase();
  rl.close();
  return a === "" || a.startsWith("y");
}

/** `npx opencoms accounts`: which subscriptions are linked on this computer. */
export async function showAccounts() {
  say("Your AI accounts on this computer\n");
  const choices = loadConfig().accounts ?? {};
  for (const a of ACCOUNTS) {
    const s = await a.status();
    if (a.local) {
      const on = choices[a.id] === "on" || (s.linked && choices[a.id] !== "off");
      say(`${on ? "✓" : s.installed ? "?" : "·"} ${a.name.padEnd(17)} ${s.installed ? (on || s.problem ? s.detail : `${s.detail}, not linked`) : s.runs ? "not answering" : "not found on this computer"}`);
      continue;
    }
    const mark = s.linked ? "✓" : !a.planLink ? "×" : s.installed ? "?" : "·";
    say(`${mark} ${a.name.padEnd(17)} ${s.detail}`);
  }
  say("\nLink one in the phone app, or with: npx opencoms link <name>   (? = there, but not linked or not checked; × = can't use the plan, see `npx opencoms link <name>`)");
}

/** A model on the person's own computer may have to be loaded first. */
const TEST_MS = 3 * 60_000;

/** Send one short message through the agent so we know the plan really works. Returns what went wrong, or null. */
export async function testAgent(agentId: string, cfg: AgentConfig, workDir: string, signal?: AbortSignal, onReply: (reply: string) => void = () => {}, choice?: Choice): Promise<string | null> {
  const a = allAdapters(cfg, workDir).find((x) => x.id === agentId);
  if (!a || !(await a.available())) return "It isn't ready on this computer yet.";
  if (choice) a.choice = () => choice;
  const limit = AbortSignal.timeout(TEST_MS);
  try {
    const reply = await a.send(
      { text: "Reply with exactly: Linked to OpenComs.", thread: `link-test-${Date.now()}`, history: [], system: "You are being connected to the user's smartwatch. Keep replies very short.", signal: signal ? AbortSignal.any([signal, limit]) : limit },
      () => {},
    );
    onReply(reply.trim().slice(0, 80));
    return null;
  } catch (e) {
    const why = (e as Error).message;
    return limit.aborted && !signal?.aborted && why === "cancelled" ? `${a.name} didn't answer within ${TEST_MS / 60_000} minutes.` : why;
  } finally {
    a.close?.();
  }
}

async function showTest(agentId: string, cfg: AgentConfig, workDir: string, quiet = false): Promise<boolean> {
  process.stdout.write("Testing… ");
  const problem = await testAgent(agentId, cfg, workDir, undefined, (r) => say(`✓ "${r}"`));
  if (problem) say(quiet ? "not yet." : `✗ ${problem}`);
  return !problem;
}

/** Install the vendor's official CLI if needed, then make sure it's signed in. */
async function linkCli(a: Account, agent: string, o: { yes: boolean; cfg: AgentConfig; workDir: string }): Promise<boolean> {
  if (a.bin && !(await onPath(a.bin))) {
    const step = a.install?.();
    if (!step) {
      say(`${a.name} needs its official CLI (\`${a.bin}\`), and there's no one-line install for this system yet.`);
      return false;
    }
    say(`Step 1 of 3: install ${a.name}'s official CLI.\n  ${step.display}`);
    if (!(await confirm("Run this now?", o.yes))) return false;
    const code = await runInteractive(step);
    if (code !== 0 || !(await onPath(a.bin))) {
      say(`Install didn't finish (exit ${code}). Run the command above yourself, open a new terminal, then run this again.`);
      return false;
    }
  } else if (a.bin) {
    say(`Step 1 of 3: ${a.bin} is already installed ✓`);
  }
  const s = await a.status();
  const signedInWithPlan = (s.linked || s.signedIn) && !/API key/i.test(s.detail);
  if (signedInWithPlan) {
    say(`Step 2 of 3: already ${s.detail} ✓`);
  } else {
    // Some CLIs have no status command: a test message tells us if sign-in is needed.
    if (s.installed && /installed \(/.test(s.detail)) {
      say("Step 2 of 3: checking whether you're already signed in…");
      if (await showTest(agent, o.cfg, o.workDir, true)) return true;
    }
    if (!a.login) return false;
    say(`Step 2 of 3: sign in with your ${a.plans} account. Your browser opens on ${a.name}'s own sign-in page.\n  ${a.login.display}`);
    if (!(await confirm("Sign in now?", o.yes))) return false;
    const code = await runInteractive(a.login);
    if (code !== 0) {
      say(`Sign-in didn't finish (exit ${code}). Run \`${a.login.display}\` yourself, then \`npx opencoms link ${a.id}\` again.`);
      return false;
    }
  }
  say("Step 3 of 3:");
  return showTest(agent, o.cfg, o.workDir);
}

/** `npx opencoms link <vendor>`: connect the person's own subscription. */
export async function linkAccount(id: string, o: { yes?: boolean; codex?: boolean; cfg: AgentConfig; workDir: string }): Promise<boolean> {
  const a = accountById(id);
  if (!a) {
    say(`Unknown account "${id}". Choose one of: ${ACCOUNTS.map((x) => x.id).join(", ")}`);
    return false;
  }
  say(`\n— ${a.name} (${a.plans}) —\n${a.how}\n`);
  if (a.local) {
    const { problem } = await a.status();
    if (problem) say(`✗ ${problem}`);
    const ok = !problem && (await showTest(a.agents[0]!, o.cfg, o.workDir));
    if (ok) say(`\n${a.name} is linked. It shows up on your watch the next time \`npx opencoms\` runs.`);
    return ok;
  }
  if (!a.planLink) {
    if (a.why) say(`Can't link a ${a.plans} plan: ${a.why}`);
    return false;
  }
  const yes = !!o.yes;
  const opts = { yes, cfg: o.cfg, workDir: o.workDir };
  let ok: boolean;
  if (a.id === "chatgpt" && !o.codex) {
    say("Step 1 of 2: sign in with ChatGPT and allow OpenComs to use your plan.");
    try {
      const c = await signInWithChatGpt({ log: say });
      say(`Signed in${c.email ? ` as ${c.email}` : ""} ✓`);
    } catch (e) {
      say(`✗ ${(e as Error).message}`);
      return false;
    }
    say("Step 2 of 2:");
    ok = await showTest("chatgpt", o.cfg, o.workDir);
  } else if (MICROSOFT[a.id]) {
    if (a.ready?.() === false) {
      say(`✗ ${(await a.status()).detail}`);
      return false;
    }
    say("Step 1 of 2: sign in with your work or school account.");
    try {
      await MICROSOFT[a.id]!.signIn({ log: say });
    } catch (e) {
      say(`✗ ${(e as Error).message}`);
      return false;
    }
    say("Step 2 of 2:");
    ok = await showTest(a.agents[0]!, o.cfg, o.workDir);
  } else if (a.id === "chatgpt") {
    const codex: Account = {
      ...a,
      name: "Codex",
      bin: "codex",
      install: () => ({ display: "npm install -g @openai/codex", cmd: "npm", args: ["install", "-g", "@openai/codex"] }),
      login: { display: "codex login", cmd: "codex", args: ["login"] },
      status: async () => ({ linked: false, installed: await onPath("codex"), detail: "installed (sign-in is checked when you link)" }),
    };
    ok = await linkCli(codex, "codex", opts);
  } else {
    ok = await linkCli(a, a.agents[0]!, opts);
  }
  if (ok) say(`\n${a.name} is linked. It shows up on your watch the next time \`npx opencoms\` runs.`);
  return ok;
}
