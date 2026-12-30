import { expect, it } from "vitest";
import { ApprovalDesk } from "../src/index.js";
import { SimulatedApprovals } from "../src/simulate-approvals.js";

const mcp = { title: "Use a tool", summary: "db_stats", text: "db_stats" };

it("the pretend phone shows what an agent asks and passes on the answer", async () => {
  const kept: (string | undefined)[] = [];
  const desk = new ApprovalDesk({ allowed: () => true, log: (_, k) => kept.push(k) });
  const out: string[] = [];
  const sim = new SimulatedApprovals({ send: async (_type: string, body: unknown) => void sim.onState(await desk.do(body)) } as never, (l) => out.push(l));
  desk.onChange = (s) => sim.onState(s);

  expect(await sim.command("hello")).toBe(false);
  expect(await sim.command("/allow")).toBe(true);
  expect(out.pop()).toContain("Nothing is waiting");

  const one = desk.ask({ id: "copilot", name: "Copilot" }, mcp);
  const two = desk.ask({ id: "codex", name: "Codex" }, { ...mcp, title: "Run a command", text: "touch a" });
  expect(out.filter((l) => l.includes("Copilot asks: Use a tool") && l.includes("db_stats"))).toHaveLength(1);
  expect(out.filter((l) => l.includes("Codex asks: Run a command"))).toHaveLength(1);

  await sim.command("/allow");
  expect(await one).toBe("allowed");
  await sim.command("/deny");
  expect(await two).toBe("denied");
  expect(out.some((l) => l.includes("from Codex: denied"))).toBe(true);
  expect(desk.busy).toBe(false);
  // The log on disk says that someone is being waited for, and not for what.
  expect(kept[0]).toBe("Copilot: a request: waiting for an answer");
});
