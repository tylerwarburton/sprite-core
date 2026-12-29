import type { Adapter } from "./types.js";
import { grok, OpenAICompatAdapter, openClaw, openRouter } from "./openai-compat.js";
import { ClaudeCodeAdapter } from "./claude-code.js";
import { CodexAdapter } from "./codex.js";
import { FakeAdapter } from "./fake.js";
import { ChatGptAdapter } from "./chatgpt.js";
import { CopilotAdapter, GrokBuildAdapter } from "./cli-agents.js";
import { GeminiAdapter, KimiCodeAdapter, OpenCodeAdapter } from "./acp-agents.js";
import { HermesAdapter } from "./hermes.js";
import { Microsoft365Adapter } from "./microsoft365.js";
import { CopilotStudioAdapter } from "./copilot-studio.js";
import { ACCOUNTS } from "../accounts/index.js";
import { CHAT_MODELS, isLocalAgent, LOCAL_AGENTS, localAddress, type LocalAgent } from "../accounts/local.js";

export * from "./types.js";
export * from "./openai-compat.js";
export { ClaudeCodeAdapter } from "./claude-code.js";
export { CodexAdapter } from "./codex.js";
export { FakeAdapter } from "./fake.js";
export { ChatGptAdapter, readResponseStream } from "./chatgpt.js";
export { HermesAdapter } from "./hermes.js";
export { Microsoft365Adapter } from "./microsoft365.js";
export { CopilotStudioAdapter } from "./copilot-studio.js";
export { CopilotAdapter, GrokBuildAdapter } from "./cli-agents.js";
export { GeminiAdapter, KimiCodeAdapter, OpenCodeAdapter } from "./acp-agents.js";

export interface AgentConfig {
  openrouter?: { apiKey?: string; model?: string };
  grok?: { apiKey?: string; model?: string };
  /** names: what to call its agents, by OpenClaw agent id */
  openclaw?: { url?: string; token?: string; agent?: string; names?: Record<string, string> };
  hermes?: { url?: string; apiKey?: string };
  ollama?: { url?: string };
  lmstudio?: { url?: string; apiKey?: string };
  claudeCode?: { cwd?: string };
  codex?: { cwd?: string; effort?: string };
  chatgpt?: { model?: string };
  grokBuild?: { cwd?: string; model?: string };
  copilot?: { cwd?: string };
  opencode?: { cwd?: string };
  kimi?: { cwd?: string };
  gemini?: { cwd?: string };
  /** an app registration of your own at Microsoft, instead of the one that comes with OpenComs */
  microsoft365?: { clientId?: string; tenant?: string };
  /** one agent built in Copilot Studio (url: its connection string) and the app registration to sign in with, in the same organization */
  copilotStudio?: { url?: string; clientId?: string; tenant?: string };
  /** include the built-in echo agent (always works, handy for first pairing) */
  echo?: boolean;
}

/**
 * All adapters in priority order: the person's own subscriptions first
 * (Claude, ChatGPT, Codex, Grok, Copilot, OpenCode, Kimi Code, Microsoft 365, Copilot Studio), then local agents, then API keys.
 */
export function allAdapters(cfg: AgentConfig = {}, workDir?: string, filesDir?: string): Adapter[] {
  const list: Adapter[] = [
    new ClaudeCodeAdapter({ cwd: cfg.claudeCode?.cwd ?? workDir, filesDir }),
    new ChatGptAdapter({ model: cfg.chatgpt?.model }),
    new CodexAdapter({ cwd: cfg.codex?.cwd ?? workDir, effort: cfg.codex?.effort }),
    new GrokBuildAdapter({ cwd: cfg.grokBuild?.cwd ?? workDir, model: cfg.grokBuild?.model }),
    new CopilotAdapter({ cwd: cfg.copilot?.cwd ?? workDir }),
    new OpenCodeAdapter({ cwd: cfg.opencode?.cwd ?? workDir }),
    new KimiCodeAdapter({ cwd: cfg.kimi?.cwd ?? workDir }),
    new GeminiAdapter({ cwd: cfg.gemini?.cwd ?? workDir }),
    new Microsoft365Adapter(),
    new CopilotStudioAdapter(),
    ...LOCAL_AGENTS.map((id) => localAdapter(id, cfg)),
    openRouter(cfg.openrouter),
    grok(cfg.grok),
  ];
  if (cfg.echo !== false) list.push(new FakeAdapter("echo"));
  return list;
}

const madeFor = new WeakMap<Adapter, string>();

function localAdapter(id: LocalAgent, cfg: AgentConfig): Adapter {
  const at = localAddress(id, cfg);
  const common = { id, kind: id, auth: "local" as const, local: true, baseUrl: `${at.url}/v1`, apiKey: at.key };
  const a: Adapter =
    id === "openclaw" ? openClaw({ ...cfg.openclaw, ...(at.optIn ? { url: at.url, token: at.key } : {}) })
    // A task answers only when it's done, as with OpenClaw.
    : id === "hermes" ? new HermesAdapter({ ...common, name: "Hermes", takes: ["image"], timeoutMs: 59 * 60_000 })
    // The first answer waits until the model is loaded.
    : new OpenAICompatAdapter({ ...common, name: id === "ollama" ? "Ollama" : "LM Studio", choose: CHAT_MODELS, timeoutMs: 10 * 60_000 });
  if (at.optIn) a.optIn = true;
  madeFor.set(a, JSON.stringify(at));
  return a;
}

/** Look again where the local agents are, since they can be installed or set up while this runs. One that didn't move stays the same object. */
export function lookAgain(list: Adapter[], cfg: AgentConfig = {}): void {
  list.forEach((a, i) => {
    if (madeFor.has(a) && isLocalAgent(a.id) && madeFor.get(a) !== JSON.stringify(localAddress(a.id, cfg))) list[i] = localAdapter(a.id, cfg);
  });
}

export async function detectAdapters(list: Adapter[]): Promise<{ adapter: Adapter; ok: boolean }[]> {
  return Promise.all(list.map(async (adapter) => ({ adapter, ok: await adapter.available().catch(() => false) })));
}

/**
 * The agents to offer right now: found on this computer, not unlinked by the
 * person, and signed in (a CLI that's only installed can't answer). Where the
 * CLI can't say, it counts once it has answered a test message, which is what
 * linking it does. A local agent that was linked stays, running or not, so
 * starting it is all it takes.
 */
export async function linkedAdapters(list: Adapter[], choices: Record<string, "on" | "off"> = {}): Promise<Adapter[]> {
  const accountOf = (a: Adapter) => ACCOUNTS.find((x) => (x.planLink || x.local) && x.agents.includes(a.id));
  const found = (await detectAdapters(list)).filter((f) => f.ok || (accountOf(f.adapter)?.local && choices[f.adapter.id] === "on")).map((f) => f.adapter);
  const keep = await Promise.all(
    found.map(async (a) => {
      const account = accountOf(a);
      if (!account) return true;
      if (choices[account.id] === "off") return false;
      if (account.local) return !a.optIn || choices[account.id] === "on";
      const s = await account.status().catch(() => undefined);
      if (s?.unchecked) return choices[account.id] === "on";
      return !s?.signedOut;
    }),
  );
  return found.filter((_, i) => keep[i]).flatMap((a) => [a, ...(a.siblings?.() ?? [])]);
}
