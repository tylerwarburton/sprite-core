import { chmodSync, writeFileSync } from "node:fs";
import { join } from "node:path";

/**
 * Puts a Node script with a #! line in [dir] as a command the bridge can start, and returns its path.
 * Windows can't start such a script, so there it gets the same kind of .cmd file npm makes.
 */
export function fakeCli(dir: string, name: string, script: string): string {
  const file = join(dir, `${name}.cjs`);
  writeFileSync(file, script);
  chmodSync(file, 0o755);
  if (process.platform !== "win32") return file;
  const cmd = join(dir, `${name}.cmd`);
  writeFileSync(cmd, `@node "%~dp0\\${name}.cjs" %*\r\n`);
  return cmd;
}
