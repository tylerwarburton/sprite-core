import type { Adapter } from "./types.js";
import { grok, openClaw, openRouter } from "./openai-compat.js";
import { ClaudeCodeAdapter } from "./claude-code.js";
import { CodexAdapter } from "./codex.js";
import { FakeAdapter } from "./fake.js";

export * from "./types.js";
export * from "./openai-compat.js";
export { ClaudeCodeAdapter } from "./claude-code.js";
export { CodexAdapter } from "./codex.js";
export { FakeAdapter } from "./fake.js";

export interface AgentConfig {
  openrouter?: { apiKey?: string; model?: string };
  grok?: { apiKey?: string; model?: string };
  openclaw?: { url?: string; token?: string; agent?: string };
  claudeCode?: { cwd?: string };
  codex?: { cwd?: string };
  /** include the built-in echo agent (always works, handy for first pairing) */
  echo?: boolean;
}

/** All adapters in priority order (SPEC: OpenRouter, OpenClaw, Claude Code, Codex, Grok). */
export function allAdapters(cfg: AgentConfig = {}, workDir?: string): Adapter[] {
  const list: Adapter[] = [
    openRouter(cfg.openrouter),
    openClaw(cfg.openclaw),
    new ClaudeCodeAdapter({ cwd: cfg.claudeCode?.cwd ?? workDir }),
    new CodexAdapter({ cwd: cfg.codex?.cwd ?? workDir }),
    grok(cfg.grok),
  ];
  if (cfg.echo !== false) list.push(new FakeAdapter("echo"));
  return list;
}

export async function detectAdapters(list: Adapter[]): Promise<{ adapter: Adapter; ok: boolean }[]> {
  return Promise.all(list.map(async (adapter) => ({ adapter, ok: await adapter.available().catch(() => false) })));
}
