import type { Adapter, AgentTurn } from "./types.js";

/** Deterministic agent for tests and demos: echoes with an emotion marker. */
export class FakeAdapter implements Adapter {
  kind = "mock";
  name: string;
  characterId: string;
  takes?: string[] = ["image", "video", "audio", "file"];
  localFiles?: { cwd: string };
  turns: AgentTurn[] = [];
  constructor(public id = "fake", private reply: (t: AgentTurn) => string | Promise<string> = (t) => `<<<happy>>>Got it: ${[t.text, ...(t.files ?? []).map((f) => f.name)].filter(Boolean).join(", ")}. <<<focused>>>Turn ${t.history.length / 2 + 1}.`, private delayMs = 0) {
    this.name = id === "fake" ? "Echo" : id;
    this.characterId = id;
  }
  async available() {
    return true;
  }
  async send(turn: AgentTurn, onStatus: (s: { state: "thinking" }) => void) {
    this.turns.push(turn);
    onStatus({ state: "thinking" });
    if (this.delayMs) await new Promise((r) => setTimeout(r, this.delayMs));
    return this.reply(turn);
  }
}
