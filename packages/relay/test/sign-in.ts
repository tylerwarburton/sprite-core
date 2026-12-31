/** Connecting an agent through the address without a key, the way real clients do it: with the MCP SDK's own sign-in. */
import { expect } from "vitest";
import { UnauthorizedError, type OAuthClientProvider } from "@modelcontextprotocol/sdk/client/auth.js";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StreamableHTTPClientTransport } from "@modelcontextprotocol/sdk/client/streamableHttp.js";
import type { OAuthClientInformationMixed, OAuthTokens } from "@modelcontextprotocol/sdk/shared/auth.js";

export class Agent implements OAuthClientProvider {
  info?: OAuthClientInformationMixed;
  kept?: OAuthTokens;
  page?: URL;
  private verifier = "";
  constructor(private name = "Claude", readonly redirectUrl = "https://claude.ai/api/mcp/auth_callback") {}
  get clientMetadata() {
    return { client_name: this.name, redirect_uris: [this.redirectUrl], grant_types: ["authorization_code", "refresh_token"], response_types: ["code"], token_endpoint_auth_method: "none" };
  }
  state = () => "state-1";
  clientInformation = () => this.info;
  saveClientInformation = (i: OAuthClientInformationMixed) => void (this.info = i);
  tokens = () => this.kept;
  saveTokens = (t: OAuthTokens) => void (this.kept = t);
  redirectToAuthorization = (u: URL) => void (this.page = u);
  saveCodeVerifier = (v: string) => void (this.verifier = v);
  codeVerifier = () => this.verifier;
}

/** Opens the page in the browser: the number on it, and how the page asks whether the phone answered. */
export async function openPage(page: URL) {
  const res = await fetch(page, { redirect: "manual" });
  const html = await res.text();
  const number = /<h1 id="big">(\d{4})</.exec(html)?.[1];
  const poll = /wait\?r=([\w-]+)/.exec(html)?.[1];
  const wait = async () => (await (await fetch(new URL(`wait?r=${poll}`, page))).json()) as { state: string; to?: string };
  return { res, html, number, wait };
}

type Api = (path: string, init?: { method?: string; token?: string; body?: unknown }) => Promise<{ status: number; json: any }>;

/** From the plain address to a working tool, with the phone's yes in between. */
export async function signIn(api: Api, p: { pair: string; deviceToken: string; bridgeToken: string }, agent = new Agent()) {
  const path = `/v0/pairs/${p.pair}/sign-ins`;
  const before = await api(path, { token: p.deviceToken });
  expect(before.status).toBe(200);
  const url = before.json.url as string;
  expect(url.endsWith(`/mcp/${p.pair}`)).toBe(true);

  const first = new StreamableHTTPClientTransport(new URL(url), { authProvider: agent });
  await expect(new Client({ name: "t", version: "1" }).connect(first)).rejects.toThrow(UnauthorizedError);
  const page = await openPage(agent.page!);
  expect(page.res.status).toBe(200);
  expect(await page.wait()).toEqual({ state: "waiting" });

  const { requests } = (await api(path, { token: p.deviceToken })).json;
  const r = requests.at(-1);
  // The phone isn't told the number: the person has to read it in the browser.
  expect(JSON.stringify(requests)).not.toContain("number");
  // An agent on the computer can't let itself in.
  expect((await api(path, { token: p.bridgeToken })).status).toBe(404);
  expect((await api(path, { token: p.bridgeToken, body: { id: r.id, allow: true, number: page.number } })).status).toBe(404);
  expect(await page.wait()).toEqual({ state: "waiting" });

  const after = await api(path, { token: p.deviceToken, body: { id: r.id, allow: true, number: page.number } });
  expect(after.json.requests.some((x: { id: string }) => x.id === r.id)).toBe(false);
  const done = await page.wait();
  expect(done.state).toBe("allowed");
  const to = new URL(done.to!);
  expect(to.searchParams.get("state")).toBe("state-1");
  await first.finishAuth(to.searchParams.get("code")!);

  const client = new Client({ name: "t", version: "1" });
  await client.connect(new StreamableHTTPClientTransport(new URL(url), { authProvider: agent }));
  expect((await client.listTools()).tools.map((t) => t.name)).toContain("notify_me");
  await client.close(); // its open stream would keep the relay from stopping
  return { agent, url, request: r, code: to.searchParams.get("code")!, connections: async () => (await api(path, { token: p.deviceToken })).json.connections as { id: string; name: string; host: string }[] };
}

/** Without tokens nothing works, whatever the client. */
export const callTools = (url: string, token?: string) =>
  fetch(url, {
    method: "POST",
    headers: { "content-type": "application/json", accept: "application/json, text/event-stream", ...(token ? { authorization: `Bearer ${token}` } : {}) },
    body: JSON.stringify({ jsonrpc: "2.0", id: 1, method: "tools/list" }),
  });
