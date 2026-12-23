import { fileURLToPath } from "node:url";
import type { FromLauncher, ToLauncher } from "./launcher.js";

/** The running bridge's side of the launcher (launcher.ts). */
export interface LauncherLink {
  init: FromLauncher;
  ready(): void;
  /** hands over and ends this process */
  restart(version: string, memory: unknown, retry: boolean): void;
}

/** Only copies that npm installed update themselves. One in a source checkout runs what is in the checkout. */
export function canUpdate(url: string): boolean {
  return /[\\/]node_modules[\\/]opencoms[\\/]/.test(fileURLToPath(url));
}

/** null when nothing launched this process. */
export async function connectLauncher(waitMs = 5_000): Promise<LauncherLink | null> {
  if (!process.send) return null;
  const tell = (m: ToLauncher, then?: () => void) => process.send!(m, undefined, undefined, () => then?.());
  const init = await new Promise<FromLauncher | null>((resolve) => {
    const timer = setTimeout(() => resolve(null), waitMs);
    process.on("message", (m: FromLauncher) => {
      if (m?.t !== "init") return;
      clearTimeout(timer);
      resolve(m);
    });
    // The window was closed or the launcher was stopped: don't stay behind unseen.
    process.on("disconnect", () => process.exit(0));
    tell({ t: "hello" });
  });
  return init && {
    init,
    ready: () => tell({ t: "ready" }),
    restart: (version, memory, retry) => tell({ t: "restart", version, memory, retry }, () => process.exit(0)),
  };
}
