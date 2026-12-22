import { describe, expect, it } from "vitest";
import { escapeCmdArg, resolveLaunch, which, type ResolveEnv } from "../src/adapters/spawn.js";

const NPM_SHIM = `@ECHO off
GOTO start
:find_dp0
SET dp0=%~dp0
EXIT /b
:start
SETLOCAL
CALL :find_dp0
IF EXIST "%dp0%\\node.exe" (
  SET "_prog=%dp0%\\node.exe"
) ELSE (
  SET "_prog=node"
  SET PATHEXT=%PATHEXT:;.JS;=;%
)
endLocal & goto #_undefined_# 2>NUL || title %COMSPEC% & "%_prog%"  "%dp0%\\node_modules\\@openai\\codex\\bin\\codex.js" %*
`;

function winEnv(files: Record<string, string>): ResolveEnv {
  const lower = Object.fromEntries(Object.entries(files).map(([k, v]) => [k.toLowerCase(), v]));
  return {
    platform: "win32",
    path: "C:\\Windows\\System32;C:\\Users\\t\\AppData\\Roaming\\npm;C:\\Users\\t\\.local\\bin",
    pathext: ".COM;.EXE;.BAT;.CMD",
    exists: (f) => f.toLowerCase() in lower,
    readFile: (f) => {
      const v = lower[f.toLowerCase()];
      if (v === undefined) throw new Error("ENOENT");
      return v;
    },
    node: "C:\\Program Files\\nodejs\\node.exe",
  };
}

const prompt = 'You are Claude.\n\n---\n\nsay "hi" & calc.exe | del %USERPROFILE%';

describe("resolveLaunch", () => {
  it("leaves macOS/Linux alone (no shell there)", () => {
    const env = { ...winEnv({}), platform: "linux" as const };
    expect(resolveLaunch("claude", ["-p", prompt], env)).toEqual({ file: "claude", args: ["-p", prompt], verbatim: false });
  });

  it("runs a Windows .exe directly with the prompt untouched", () => {
    const env = winEnv({ "C:\\Users\\t\\.local\\bin\\claude.exe": "" });
    const l = resolveLaunch("claude", ["-p", prompt], env);
    expect(l.file.toLowerCase()).toBe("c:\\users\\t\\.local\\bin\\claude.exe");
    expect(l).toMatchObject({ args: ["-p", prompt], verbatim: false });
  });

  it("runs an npm .cmd shim's script with node, skipping cmd.exe", () => {
    const env = winEnv({ "C:\\Users\\t\\AppData\\Roaming\\npm\\codex.cmd": NPM_SHIM });
    const l = resolveLaunch("codex", ["exec", prompt], env);
    expect(l.file).toBe("C:\\Program Files\\nodejs\\node.exe");
    expect(l.args).toEqual(["C:\\Users\\t\\AppData\\Roaming\\npm\\node_modules\\@openai\\codex\\bin\\codex.js", "exec", prompt]);
    expect(l.verbatim).toBe(false);
  });

  it("prefers PATHEXT order and the first PATH dir", () => {
    const env = winEnv({ "C:\\Users\\t\\AppData\\Roaming\\npm\\grok.cmd": NPM_SHIM, "C:\\Users\\t\\AppData\\Roaming\\npm\\grok.exe": "" });
    expect(resolveLaunch("grok", [], env).file.toLowerCase()).toBe("c:\\users\\t\\appdata\\roaming\\npm\\grok.exe");
  });

  it("escapes every metacharacter when an unknown .bat must go through cmd.exe", () => {
    const env = winEnv({ "C:\\Users\\t\\.local\\bin\\copilot.bat": "@echo off\r\nsomething.exe %1 %2" });
    const l = resolveLaunch("copilot", ["-p", prompt], env);
    expect(l.file).toBe("cmd.exe");
    expect(l.verbatim).toBe(true);
    const line = l.args[3]!;
    expect(line).not.toMatch(/\n/);
    // no unescaped cmd metacharacter survives inside the command line
    const inner = line.slice(1, -1);
    expect(inner.replace(/\^./g, "")).not.toMatch(/[&|<>%"^]/);
  });

  it("returns the bare name when nothing is found, so spawn reports ENOENT", () => {
    expect(resolveLaunch("nope", ["x"], winEnv({}))).toEqual({ file: "nope", args: ["x"], verbatim: false });
  });
});

describe("which / escapeCmdArg", () => {
  it("never matches an extensionless file on Windows", () => {
    expect(which("claude", winEnv({ "C:\\Users\\t\\.local\\bin\\claude": "" }))).toBeNull();
  });
  it("double-escapes quotes and ampersands", () => {
    expect(escapeCmdArg('a"&b')).toBe('^^^"a\\^^^"^^^&b^^^"');
  });
});
