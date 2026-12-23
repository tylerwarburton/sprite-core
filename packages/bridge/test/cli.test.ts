import { spawn } from "node:child_process";
import { mkdtempSync, readFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { expect, it } from "vitest";

const at = (p: string) => fileURLToPath(new URL(`../${p}`, import.meta.url));

it("the first line says which version is running", async () => {
  const child = spawn(process.execPath, ["--import", "tsx", at("src/cli.ts"), "--local", "--no-browser"], {
    cwd: at("."),
    env: { ...process.env, OPENCOMS_HOME: mkdtempSync(join(tmpdir(), "oc-")), OPENCOMS_NO_UPDATE: "1" },
    stdio: ["ignore", "pipe", "inherit"],
  });
  try {
    let out = "";
    await new Promise<void>((resolve, reject) => {
      child.stdout.on("data", (d) => (out += d).includes("\n") && resolve());
      child.on("exit", (code) => reject(new Error(`stopped with ${code} before saying anything`)));
    });
    const { version } = JSON.parse(readFileSync(at("package.json"), "utf8"));
    expect(out.split("\n")[0]).toMatch(new RegExp(`  OpenComs ${version.replaceAll(".", "\\.")}$`));
  } finally {
    child.removeAllListeners("exit");
    child.kill();
  }
}, 20_000);
