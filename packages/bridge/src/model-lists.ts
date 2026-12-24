import type { ModelInfo } from "./adapters/types.js";
import { onPath, start } from "./adapters/spawn.js";
import { model, recommend } from "./models.js";
import { askCopilotModels } from "./usage.js";

/** The models this Copilot plan allows. Fails when GitHub doesn't let the account use Copilot CLI. */
export async function copilotModels(bin?: string): Promise<ModelInfo[]> {
  const list = await askCopilotModels(bin);
  if (!Array.isArray(list)) return [];
  const usable = list.filter((m) => !m?.policy?.state || m.policy.state === "enabled").flatMap((m) => model(m?.id, m?.name, undefined, m?.supportedReasoningEfforts));
  return recommend(usable, usable.some((m) => /sonnet/.test(m.id)) ? /sonnet/ : /-sol$/);
}

/**
 * Grok's own models, from the greeting its CLI gives an editor (ACP), which
 * needs no sign-in and sends nothing to a model. `grok models` prints only
 * names, not how long each can think. A Cursor account also gets other
 * vendors' models there; those are left out, because this agent is Grok.
 */
export async function askGrokModels(bin = "grok", timeoutMs = 15_000): Promise<ModelInfo[]> {
  if (!(await onPath(bin))) return [];
  const child = start(bin, ["agent", "--no-leader", "stdio"]);
  try {
    const state = await new Promise<any>((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error("no answer")), timeoutMs);
      const stop = (e: Error) => (clearTimeout(timer), reject(e));
      let buf = "";
      child.stdout.setEncoding("utf8").on("data", (d: string) => {
        buf += d;
        let i;
        while ((i = buf.indexOf("\n")) >= 0) {
          const line = buf.slice(0, i);
          buf = buf.slice(i + 1);
          let m: any;
          try {
            m = JSON.parse(line);
          } catch {
            continue;
          }
          if (m.id !== 1 || m.method) continue; // it also announces things nobody asked for
          clearTimeout(timer);
          resolve(m.result?._meta?.modelState);
        }
      });
      child.stderr.resume();
      child.stdin.on("error", () => {});
      child.on("error", stop);
      child.on("close", () => stop(new Error("grok stopped")));
      child.stdin.write(JSON.stringify({ jsonrpc: "2.0", id: 1, method: "initialize", params: { protocolVersion: 1, clientCapabilities: {}, clientInfo: { name: "opencoms", version: "0" } } }) + "\n");
    });
    const list: any[] = Array.isArray(state?.availableModels) ? state.availableModels : [];
    const own = list
      .filter((m) => /^(default$|grok-|composer-)/.test(m?.modelId ?? ""))
      .flatMap((m) => model(m.modelId, m.name, m.description, m._meta?.reasoningEfforts?.map((e: any) => e?.value ?? e?.id), m.modelId === state.currentModelId));
    // The newest is the largest. The one before it is the middle ground.
    return recommend(own, /^grok-[\d.]+$/, 1);
  } finally {
    child.stdin.end();
    child.kill();
  }
}
