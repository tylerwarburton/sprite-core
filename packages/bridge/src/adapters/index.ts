import type { Adapter } from "./types.js";
import { grok, openClaw, openRouter } from "./openai-compat.js";
import { ClaudeCodeAdapter } from "./claude-code.js";
import { CodexAdapter } from "./codex.js";
import { FakeAdapter } from "./fake.js";
import { ChatGptAdapter } from "./chatgpt.js";
import { CopilotAdapter, GrokBuildAdapter } from "./cli-agents.js";
import { ACCOUNTS } from "../accounts/index.js";

export * from "./types.js";
export * from "./openai-compat.js";
export { ClaudeCodeAdapter } from "./claude-code.js";
export { CodexAdapter } from "./codex.js";
export { FakeAdapter } from "./fake.js";
export { ChatGptAdapter, readResponseStream } from "./chatgpt.js";
export { CopilotAdapter, GrokBuildAdapter } from "./cli-agents.js";

export interface AgentConfig {
  openrouter?: { apiKey?: string; model?: string };
  grok?: { apiKey?: string; model?: string };
  /** names: what to call its agents, by OpenClaw agent id */
  openclaw?: { url?: string; token?: string; agent?: string; names?: Record<string, string> };
  claudeCode?: { cwd?: string };
  codex?: { cwd?: string; effort?: string };
  chatgpt?: { model?: string };
  grokBuild?: { cwd?: string; model?: string };
  copilot?: { cwd?: string };
  /** include the built-in echo agent (always works, handy for first pairing) */
  echo?: boolean;
}

/**
 * All adapters in priority order: the person's own subscriptions first
 * (Claude, ChatGPT, Codex, Grok, Copilot), then local agents, then API keys.
 */
export function allAdapters(cfg: AgentConfig = {}, workDir?: string, filesDir?: string): Adapter[] {
  const list: Adapter[] = [
    new ClaudeCodeAdapter({ cwd: cfg.claudeCode?.cwd ?? workDir, filesDir }),
    new ChatGptAdapter({ model: cfg.chatgpt?.model }),
    new CodexAdapter({ cwd: cfg.codex?.cwd ?? workDir, effort: cfg.codex?.effort }),
    new GrokBuildAdapter({ cwd: cfg.grokBuild?.cwd ?? workDir, model: cfg.grokBuild?.model }),
    new CopilotAdapter({ cwd: cfg.copilot?.cwd ?? workDir }),
    openClaw(cfg.openclaw),
    openRouter(cfg.openrouter),
    grok(cfg.grok),
  ];
  if (cfg.echo !== false) list.push(new FakeAdapter("echo"));
  return list;
}

export async function detectAdapters(list: Adapter[]): Promise<{ adapter: Adapter; ok: boolean }[]> {
  return Promise.all(list.map(async (adapter) => ({ adapter, ok: await adapter.available().catch(() => false) })));
}

/**
 * The agents to offer right now: found on this computer, not unlinked by the
 * person, and signed in (a CLI that's only installed can't answer). Where the
 * CLI can't say, it counts once it has answered a test message, which is what
 * linking it does.
 */
export async function linkedAdapters(list: Adapter[], choices: Record<string, "on" | "off"> = {}): Promise<Adapter[]> {
  const found = (await detectAdapters(list)).filter((f) => f.ok).map((f) => f.adapter);
  const keep = await Promise.all(
    found.map(async (a) => {
      const account = ACCOUNTS.find((x) => x.planLink && x.agents.includes(a.id));
      if (!account) return true;
      if (choices[account.id] === "off") return false;
      const s = await account.status().catch(() => undefined);
      if (s?.unchecked) return choices[account.id] === "on";
      return !s?.signedOut;
    }),
  );
  return found.filter((_, i) => keep[i]).flatMap((a) => [a, ...(a.siblings?.() ?? [])]);
}
