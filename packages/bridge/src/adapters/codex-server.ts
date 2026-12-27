import type { ChildProcessWithoutNullStreams } from "node:child_process";
import { start } from "./spawn.js";

/** The server stopped or never got going, so nothing is known about the request. */
export class ServerLost extends Error {}

export interface ServerEvent { method: string; params: any }
/** Codex asks for something and waits. The answer is its result; undefined is a no. */
export type OnRequest = (r: { id: number | string; method: string; params: any }) => Promise<object | undefined>;

/**
 * One running `codex app-server`: JSON lines over stdin and stdout, the same
 * interface OpenAI's own Codex apps use. It holds every conversation at once.
 * https://learn.chatgpt.com/docs/app-server
 */
export class CodexServer {
  dead = false;
  readonly ready: Promise<void>;
  private child: ChildProcessWithoutNullStreams;
  private nextId = 0;
  private waiting = new Map<number, { resolve: (r: any) => void; reject: (e: Error) => void }>();
  private buf = "";
  private stderr = "";

  constructor(bin: string, cwd: string | undefined, private onEvent: (e: ServerEvent) => void, private onLost: (e: ServerLost) => void, private onRequest: OnRequest = async () => undefined, args: string[] = []) {
    this.child = start(bin, ["app-server", ...args], { cwd });
    this.child.stdout.setEncoding("utf8").on("data", (d: string) => {
      this.buf += d;
      let i;
      while ((i = this.buf.indexOf("\n")) >= 0) {
        const line = this.buf.slice(0, i);
        this.buf = this.buf.slice(i + 1);
        this.onLine(line);
      }
    });
    this.child.stderr.setEncoding("utf8").on("data", (d: string) => (this.stderr = (this.stderr + d).slice(-2000)));
    this.child.stdin.on("error", () => {}); // the close handler reports it
    this.child.on("error", (e) => this.lost(e.message));
    this.child.on("close", (code) => this.lost(`exit ${code}: ${this.stderr.trim().slice(-300)}`));
    // An old or broken codex may never answer. Give up in time to use `codex exec` instead.
    const slow = setTimeout(() => this.kill("didn't start in 20s"), 20_000).unref();
    this.ready = this.request("initialize", { clientInfo: { name: "opencoms", title: "OpenComs", version: "0" }, capabilities: null }).then(() => {
      clearTimeout(slow);
      this.write({ method: "initialized" });
    });
    this.ready.catch(() => clearTimeout(slow));
  }

  request(method: string, params: unknown): Promise<any> {
    return new Promise((resolve, reject) => {
      if (this.dead) return reject(new ServerLost("Codex stopped"));
      const id = this.nextId++;
      this.waiting.set(id, { resolve, reject });
      this.write({ id, method, params });
    });
  }

  /** Closing stdin lets codex save its conversations and exit by itself. */
  close() {
    this.child.stdin.end();
    this.lost("closed");
  }

  private kill(why: string) {
    this.child.kill("SIGTERM");
    this.lost(why);
  }

  private write(m: object) {
    if (this.child.stdin.writable) this.child.stdin.write(JSON.stringify(m) + "\n");
  }

  private lost(why: string) {
    if (this.dead) return;
    this.dead = true;
    const e = new ServerLost(`Codex stopped (${why})`);
    for (const w of this.waiting.values()) w.reject(e);
    this.waiting.clear();
    this.onLost(e);
  }

  private onLine(line: string) {
    let m: any;
    try {
      m = JSON.parse(line);
    } catch {
      return;
    }
    if (m.method && m.id !== undefined) return void this.answer(m);
    if (m.method) return this.onEvent(m);
    const w = this.waiting.get(m.id);
    this.waiting.delete(m.id);
    if (m.error) w?.reject(new Error(String(m.error.message ?? "failed")));
    else w?.resolve(m.result);
  }

  private async answer(m: { id: number | string; method: string; params: any }) {
    const result = await this.onRequest(m).catch(() => undefined);
    if (result) this.write({ id: m.id, result });
    else this.refuse(m);
  }

  /** Nobody could or would allow it. */
  private refuse(m: { id: number | string; method: string }) {
    if (/^item\/(commandExecution|fileChange)\/requestApproval$/.test(m.method)) return this.write({ id: m.id, result: { decision: "decline" } });
    if (m.method === "mcpServer/elicitation/request") return this.write({ id: m.id, result: { action: "decline", content: null, _meta: null } });
    if (m.method === "item/permissions/requestApproval") return this.write({ id: m.id, result: { permissions: {}, scope: "turn" } });
    this.write({ id: m.id, error: { code: -32601, message: "not supported by OpenComs" } });
  }
}
