import { describe, expect, it } from "vitest";
import { findPlace } from "../src/accounts/place.js";

const mine = ["desk", "192.168.1.5"];
const never = async (): Promise<string> => { throw new Error("shouldn't ask"); };

describe("where an agent runs", () => {
  it("is another machine when the address says so", async () => {
    const at = (url: string) => findPlace(url, { ask: never, mine });
    expect(await at("https://claw.example.com")).toEqual({ on: "elsewhere", name: "claw.example.com" });
    expect(await at("http://box.tail1234.ts.net:18789")).toEqual({ on: "elsewhere", name: "box" });
    expect(await at("http://192.168.1.20:11434")).toEqual({ on: "elsewhere", name: "192.168.1.20" });
  });

  it("Windows: is here, unless a tunnel holds the port", async () => {
    const table = "\r\nAktive Verbindungen\r\n\r\n  TCP    127.0.0.1:50000   127.0.0.1:11434   HERGESTELLT   7\r\n  TCP    127.0.0.1:11434   0.0.0.0:0   ABHÖREN   4242\r\n";
    const at = (name: string, url = "http://127.0.0.1:11434") => findPlace(url, {
      platform: "win32", mine,
      ask: async (cmd, args) => (cmd === "netstat" ? table : args.includes("PID eq 4242") ? `"${name}","4242","Console","1","9,000 K"\r\n` : ""),
    });
    expect(await at("ollama.exe")).toEqual({ on: "here" });
    expect(await at("ollama.exe", "http://DESK:11434")).toEqual({ on: "here" });
    expect(await at("ssh.exe")).toEqual({ on: "elsewhere" });
    expect(await at("svchost.exe")).toBeUndefined();
    expect(await at("ollama.exe", "http://127.0.0.1:1234")).toBeUndefined();
  });

  it("Mac and Linux: the same, and unknown when the program isn't ours to see", async () => {
    const at = (platform: NodeJS.Platform, out: string) => findPlace("http://localhost:1234", { platform, mine, ask: async () => out });
    expect(await at("linux", 'LISTEN 0 128 127.0.0.1:1234 0.0.0.0:* users:(("ssh",pid=9,fd=5))\n')).toEqual({ on: "elsewhere" });
    expect(await at("linux", 'LISTEN 0 128 127.0.0.1:1234 0.0.0.0:* users:(("ollama",pid=9,fd=5))\n')).toEqual({ on: "here" });
    expect(await at("linux", "LISTEN 0 128 127.0.0.1:1234 0.0.0.0:*\n")).toBeUndefined();
    expect(await at("darwin", "p812\ncLM Studio\nf23\n")).toEqual({ on: "here" });
    expect(await at("darwin", "")).toBeUndefined();
  });
});
