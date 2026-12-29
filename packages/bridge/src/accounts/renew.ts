import { CodexServer } from "../adapters/codex-server.js";
import { onPath } from "../adapters/spawn.js";
import { saysSignedOut } from "../sign-ins.js";
import { chatGptAccessToken, chatGptLinked } from "./chatgpt-auth.js";

/**
 * Have the vendor renew a sign-in nobody used for a while, which also shows whether it still takes it: true or false,
 * undefined when that can't be said. Only for the two whose own status command doesn't ask the vendor: `codex login
 * status` reads a file, and the ChatGPT sign-in is ours. The others renew themselves when they are asked for their status.
 */
export async function renewSignIn(vendor: string): Promise<boolean | undefined> {
  if (vendor !== "chatgpt") return undefined;
  if (chatGptLinked()) return answer(chatGptAccessToken());
  if (!(await onPath("codex"))) return undefined;
  return codexSignedIn();
}

export async function codexSignedIn(bin = "codex", timeoutMs = 60_000): Promise<boolean | undefined> {
  const server = new CodexServer(bin, undefined, () => {}, () => {});
  const timer = setTimeout(() => server.close(), timeoutMs);
  try {
    await server.ready;
    // The request OpenAI's own apps make: https://learn.chatgpt.com/docs/app-server
    const r = (await server.request("account/read", { refreshToken: true })) as { account?: unknown; requiresOpenaiAuth?: boolean };
    return r.account ? true : r.requiresOpenaiAuth ? false : undefined;
  } catch (e) {
    return saysSignedOut((e as Error).message) ? false : undefined;
  } finally {
    clearTimeout(timer);
    server.close();
  }
}

const answer = (p: Promise<unknown>) => p.then(() => true, (e: Error) => (saysSignedOut(e.message) ? false : undefined));
