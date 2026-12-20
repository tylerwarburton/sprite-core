import { spawn } from "node:child_process";
import { access } from "node:fs/promises";
import { constants } from "node:fs";
import { delimiter, join } from "node:path";

export async function onPath(cmd: string): Promise<boolean> {
  const exts = process.platform === "win32" ? (process.env.PATHEXT ?? ".EXE;.CMD").split(";") : [""];
  for (const dir of (process.env.PATH ?? "").split(delimiter)) {
    for (const ext of exts) {
      try {
        await access(join(dir, cmd + ext), constants.X_OK);
        return true;
      } catch {}
    }
  }
  return false;
}

export interface RunResult { code: number; stdout: string; stderr: string }

/** Run a CLI with no shell, stdin closed, line callback for stdout, and a timeout. */
export function run(cmd: string, args: string[], o: { cwd?: string; timeoutMs?: number; signal?: AbortSignal; onLine?: (l: string) => void } = {}): Promise<RunResult> {
  return new Promise((resolve, reject) => {
    const child = spawn(cmd, args, { cwd: o.cwd, stdio: ["ignore", "pipe", "pipe"], shell: process.platform === "win32" });
    let stdout = "";
    let stderr = "";
    let buf = "";
    const timer = setTimeout(() => child.kill("SIGTERM"), o.timeoutMs ?? 600_000);
    o.signal?.addEventListener("abort", () => child.kill("SIGTERM"));
    child.stdout.on("data", (d: Buffer) => {
      const s = d.toString();
      stdout += s;
      if (o.onLine) {
        buf += s;
        let i;
        while ((i = buf.indexOf("\n")) >= 0) {
          o.onLine(buf.slice(0, i));
          buf = buf.slice(i + 1);
        }
      }
    });
    child.stderr.on("data", (d: Buffer) => (stderr += d.toString()));
    child.on("error", (e) => {
      clearTimeout(timer);
      reject(e);
    });
    child.on("close", (code) => {
      clearTimeout(timer);
      if (o.onLine && buf) o.onLine(buf);
      resolve({ code: code ?? -1, stdout, stderr });
    });
  });
}
