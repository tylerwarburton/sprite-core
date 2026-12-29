import { once } from "node:events";
import { type AddressInfo, createServer } from "node:net";
import { expect, it } from "vitest";
import { answers } from "../src/port.js";

it("sees a program at any of the addresses, and that it is gone", async () => {
  const other = createServer().listen(0, "127.0.0.1");
  await once(other, "listening");
  const { port } = other.address() as AddressInfo;
  expect(await answers(port, ["::1", "127.0.0.1"])).toBe(true);
  await new Promise((done) => other.close(done));
  expect(await answers(port, ["::1", "127.0.0.1"])).toBe(false);
});
