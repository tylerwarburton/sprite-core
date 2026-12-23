import { createServer, type Server } from "node:http";
import type { AddressInfo } from "node:net";
import { afterEach, expect, it } from "vitest";
import { openClaw, patientFetch } from "../src/adapters/openai-compat.js";

let server: Server | undefined;
afterEach(() => void (server?.closeAllConnections(), server?.close()));
async function serve(answer: (body: string) => { status: number; body: string } | undefined, onGone = () => {}) {
  server = createServer((req, res) => {
    let body = "";
    req.on("data", (d) => (body += d)).on("end", () => {
      const a = answer(body);
      if (a) res.writeHead(a.status).end(a.body);
    });
    res.on("close", () => !res.writableEnded && onGone());
  });
  await new Promise<void>((r) => server!.listen(0, "127.0.0.1", r));
  return `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
}

const turn = { text: "Größe?", thread: "t1", history: [], system: "SYS" };

it("gets OpenClaw's answer over the patient connection", async () => {
  let sent: any;
  const url = await serve((b) => ((sent = JSON.parse(b)), { status: 200, body: JSON.stringify({ choices: [{ message: { content: "42 ü" } }] }) }));
  expect(await openClaw({ url, token: "k", agent: "main" }).send(turn, () => {})).toBe("42 ü");
  expect(sent.messages.at(-1).content).toBe("Größe?");
});

it("passes on an error answer", async () => {
  const url = await serve(() => ({ status: 401, body: "bad token" }));
  await expect(openClaw({ url, agent: "main" }).send(turn, () => {})).rejects.toThrow(/401: bad token/);
});

it("stops at the time limit and hangs up, which also stops the agent", async () => {
  let gone!: () => void;
  const hungUp = new Promise<void>((r) => (gone = r));
  const url = await serve(() => undefined, () => gone());
  await expect(patientFetch(url, { method: "POST", body: "{}", signal: AbortSignal.timeout(150) })).rejects.toMatchObject({ name: "TimeoutError" });
  await hungUp;
});

it("says so when nobody is there", async () => {
  await expect(patientFetch("http://127.0.0.1:9", { method: "POST", body: "{}" })).rejects.toThrow();
});
