import type { ChildProcess } from "node:child_process";
import { start } from "./adapters/spawn.js";

/**
 * Keeps this computer from going to sleep by itself while OpenComs runs and it
 * is plugged in. Off until the person turns it on in the phone app. It changes
 * no power settings: a small helper asks the system to stay awake, and the wish
 * ends with the helper, which ends with OpenComs. On battery the computer
 * sleeps as always, and closing the lid still puts most laptops to sleep.
 */
export interface Awake {
  isOn(): boolean;
  set(on: boolean): Promise<void>;
  /** it ended by itself */
  onEnd: () => void;
}

export interface Helper {
  cmd: string;
  args: string[];
  /** it says "awake" once it works */
  speaks: boolean;
}

/** Asked again every half minute, because the plug may be pulled. https://learn.microsoft.com/windows/win32/api/winbase/nf-winbase-setthreadexecutionstate */
const windows = (pid: number) => `
$ErrorActionPreference = 'Stop'
$opencoms = Get-Process -Id ${pid}
Add-Type -AssemblyName System.Windows.Forms
Add-Type -Namespace OpenComs -Name Power -MemberDefinition '[DllImport("kernel32.dll")] public static extern uint SetThreadExecutionState(uint flags);'
$first = $true
do {
  $plugged = [System.Windows.Forms.SystemInformation]::PowerStatus.PowerLineStatus -ne 'Offline'
  $was = [OpenComs.Power]::SetThreadExecutionState([uint32]$(if ($plugged) { 2147483649 } else { 2147483648 }))
  if ($was -eq 0) { exit 1 }
  if ($first) { [Console]::Out.WriteLine('awake'); $first = $false }
} until ($opencoms.WaitForExit(30000))
`;

/** Undefined where it can't be done. */
export function awakeHelper(platform: NodeJS.Platform = process.platform, pid = process.pid): Helper | undefined {
  if (platform === "win32") return { cmd: "powershell.exe", args: ["-NoProfile", "-NonInteractive", "-Command", windows(pid)], speaks: true };
  // -s counts only while plugged in, -w ends it with OpenComs
  if (platform === "darwin") return { cmd: "/usr/bin/caffeinate", args: ["-s", "-w", String(pid)], speaks: false };
  return undefined;
}

export function makeAwake(helper: Helper | undefined = awakeHelper(), waitMs = 20_000, settleMs = 500): Awake | undefined {
  if (!helper) return undefined;
  let child: ChildProcess | undefined;
  const awake: Awake = {
    onEnd: () => {},
    isOn: () => !!child,
    async set(on) {
      if (on === !!child) return;
      if (!on) {
        const old = child;
        child = undefined;
        old?.kill();
        return;
      }
      const mine = start(helper.cmd, helper.args);
      child = mine;
      mine.stdin.on("error", () => {});
      mine.stdin.end();
      mine.stderr.resume();
      const works = await new Promise<boolean>((resolve) => {
        const timer = setTimeout(() => resolve(!helper.speaks), helper.speaks ? waitMs : settleMs);
        const answer = (ok: boolean) => (clearTimeout(timer), resolve(ok));
        mine.stdout.on("data", () => helper.speaks && answer(true));
        mine.on("error", () => answer(false));
        mine.on("exit", () => answer(false));
      });
      if (child !== mine) return; // turned off meanwhile
      if (!works) {
        child = undefined;
        mine.kill();
        throw new Error("This computer didn't allow it. Turn off sleep in its power settings instead.");
      }
      mine.on("exit", () => {
        if (child !== mine) return;
        child = undefined;
        awake.onEnd();
      });
    },
  };
  return awake;
}
