import { chmodSync, mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { describe, expect, it } from "vitest";
import { askCopilot, askGrok, ClaudeUsage, copilotLimits, resetTime } from "../src/usage.js";

describe("Claude's limits", () => {
  it("keeps the latest word on each limit and leaves out what wasn't said", () => {
    const u = new ClaudeUsage();
    expect(u.read()).toBeUndefined();
    u.add({ status: "allowed", rateLimitType: "seven_day", resetsAt: 9_000 }, 1_000);
    u.add({ status: "allowed_warning", rateLimitType: "five_hour", utilization: 0.8, resetsAt: 5_000 }, 1_000);
    u.add({ status: "rejected", rateLimitType: "five_hour", utilization: 1.04, resetsAt: 5_000 }, 2_000);
    expect(u.read(3_000)).toEqual({
      at: 2_000,
      limits: [
        { name: "Weekly limit", state: "ok", resetsAt: 9_000_000 },
        { name: "5-hour limit", state: "reached", usedPercent: 100, resetsAt: 5_000_000 },
      ],
    });
  });
  it("forgets a limit once it has reset, and ignores what it doesn't know", () => {
    const u = new ClaudeUsage();
    u.add({ status: "rejected", rateLimitType: "five_hour", resetsAt: 5 });
    u.add({ status: "allowed", rateLimitType: "something_new" });
    u.add(undefined);
    expect(u.read()).toBeUndefined();
  });
});

const QUOTA = {
  quotaSnapshots: {
    premium_interactions: { isUnlimitedEntitlement: false, entitlementRequests: 300, usedRequests: 42, remainingPercentage: 86, resetDate: "2027-01-01T00:00:00Z" },
    chat: { isUnlimitedEntitlement: true, entitlementRequests: -1, usedRequests: 0, remainingPercentage: 100 },
  },
};
const PREMIUM = { name: "Premium requests", usedPercent: 14, used: 42, total: 300, resetsAt: Date.parse("2027-01-01") };

describe("Copilot's quota", () => {
  it("shows allowances that can run out, not unlimited ones", () => {
    expect(copilotLimits(QUOTA)).toEqual([PREMIUM]);
    expect(copilotLimits(undefined)).toEqual([]);
  });

  // A script with a #! line, which Windows can't start directly.
  const fake = (answers: object) => {
    const bin = join(mkdtempSync(join(tmpdir(), "fake-copilot-")), "copilot.cjs");
    writeFileSync(bin, `#!/usr/bin/env node
const A = ${JSON.stringify(answers)};
let b = "";
process.stdin.on("data", (d) => {
  b += d;
  for (let m; (m = /^Content-Length: (\\d+)\\r\\n\\r\\n/.exec(b)) && b.length >= m[0].length + +m[1]; ) {
    const q = JSON.parse(b.slice(m[0].length, m[0].length + +m[1]));
    b = b.slice(m[0].length + +m[1]);
    const r = JSON.stringify({ jsonrpc: "2.0", id: q.id, ...(A[q.method] ? { result: A[q.method] } : { error: { code: 1, message: "no" } }) });
    const note = JSON.stringify({ jsonrpc: "2.0", method: "hello", params: {} });
    // split in the middle, after a message nobody asked for
    const all = "Content-Length: " + note.length + "\\r\\n\\r\\n" + note + "Content-Length: " + r.length + "\\r\\n\\r\\n" + r;
    process.stdout.write(all.slice(0, 70));
    setTimeout(() => process.stdout.write(all.slice(70)), 20);
  }
});
`);
    chmodSync(bin, 0o755);
    return bin;
  };
  it.skipIf(process.platform === "win32")("asks the CLI who is signed in and what is left", async () => {
    const a = await askCopilot(fake({ "auth.getStatus": { isAuthenticated: true, login: "octocat" }, "account.getQuota": QUOTA }));
    expect(a).toMatchObject({ signedIn: true, account: "octocat", usage: { limits: [PREMIUM] } });
    expect(await askCopilot(fake({ "auth.getStatus": { isAuthenticated: true } }))).toEqual({ signedIn: true });
    expect(await askCopilot(fake({ "auth.getStatus": { isAuthenticated: false } }))).toEqual({ signedIn: false });
    await expect(askCopilot(fake({}))).rejects.toThrow("no");
  });
});

describe("Grok's account", () => {
  // as grok 2.0.25 prints it on Windows
  const OUT: Record<string, string> = {
    whoami: JSON.stringify({ status: "authenticated", isAuthenticated: true, hasAccessToken: true, hasRefreshToken: true, userInfo: { email: "me@example.com", userId: 1 } }, null, 2),
    about: JSON.stringify({ cliVersion: "2.0.25", model: "Auto", subscriptionTier: "Free", userEmail: "me@example.com" }, null, 2),
    usage: "Plan: Free\r\nUsage: 54%\r\nNext reset: January 8, 04:58\r\n",
  };
  const grok = (out: Record<string, string>) => askGrok("grok", (async (_bin: string, args: string[]) => ({ code: 0, stdout: out[args[0]!] ?? "", stderr: "" })) as any);

  it("says who is signed in, the plan and what is used", async () => {
    const a = await grok(OUT);
    expect(a).toMatchObject({ signedIn: true, account: "me@example.com", plan: "Free" });
    expect(a!.usage!.limits).toEqual([{ name: "Included usage", usedPercent: 54, resetsAt: expect.any(Number) }]);
  });

  it("leaves out what grok doesn't say, and can't tell for grok 1", async () => {
    expect(await grok({ whoami: OUT.whoami! })).toEqual({ signedIn: true, account: "me@example.com" });
    expect(await grok({ whoami: JSON.stringify({ isAuthenticated: false }) })).toEqual({ signedIn: false });
    expect(await grok({ whoami: "error: unknown command" })).toBeUndefined();
  });

  it("takes the next such date, also over New Year", () => {
    const now = new Date(2026, 11, 24, 11, 0).getTime();
    expect(resetTime("January 8, 04:58", now)).toBe(new Date(2027, 0, 8, 4, 58).getTime());
    expect(resetTime("December 24, 11:30", now)).toBe(new Date(2026, 11, 24, 11, 30).getTime());
    expect(resetTime("soon", now)).toBeUndefined();
    expect(resetTime(undefined, now)).toBeUndefined();
  });
});
