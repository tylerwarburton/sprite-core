import { execFileSync } from "node:child_process";
import { fileURLToPath } from "node:url";
import { expect, it } from "vitest";

// What npm gets is bundled into a few files, and a package can work from the source but not from there.
it("the packed program starts", () => {
  const cwd = fileURLToPath(new URL("..", import.meta.url));
  const node = (...args: string[]) => execFileSync(process.execPath, args, { cwd, encoding: "utf8", env: { ...process.env, OPENCOMS_NO_UPDATE: "1" } });
  node("scripts/bundle.mjs");
  expect(node("dist/cli.js", "--help")).toContain("npx opencoms");
  node("--input-type=module", "-e", 'await import("./dist/index.js")');
}, 60_000);
