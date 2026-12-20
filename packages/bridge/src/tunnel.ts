import { spawn, type ChildProcess } from "node:child_process";

/**
 * Free public HTTPS for a relay running on this computer, via a Cloudflare
 * quick tunnel (`cloudflared tunnel --url ...`, no account needed). The URL
 * changes every run, so pairings made through it last until the bridge stops.
 */
export function startQuickTunnel(localUrl: string, o: { bin?: string; timeoutMs?: number } = {}): Promise<{ url: string; child: ChildProcess }> {
  return new Promise((resolve, reject) => {
    const child = spawn(o.bin ?? "cloudflared", ["tunnel", "--no-autoupdate", "--url", localUrl], { stdio: ["ignore", "pipe", "pipe"] });
    const timer = setTimeout(() => {
      child.kill();
      reject(new Error("cloudflared did not print a tunnel URL in time"));
    }, o.timeoutMs ?? 30_000);
    const scan = (d: Buffer) => {
      const m = d.toString().match(/https:\/\/[a-z0-9-]+\.trycloudflare\.com/);
      if (m) {
        clearTimeout(timer);
        resolve({ url: m[0], child });
      }
    };
    child.stdout.on("data", scan);
    child.stderr.on("data", scan);
    child.on("error", (e) => {
      clearTimeout(timer);
      reject(new Error(`could not start cloudflared (${e.message}). Install it: https://developers.cloudflare.com/cloudflare-one/connections/connect-networks/downloads/`));
    });
    child.on("exit", (code) => {
      clearTimeout(timer);
      reject(new Error(`cloudflared exited (${code})`));
    });
  });
}
