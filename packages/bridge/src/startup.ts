import { createHash } from "node:crypto";
import { chmodSync, cpSync, existsSync, mkdirSync, readFileSync, readlinkSync, renameSync, rmdirSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import { homedir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { run } from "./adapters/spawn.js";
import { configDir } from "./config.js";
import { installed, isVersion, versionDir, versionsDir } from "./update/versions.js";

/**
 * Starting OpenComs when the person signs in to this computer. Off until they
 * turn it on, for this user only, without administrator rights.
 *
 * npx keeps its download in a cache that may be emptied, so turning this on
 * puts a copy of the launcher (update/launcher.ts) in <config>/start, which
 * then runs the newest version as always. What starts it:
 *   Windows  a value in this user's Run key
 *   Mac      a launch agent
 *   Linux    a systemd user service
 * On a Mac every settings folder (OPENCOMS_HOME) can have its own, so two phones
 * can each keep a bridge.
 * These take effect at the next sign-in, so nothing starts beside the copy that
 * is running now. Turning it off removes all of it and stops nothing.
 */
export interface Startup {
  isOn(): Promise<boolean>;
  /** `args` go with every start */
  turnOn(args: string[]): Promise<void>;
  /** `running`: the launcher copy runs right now */
  turnOff(running: boolean): Promise<void>;
}

const NAME = "OpenComs";
const RUN = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run";
/** Where Task Manager and Settings > Apps > Startup note what the person switched off. */
const APPROVED = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\StartupApproved\\Run";
/** Windows ignores longer ones. */
const RUN_MAX = 260;
/** Where the agents are found. A program that isn't started from a terminal doesn't get these on Mac and Linux. No keys: they'd be saved in a file. */
const KEEP = ["PATH", "OLLAMA_HOST", "HERMES_HOME", "OPENCLAW_GATEWAY_URL", "CLAUDE_CONFIG_DIR", "CODEX_HOME"];

export interface StartupWorld {
  platform: NodeJS.Platform;
  home: string;
  env: Record<string, string | undefined>;
  node: string;
  reg: (args: string[]) => Promise<{ code: number; stdout: string }>;
  systemd: boolean;
}

const realWorld = (): StartupWorld => ({
  platform: process.platform,
  home: homedir(),
  env: process.env,
  node: process.execPath,
  reg: (args) => run("reg", args, { timeoutMs: 10_000 }),
  systemd: existsSync("/run/systemd/system"),
});

/** `pkg` is the folder of the package this runs from. Undefined where it can't be done: a source checkout, or a Linux without systemd. */
export function findStartup(pkg: string, w: StartupWorld = realWorld()): Startup | undefined {
  const npm = /[\\/]node_modules[\\/]opencoms[\\/]?$/.test(pkg) || resolve(dirname(pkg)) === resolve(versionsDir());
  if (!npm || !["win32", "darwin", "linux"].includes(w.platform) || (w.platform === "linux" && !w.systemd)) return undefined;
  // Windows and Linux: one entry per user, so a second settings folder can't have its own.
  if (w.env.OPENCOMS_HOME && w.platform !== "darwin") return undefined;
  return makeStartup(pkg, w);
}

export function makeStartup(pkg: string, w: StartupWorld): Startup {
  const dir = join(configDir(), "start");
  // The launcher updates only copies in node_modules/opencoms (update/worker.ts).
  const copy = join(dir, "node_modules", "opencoms");
  const cli = join(copy, "dist", "cli.js");
  const win = w.platform === "win32";
  const script = join(dir, win ? "opencoms.mjs" : "opencoms");
  const system = win ? windows(w, script) : w.platform === "darwin" ? mac(w, script) : linux(w, script);

  return {
    isOn: async () => existsSync(script) && existsSync(cli) && (await system.isOn()),
    async turnOn(args) {
      if (resolve(pkg) !== resolve(copy)) {
        // Whole or not at all, also if the computer goes off in between.
        const fresh = join(dir, "new");
        rmSync(fresh, { recursive: true, force: true });
        mkdirSync(fresh, { recursive: true, mode: 0o700 });
        for (const f of ["package.json", "LICENSE", "README.md", "dist"]) if (existsSync(join(pkg, f))) cpSync(join(pkg, f), join(fresh, f), { recursive: true });
        rmSync(copy, { recursive: true, force: true });
        mkdirSync(dirname(copy), { recursive: true });
        renameSync(fresh, copy);
      }
      const all = [cli, "--background", ...args];
      writeFileSync(script, win ? windowsScript(all, w.home) : unixScript(w, all), { mode: 0o700 });
      if (!win) chmodSync(script, 0o700);
      try {
        await system.add();
      } catch (e) {
        await this.turnOff(resolve(pkg) === resolve(copy));
        throw e;
      }
    },
    async turnOff(running) {
      await system.remove();
      // The running launcher goes back to its own version when an update fails, so that one moves to the other versions.
      if (running && existsSync(cli)) {
        const v = (JSON.parse(readFileSync(join(copy, "package.json"), "utf8")) as { version: string }).version;
        if (isVersion(v) && !installed().includes(v)) {
          mkdirSync(versionsDir(), { recursive: true, mode: 0o700 });
          renameSync(copy, versionDir(v));
        }
      }
      rmSync(dir, { recursive: true, force: true });
    },
  };
}

interface System { isOn(): Promise<boolean>; add(): Promise<void>; remove(): Promise<void> }

function windows(w: StartupWorld, script: string): System {
  const command = `"${w.node}" "${script}"`;
  const query = async (key: string) => {
    const r = await w.reg(["query", key, "/v", NAME]);
    return r.code === 0 ? new RegExp(`^\\s*${NAME}\\s+REG_\\w+\\s+(.*?)\\s*$`, "im").exec(r.stdout)?.[1] : undefined;
  };
  const drop = async (key: string) => {
    if ((await query(key)) !== undefined) await w.reg(["delete", key, "/v", NAME, "/f"]);
  };
  return {
    // An odd first byte (03) means the person switched it off in Task Manager.
    isOn: async () => (await query(RUN)) !== undefined && !(parseInt((await query(APPROVED))?.slice(0, 2) ?? "02", 16) & 1),
    async add() {
      if (command.length > RUN_MAX) throw new Error("The path to your user folder is too long for Windows to start it.");
      await drop(APPROVED);
      const r = await w.reg(["add", RUN, "/v", NAME, "/t", "REG_SZ", "/d", command, "/f"]);
      if (r.code !== 0) throw new Error("Windows didn't allow it. Your organization may block programs that start by themselves.");
    },
    async remove() {
      await drop(RUN);
      await drop(APPROVED);
      if ((await query(RUN)) !== undefined) throw new Error("Windows didn't allow turning it off. Do it in Settings > Apps > Startup.");
    },
  };
}

/** The settings folder, when it isn't the usual one. */
function otherSettings(w: StartupWorld): string | undefined {
  const dir = w.env.OPENCOMS_HOME && resolve(w.env.OPENCOMS_HOME);
  return dir && dir !== join(w.home, ".opencoms") ? dir : undefined;
}

function mac(w: StartupWorld, script: string): System {
  const other = otherSettings(w);
  const label = other ? `opencoms-${createHash("sha256").update(other).digest("hex").slice(0, 8)}` : "opencoms";
  const plist = join(w.home, "Library", "LaunchAgents", `${label}.plist`);
  const text = script.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;");
  return {
    isOn: async () => existsSync(plist),
    async add() {
      mkdirSync(dirname(plist), { recursive: true });
      writeFileSync(plist, `<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key><string>${label}</string>
  <key>ProgramArguments</key><array><string>${text}</string></array>
  <key>RunAtLoad</key><true/>
</dict>
</plist>
`);
    },
    // Not unloaded: that would stop the copy that is running.
    remove: async () => rmSync(plist, { force: true }),
  };
}

function linux(w: StartupWorld, script: string): System {
  const units = join(w.env.XDG_CONFIG_HOME || join(w.home, ".config"), "systemd", "user");
  const unit = join(units, "opencoms.service");
  const wants = join(units, "default.target.wants");
  const link = join(wants, "opencoms.service");
  // systemd reads \ " % and $ inside quotes
  const quoted = `"${script.replace(/[\\"]/g, "\\$&").replace(/%/g, "%%").replace(/\$/g, "$$$$")}"`;
  const linked = () => {
    try {
      return !!readlinkSync(link);
    } catch {
      return false;
    }
  };
  return {
    // `systemctl --user disable` takes away only the link
    isOn: async () => linked() && existsSync(unit),
    async add() {
      mkdirSync(wants, { recursive: true });
      writeFileSync(unit, `[Unit]
Description=OpenComs

[Service]
ExecStart=${quoted}
# After a crash. When it ends by itself, because another copy took over, it stays off.
Restart=on-failure
RestartSec=30
StandardOutput=null
StandardError=null

[Install]
WantedBy=default.target
`);
      rmSync(link, { force: true });
      symlinkSync(unit, link);
    },
    async remove() {
      rmSync(link, { force: true });
      rmSync(unit, { force: true });
      for (const d of [wants, units, dirname(units)])
        try {
          rmdirSync(d); // only when nothing else is in it
        } catch {
          break;
        }
    },
  };
}

const sh = (s: string) => `'${s.replace(/'/g, `'\\''`)}'`;

function unixScript(w: StartupWorld, args: string[]): string {
  const env = KEEP.filter((k) => w.env[k]).map((k) => `export ${k}=${sh(w.env[k]!)}`);
  const other = otherSettings(w);
  if (other) env.push(`export OPENCOMS_HOME=${sh(other)}`);
  return `#!/bin/sh
# Starts OpenComs when you sign in. Turn it off in the phone app, or with: npx opencoms startup off
${env.join("\n")}
cd ${sh(w.home)} || exit 1
node=${sh(w.node)}
[ -x "$node" ] || node=node # Node.js was updated and lives somewhere else now
exec "$node" ${args.map(sh).join(" ")}
`;
}

/** Windows gives a program from the Run key a window. This one closes right away and leaves OpenComs running without one. */
function windowsScript(args: string[], home: string): string {
  return `// Starts OpenComs when you sign in. Turn it off in the phone app, or with: npx.cmd opencoms startup off
import { spawn } from "node:child_process";
spawn(process.execPath, ${JSON.stringify(args)}, { cwd: ${JSON.stringify(home)}, detached: true, stdio: "ignore", windowsHide: true }).unref();
`;
}
