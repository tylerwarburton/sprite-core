import { spawn, type ChildProcessWithoutNullStreams } from "node:child_process";
import { accessSync, constants, readFileSync } from "node:fs";
import { posix, win32 } from "node:path";

/**
 * Running agent CLIs (claude, codex, copilot, grok) safely on every OS.
 *
 * Prompts and chat history go to these CLIs as arguments, so they must never
 * pass through a shell: a quote or `&` in a message would run commands, and on
 * Windows a newline cuts the command short. On Windows the CLIs are usually
 * `.exe` files (run directly) or npm `.cmd` shims (we run the shim's script
 * with Node directly). Only an unknown `.cmd`/`.bat` goes through cmd.exe, with
 * every argument escaped.
 */

export interface ResolveEnv {
  platform: NodeJS.Platform;
  path: string;
  pathext: string;
  exists: (file: string) => boolean;
  readFile: (file: string) => string;
  node: string;
}

const realEnv = (): ResolveEnv => ({
  platform: process.platform,
  path: process.env.PATH ?? process.env.Path ?? "",
  pathext: process.env.PATHEXT ?? ".COM;.EXE;.BAT;.CMD",
  exists: (f) => {
    try {
      accessSync(f, process.platform === "win32" ? constants.F_OK : constants.X_OK);
      return true;
    } catch {
      return false;
    }
  },
  readFile: (f) => readFileSync(f, "utf8"),
  node: process.execPath,
});

/** Full path of `cmd` on PATH (with PATHEXT on Windows), or null. */
export function which(cmd: string, env: ResolveEnv = realEnv()): string | null {
  const win = env.platform === "win32";
  const P = win ? win32 : posix;
  const exts = win ? ["", ...env.pathext.split(";").filter(Boolean)] : [""];
  const hasExt = win && /\.[a-z0-9]+$/i.test(cmd);
  const dirs = /[\\/]/.test(cmd) ? [""] : env.path.split(win ? ";" : ":").filter(Boolean);
  for (const dir of dirs) {
    for (const ext of hasExt ? [""] : exts) {
      if (win && ext === "" && !hasExt) continue; // bare names on Windows need an extension
      const file = dir ? P.join(dir, cmd + ext) : cmd + ext;
      if (env.exists(file)) return file;
    }
  }
  return null;
}

/** Linux without a desktop: no browser can open there. */
export const noDesktop = () => process.platform === "linux" && !process.env.DISPLAY && !process.env.WAYLAND_DISPLAY;

export async function onPath(cmd: string): Promise<boolean> {
  return which(cmd) !== null;
}

/** What to actually spawn for `cmd args` so that no shell ever parses the arguments. */
export interface Launch { file: string; args: string[]; verbatim: boolean }

// npm's cmd-shim: `"%_prog%"  "%dp0%\node_modules\pkg\cli.js" %*` (older shims use %~dp0)
const CMD_SHIM_SCRIPT = /"%~?dp0%?\\([^"]+?\.[cm]?js)"\s+%\*/i;

export function resolveLaunch(cmd: string, args: string[], env: ResolveEnv = realEnv()): Launch {
  if (env.platform !== "win32") return { file: cmd, args, verbatim: false };
  const file = which(cmd, env);
  if (!file) return { file: cmd, args, verbatim: false }; // spawn reports ENOENT
  if (!/\.(cmd|bat)$/i.test(file)) return { file, args, verbatim: false };

  let script: string | undefined;
  try {
    script = CMD_SHIM_SCRIPT.exec(env.readFile(file))?.[1];
  } catch {
    // unreadable: fall through to cmd.exe
  }
  if (script) return { file: env.node, args: [win32.join(win32.dirname(file), script), ...args], verbatim: false };

  // Unknown batch file: cmd.exe has to run it. cmd can't carry newlines, so they become spaces.
  const line = [escapeCmdCommand(file), ...args.map((a) => escapeCmdArg(a.replace(/\r?\n/g, " ")))].join(" ");
  return { file: "cmd.exe", args: ["/d", "/s", "/c", `"${line}"`], verbatim: true };
}

const CMD_META = /([()\][%!^"`<>&|;, *?])/g;

function escapeCmdCommand(file: string): string {
  return file.replace(CMD_META, "^$1");
}

/**
 * Quote for CreateProcess, then caret-escape twice: once for cmd.exe /c and
 * once more because a batch file re-parses `%*`.
 */
export function escapeCmdArg(arg: string): string {
  let a = arg.replace(/(\\*)"/g, '$1$1\\"').replace(/(\\*)$/, "$1$1");
  a = `"${a}"`;
  return a.replace(CMD_META, "^$1").replace(CMD_META, "^$1");
}

export interface RunResult { code: number; stdout: string; stderr: string }

/** Gives each whole line to `onLine`, however the text is cut. Not node:readline: that also ends a line at U+2028, which JSON may contain. */
export function byLine(onLine: (line: string) => void) {
  let buf = "";
  return (text: string) => {
    buf += text;
    let i;
    while ((i = buf.indexOf("\n")) >= 0) {
      const line = buf.slice(0, i);
      buf = buf.slice(i + 1);
      onLine(line);
    }
  };
}

/** Run a CLI with no shell, stdin closed, line callback for stdout, and a timeout: an hour, because these agents do whole tasks. */
export function run(cmd: string, args: string[], o: { cwd?: string; env?: Record<string, string>; timeoutMs?: number; signal?: AbortSignal; onLine?: (l: string) => void; input?: string } = {}): Promise<RunResult> {
  return new Promise((resolve, reject) => {
    if (o.signal?.aborted) return reject(new Error("cancelled"));
    const l = resolveLaunch(cmd, args);
    const child = spawn(l.file, l.args, { cwd: o.cwd, env: { ...process.env, ...o.env }, stdio: ["pipe", "pipe", "pipe"], windowsVerbatimArguments: l.verbatim, windowsHide: true });
    // Nothing to say is the end of its input at once: some tools wait for it.
    child.stdin.on("error", () => {}).end(o.input ?? "");
    let stdout = "";
    let stderr = "";
    const read = o.onLine && byLine(o.onLine);
    const timer = setTimeout(() => child.kill("SIGTERM"), o.timeoutMs ?? 3_600_000);
    o.signal?.addEventListener("abort", () => child.kill("SIGTERM"));
    child.stdout.setEncoding("utf8").on("data", (s: string) => {
      stdout += s;
      read?.(s);
    });
    child.stderr.setEncoding("utf8").on("data", (s: string) => (stderr += s));
    child.on("error", (e) => {
      clearTimeout(timer);
      reject(e);
    });
    child.on("close", (code) => {
      clearTimeout(timer);
      if (stdout && !stdout.endsWith("\n")) read?.("\n"); // the last line may come without an end
      resolve({ code: code ?? -1, stdout, stderr });
    });
  });
}

/** Start a CLI that stays open and is talked to over stdin/stdout. No shell, same rules as run(). */
export function start(cmd: string, args: string[], o: { cwd?: string; env?: Record<string, string> } = {}): ChildProcessWithoutNullStreams {
  const l = resolveLaunch(cmd, args);
  return spawn(l.file, l.args, { cwd: o.cwd, env: { ...process.env, ...o.env }, stdio: ["pipe", "pipe", "pipe"], windowsVerbatimArguments: l.verbatim, windowsHide: true });
}
