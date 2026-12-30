import { spawn } from "node:child_process";
import { onPath, resolveLaunch, run } from "../adapters/spawn.js";
import { copilotAccount, grokAccount, type ToolAccount } from "../usage.js";
import { loadConfig } from "../config.js";
import { chatGptLinked } from "./chatgpt-auth.js";
import { copilotStudio, microsoft365, type MicrosoftSignIn } from "./microsoft-auth.js";
import { localStatus, type LocalAgent } from "./local.js";
import type { Place } from "./place.js";

export type VendorId = "claude" | "chatgpt" | "grok" | "copilot" | "opencode" | "kimi" | "microsoft365" | "copilot-studio" | "gemini" | "microsoft" | "openrouter" | LocalAgent;

export interface Step { display: string; cmd: string; args: string[] }

export interface AccountStatus {
  linked: boolean;
  installed?: boolean;
  detail: string;
  /** why it can't be used yet and what to do about it, for an agent that runs by itself */
  problem?: string;
  /** the vendor's own tool says nobody is signed in (not just "couldn't tell") */
  signedOut?: boolean;
  /** where an agent that runs by itself really is; left out when that isn't known */
  runs?: Place;
  /** installed, but only a test message can tell whether it answers: nobody knows if someone is signed in, or if their plan is enough */
  unchecked?: boolean;
  /** someone is signed in, which doesn't yet mean their plan may be used */
  signedIn?: boolean;
  /** who that is, and their plan. For the phone, never for a log */
  account?: string;
  plan?: string;
  /** the earliest the sign-in may end by itself, ms since 1970, where the vendor's tool says so */
  endsAt?: number;
}

export interface Account {
  id: VendorId;
  /** other names people type for it */
  aliases?: string[];
  name: string;
  /** which paid plans this links */
  plans: string;
  /** can OpenComs use the person's subscription for this vendor? */
  planLink: boolean;
  /** an agent that runs on this computer by itself: nothing to install or sign in, see local.ts */
  local?: true;
  /** how it works, one sentence */
  how: string;
  /** why a plan can't be linked, and what to do instead */
  why?: string;
  /** bridge agent id(s) this account turns on */
  agents: string[];
  bin?: string;
  install?: () => Step | undefined;
  login?: Step;
  /** sign-in the person can finish on any device, so on their phone: a page plus a code, or on linkHosts just the page */
  deviceLogin?: Step & { hosts: string[]; linkHosts?: string[] };
  /** what to add to the sign-in on this computer, for a tool that would guess wrong */
  loginArgs?: () => Promise<string[]>;
  /** its sign-in asks questions in a terminal, so the phone can only say what to run */
  signInThere?: true;
  /** before signing in with another account, for a tool that keeps only one */
  logout?: Step;
  /** the vendor's own tool, for the plans the usual sign-in doesn't take */
  anyPlan?: Account;
  /** false = this copy has no way to link it at all, whatever the person does */
  ready?: () => boolean;
  status(): Promise<AccountStatus>;
}

const win = process.platform === "win32";
const npmInstall = (pkg: string): Step => ({ display: `npm install -g ${pkg}`, cmd: "npm", args: ["install", "-g", pkg] });

async function cliStatus(bin: string, check?: () => Promise<Omit<AccountStatus, "installed">>): Promise<AccountStatus> {
  if (!(await onPath(bin))) return { linked: false, installed: false, detail: `\`${bin}\` isn't installed` };
  if (!check) return { linked: false, installed: true, unchecked: true, detail: "installed (sign-in is checked when you link)" };
  try {
    return { installed: true, ...(await check()) };
  } catch (e) {
    return { linked: false, installed: true, detail: (e as Error).message };
  }
}

/** A tool that knows who is signed in, but not whether the vendor lets that account use it: a test message shows that. */
async function toolStatus(bin: string, ask: () => Promise<ToolAccount | undefined>): Promise<AccountStatus> {
  const s = await cliStatus(bin);
  const a = s.installed ? await ask() : undefined;
  if (!a) return s; // an older tool: only a test message can tell
  if (!a.signedIn) return { linked: false, installed: true, signedOut: true, detail: "installed, not signed in" };
  const { account, plan } = a;
  return { linked: false, installed: true, unchecked: true, signedIn: true, detail: `signed in${plan ? ` (${plan} plan)` : ""}`, account, plan };
}

/** Anthropic ends a sign-in on a date set when it was made, up to 3 days earlier than it says. Using Claude doesn't move it. */
const CLAUDE_EARLY = 3 * 24 * 60 * 60_000;

async function microsoftStatus(m: MicrosoftSignIn, missing: string): Promise<AccountStatus> {
  if (!m.ready()) return { linked: false, detail: missing };
  const a = m.account();
  // Being signed in doesn't mean it may be used: a test message shows that.
  return a ? { linked: false, installed: true, unchecked: true, signedIn: true, detail: "signed in", ...(a.email ? { account: a.email } : {}) } : { linked: false, installed: true, signedOut: true, detail: "not signed in" };
}

/**
 * Kimi has two services with separate accounts and plans: kimi.com for mainland China and kimi.ai for everyone else.
 * On a computer that keeps UTC, as servers do, Kimi Code 2.9.1 takes the Chinese one. Versions without the choice are left alone.
 */
export async function kimiRegion(at: { timeZone: string; locale: string } = new Intl.DateTimeFormat().resolvedOptions(), help = async () => (await run("kimi", ["login", "--help"], { timeoutMs: 20_000 })).stdout): Promise<string[]> {
  if (/^Asia\/(Shanghai|Urumqi)$/.test(at.timeZone) || /^zh(-hans|-cn|$)/i.test(at.locale)) return [];
  return /--region/.test(await help().catch(() => "")) ? ["--region", "global"] : [];
}

/** Codex is in every ChatGPT plan, also Free and Go. https://help.openai.com/en/articles/11369540 */
const CODEX: Account = {
  id: "chatgpt",
  name: "Codex",
  plans: "ChatGPT",
  planLink: true,
  how: "OpenAI's own tool, signed in with your ChatGPT account.",
  agents: ["codex"],
  bin: "codex",
  install: () => npmInstall("@openai/codex"),
  login: { display: "codex login", cmd: "codex", args: ["login"] },
  deviceLogin: { display: "codex login --device-auth", cmd: "codex", args: ["login", "--device-auth"], hosts: ["auth.openai.com"] },
  status: () =>
    cliStatus("codex", async () => {
      const r = await run("codex", ["login", "status"], { timeoutMs: 20_000 }).catch(() => ({ code: 1, stdout: "", stderr: "" }));
      return r.code === 0 ? { linked: true, detail: (r.stdout || r.stderr).trim().split("\n")[0]! } : { linked: false, detail: "not signed in" };
    }),
};

export const ACCOUNTS: Account[] = [
  {
    id: "claude",
    aliases: ["anthropic"],
    name: "Claude",
    plans: "Claude Pro, Max or Team",
    planLink: true,
    how: "Runs Anthropic's own Claude Code on this computer, signed in with your Claude account. Anthropic allows this; OpenComs never sees your Claude login.",
    agents: ["claude-code"],
    bin: "claude",
    install: () => npmInstall("@anthropic-ai/claude-code"),
    login: { display: "claude auth login", cmd: "claude", args: ["auth", "login"] },
    status: () =>
      cliStatus("claude", async () => {
        const r = await run("claude", ["auth", "status", "--json"], { timeoutMs: 20_000 });
        const j = JSON.parse(r.stdout || "{}") as { loggedIn?: boolean; authMethod?: string; email?: string; subscriptionType?: string; loginExpiresAt?: string | null };
        if (!j.loggedIn) return { linked: false, signedOut: true, detail: "installed, not signed in" };
        const ends = Date.parse(j.loginExpiresAt ?? "");
        const viaKey = /api.?key|console/i.test(j.authMethod ?? "");
        return {
          linked: true,
          ...(ends && !viaKey ? { endsAt: ends - CLAUDE_EARLY } : {}),
          detail: viaKey
            ? `signed in with an API key (${j.authMethod}); run \`claude auth login\` to use your plan instead`
            : `signed in with your Claude account${j.subscriptionType ? ` (${j.subscriptionType})` : ""}`,
        };
      }),
  },
  {
    id: "chatgpt",
    aliases: ["openai"],
    name: "ChatGPT",
    plans: "ChatGPT Plus or Pro",
    anyPlan: CODEX,
    planLink: true,
    how: "Sign in with ChatGPT in your browser and allow OpenComs to use your plan. OpenAI offers this to open-source apps; messages count toward your ChatGPT usage, and you can cap or disconnect it in ChatGPT settings.",
    agents: ["chatgpt", "codex"],
    // Only for a Codex that was in use: OpenComs' own ChatGPT sign-in finishes on the computer. https://learn.chatgpt.com/docs/auth
    deviceLogin: CODEX.deviceLogin,
    status: async () => {
      if (chatGptLinked()) return { linked: true, detail: "signed in with ChatGPT (plan usage)" };
      const codex = await CODEX.status();
      return codex.linked ? { linked: true, detail: `Codex: ${codex.detail}` } : { linked: false, detail: "not signed in" };
    },
  },
  {
    id: "grok",
    aliases: ["xai"],
    name: "Grok",
    plans: "X Subscription, SuperGrok or Cursor",
    planLink: true,
    how: "Runs xAI's own Grok Build CLI on this computer, signed in with your Grok or Cursor account (xAI built it with a headless mode for scripts and bots).",
    agents: ["grok-build"],
    bin: "grok",
    // Both from https://docs.grok.com/build/overview
    install: () =>
      win
        ? { display: "irm https://x.ai/cli/unified/install.ps1 | iex", cmd: "powershell", args: ["-NoProfile", "-Command", "irm https://x.ai/cli/unified/install.ps1 | iex"] }
        : { display: "curl -fsSL https://x.ai/cli/unified/install.sh | bash", cmd: "bash", args: ["-c", "set -o pipefail; curl -fsSL https://x.ai/cli/unified/install.sh | bash"] },
    login: { display: "grok login", cmd: "grok", args: ["login"] },
    // grok 2 (Cursor became Grok Build) signs in on cursor.com with a link and no code; grok 1 shows a code on x.ai.
    deviceLogin: { display: "grok login --device-auth", cmd: "grok", args: ["login", "--device-auth"], hosts: ["x.ai", "grok.com"], linkHosts: ["cursor.com"] },
    logout: { display: "grok logout", cmd: "grok", args: ["logout"] },
    status: () => toolStatus("grok", grokAccount),
  },
  {
    id: "copilot",
    aliases: ["github"],
    name: "GitHub Copilot",
    plans: "GitHub Copilot Free, Pro or Pro+",
    planLink: true,
    how: "Runs GitHub's own Copilot CLI on this computer, signed in with your GitHub account. GitHub supports apps using your Copilot plan this way.",
    agents: ["copilot"],
    bin: "copilot",
    install: () => npmInstall("@github/copilot"),
    login: { display: "copilot login", cmd: "copilot", args: ["login"] },
    deviceLogin: { display: "copilot login --device-code", cmd: "copilot", args: ["login", "--device-code"], hosts: ["github.com"] },
    // `copilot login` adds the account and uses it from then on.
    status: () => toolStatus("copilot", copilotAccount),
  },
  {
    id: "opencode",
    name: "OpenCode",
    plans: "OpenCode Go, its free models, or what you set up in it",
    planLink: true,
    how: "Runs OpenCode on this computer, with the AI you set up in it. It starts with a free model, whose maker may learn from what you send.",
    agents: ["opencode"],
    bin: "opencode",
    install: () => npmInstall("opencode-ai"),
    login: { display: "opencode auth login", cmd: "opencode", args: ["auth", "login"] },
    signInThere: true,
    status: () => cliStatus("opencode"),
  },
  {
    id: "kimi",
    aliases: ["moonshot", "kimi-code"],
    name: "Kimi Code",
    plans: "Kimi membership",
    planLink: true,
    how: "Runs Moonshot's own Kimi Code on this computer, signed in with your Kimi account. Kimi allows this for your own, personal use.",
    agents: ["kimi"],
    bin: "kimi",
    install: () => npmInstall("@moonshot-ai/kimi-code"),
    login: { display: "kimi login", cmd: "kimi", args: ["login"] },
    deviceLogin: { display: "kimi login", cmd: "kimi", args: ["login"], hosts: ["kimi.com", "kimi.ai"] },
    loginArgs: kimiRegion,
    status: () => cliStatus("kimi"),
  },
  {
    id: "microsoft365",
    aliases: ["m365", "365"],
    name: "Microsoft 365 Copilot",
    plans: "work or school, with a Microsoft 365 Copilot license",
    planLink: true,
    how: "Sign in with your work or school account in your browser. OpenComs then asks Copilot through Microsoft's own Chat API (a preview). Your organization's admin may have to approve OpenComs first. Not tested with a real account yet.",
    agents: ["microsoft365"],
    ready: microsoft365.ready,
    status: () => microsoftStatus(microsoft365, "not available yet: OpenComs isn't registered with Microsoft"),
  },
  {
    id: "copilot-studio",
    aliases: ["copilotstudio"],
    name: "Copilot Studio",
    plans: "work or school, for an agent built in Copilot Studio",
    planLink: true,
    how: "Talks to one agent you or your company built in Copilot Studio, signed in as you. Microsoft bills its messages to the organization that owns the agent. Not tested with a real account yet.\nIt needs three things, once: the agent's connection string, and the client ID and tenant ID of an app registration in the same organization.\n  npx opencoms link copilot-studio --url \"<connection string>\" --client <client ID> --tenant <tenant ID>\nWhere to find them: https://github.com/tylerwarburton/sprite-core/blob/claude/project-thread-wgjjcl/docs/subscriptions.md#copilot-studio",
    agents: ["copilot-studio"],
    ready: copilotStudio.ready,
    status: () => microsoftStatus(copilotStudio, "no agent added yet"),
  },
  {
    id: "gemini",
    aliases: ["google"],
    name: "Gemini",
    plans: "Google AI Pro or Ultra, or its free use",
    planLink: true,
    how: "Runs Google's own Antigravity CLI on this computer, signed in with your Google account. Google's terms allow running it from another app, for personal accounts; OpenComs never sees your Google login. Unless you turn that off in its settings, Google may use what you send to improve it.",
    agents: ["gemini"],
    bin: "agy",
    // Google's words on this, with their date: docs/subscriptions.md, "Gemini". The installers: https://github.com/google-antigravity/antigravity-cli
    install: () =>
      win
        ? { display: "irm https://antigravity.google/cli/install.ps1 | iex", cmd: "powershell", args: ["-NoProfile", "-Command", "irm https://antigravity.google/cli/install.ps1 | iex"] }
        : { display: "curl -fsSL https://antigravity.google/cli/install.sh | bash", cmd: "bash", args: ["-c", "set -o pipefail; curl -fsSL https://antigravity.google/cli/install.sh | bash"] },
    // Its other way prints a page and waits for a code typed back in, which the phone can't do.
    login: { display: "agy login", cmd: "agy", args: ["login"] },
    status: () =>
      cliStatus("agy", async () => {
        const r = await run("agy", ["login", "--status"], { timeoutMs: 20_000 });
        // Being signed in doesn't mean there is any use left: a test message shows that.
        if (r.code === 0) return { linked: false, unchecked: true, signedIn: true, detail: "signed in with your Google account" };
        if (/not signed in/i.test(r.stdout + r.stderr)) return { linked: false, signedOut: true, detail: "installed, not signed in" };
        return { linked: false, unchecked: true, detail: "installed (sign-in is checked when you link)" };
      }),
  },
  {
    id: "microsoft",
    name: "Personal Copilot",
    plans: "personal Microsoft account",
    planLink: false,
    how: "Not available.",
    why: "Microsoft gives other apps no way to use a personal Copilot account. GitHub Copilot works, and has a free plan.",
    agents: [],
    status: async () => ({ linked: false, detail: "no public way to connect" }),
  },
  {
    id: "openrouter",
    name: "OpenRouter",
    plans: "OpenRouter credits",
    planLink: false,
    how: "API key (OPENROUTER_API_KEY), or one-tap OpenRouter sign-in in the phone app.",
    agents: ["openrouter"],
    status: async () => ({ linked: !!process.env.OPENROUTER_API_KEY, detail: process.env.OPENROUTER_API_KEY ? "OPENROUTER_API_KEY set" : "no key" }),
  },
  {
    id: "openclaw",
    name: "OpenClaw",
    plans: "whatever your OpenClaw uses",
    planLink: false,
    local: true,
    how: "Your own OpenClaw gateway, on this computer or another; it keeps using the accounts you set up in OpenClaw.",
    agents: ["openclaw"],
    status: () => localStatus("openclaw", loadConfig().agents),
  },
  {
    id: "hermes",
    name: "Hermes",
    plans: "whatever your Hermes uses",
    planLink: false,
    local: true,
    how: "Your own Hermes Agent, on this computer or another, through its API server.",
    agents: ["hermes"],
    status: () => localStatus("hermes", loadConfig().agents),
  },
  {
    id: "ollama",
    name: "Ollama",
    plans: "free, with models you run yourself",
    planLink: false,
    local: true,
    how: "The models you downloaded in Ollama, on this computer or another.",
    agents: ["ollama"],
    status: () => localStatus("ollama", loadConfig().agents),
  },
  {
    id: "lmstudio",
    aliases: ["lm-studio"],
    name: "LM Studio",
    plans: "free, with models you run yourself",
    planLink: false,
    local: true,
    how: "The models you downloaded in LM Studio, on this computer or another, through its server.",
    agents: ["lmstudio"],
    status: () => localStatus("lmstudio", loadConfig().agents),
  },
];

export const accountById = (id: string) => ACCOUNTS.find((a) => a.id === id || a.aliases?.includes(id));

/** Run a command attached to this terminal (for installs and browser sign-ins). */
export function runInteractive(s: Step): Promise<number> {
  return new Promise((resolve) => {
    const l = resolveLaunch(s.cmd, s.args);
    const child = spawn(l.file, l.args, { stdio: "inherit", windowsVerbatimArguments: l.verbatim });
    child.on("error", () => resolve(127));
    child.on("close", (code) => resolve(code ?? 1));
  });
}
