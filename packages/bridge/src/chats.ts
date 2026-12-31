import { existsSync, readFileSync } from "node:fs";
import { ulid } from "@opencoms/relay";
import { writeWhole } from "./config.js";

const WHO = "(?:claude(?: code)?|chat ?gpt|codex|grok|gemini|copilot|open ?claw|hermes|open ?code|kimi|ollama)";
const HELLO = `(?:(?:hey|hi|hello|ok|okay|alright|so|well|now|please|um|uh) )*(?:${WHO} )?`;
const ASK = "(?:(?:can|could|would|will) (?:you|we) |lets |i (?:want|need|would like) (?:you )?to |id like (?:you )?to )?(?:(?:please|just) )*";
const START = "(?:(?:start|begin|open)(?: up)? (?:a |the )?(?:brand new|new|fresh) (?:chat|conversation)|(?:clear|reset) (?:(?:the|this|our|your|my) )?(?:chat|conversation)|(?:a )?new (?:chat|conversation))";
const END = `(?: (?:with (?:me|you|${WHO})|here|now|please|for me|thanks|thank you))*`;
const NEW_CHAT = new RegExp(`^${HELLO}${ASK}${START}${END}$`);

/**
 * The person asks for a new chat and says nothing else. A sentence that only
 * mentions one is for the agent. The phone has the same words (NewChat.kt), and
 * both are tested with new-chat.json in packages/protocol/fixtures.
 */
export function wantsNewChat(said: string): boolean {
  if (said.length > 100) return false;
  return NEW_CHAT.test(said.toLowerCase().replace(/['’]/g, "").replace(/[^\p{L}\p{N}]+/gu, " ").trim());
}

/**
 * Which conversation each agent is in, once the person started a new one. Kept
 * on disk, by id only: OpenClaw and Hermes keep the old conversation under its
 * id, so after a restart they would go on with it.
 */
export class Chats {
  private now = new Map<string, string>();

  constructor(private file?: string, private log: (m: string) => void = () => {}) {
    if (!file || !existsSync(file)) return;
    try {
      this.now = new Map(Object.entries(JSON.parse(readFileSync(file, "utf8"))));
    } catch (e) {
      log(`couldn't read ${file}: ${(e as Error).message}`);
    }
  }

  current(agent: string | undefined): string | undefined {
    return agent === undefined ? undefined : this.now.get(agent);
  }

  start(agent: string): string {
    const thread = "t_" + ulid();
    this.now.set(agent, thread);
    if (this.file) {
      try {
        writeWhole(this.file, JSON.stringify(Object.fromEntries(this.now)));
      } catch (e) {
        this.log(`couldn't save ${this.file}: ${(e as Error).message}`);
      }
    }
    return thread;
  }
}
