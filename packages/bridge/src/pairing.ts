import { networkInterfaces } from "node:os";
import { pairingUrl, type PairingInfo } from "./device.js";
import type { PairState } from "./config.js";

export interface CreatedPair extends PairState { code: string; codeExpiresAt: number; link: string }

/** Ask the relay for a new pairing; returns the state to save plus the QR link. */
export async function createPair(relayUrl: string, o: { secure: boolean; bridgePub?: string }): Promise<CreatedPair> {
  const r = await fetch(`${relayUrl}/v0/pairs`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify(o.secure ? { bridgePub: o.bridgePub } : { secure: false }),
  });
  const j = (await r.json()) as { pair: string; bridgeToken: string; code: string; codeExpiresAt: number; mcpUrl: string; error?: string };
  if (!r.ok) throw new Error(`relay refused pairing: ${j.error ?? r.status}`);
  const info: PairingInfo = { relayUrl, pair: j.pair, code: j.code, bridgePub: o.bridgePub, secure: o.secure };
  return { relayUrl, pair: j.pair, bridgeToken: j.bridgeToken, secure: o.secure, mcpUrl: j.mcpUrl, code: j.code, codeExpiresAt: j.codeExpiresAt, link: pairingUrl(info) };
}

/** Fresh one-time code for an existing pairing (to pair another phone or re-pair). */
export async function newCode(p: PairState, bridgePub?: string): Promise<string> {
  const r = await fetch(`${p.relayUrl}/v0/pairs/${p.pair}/code`, { method: "POST", headers: { authorization: `Bearer ${p.bridgeToken}` } });
  if (!r.ok) throw new Error(`relay refused new code: ${r.status}`);
  const j = (await r.json()) as { code: string };
  return pairingUrl({ relayUrl: p.relayUrl, pair: p.pair, code: j.code, bridgePub, secure: p.secure });
}

/** Best guess at this machine's LAN address, for --local mode. */
export function lanAddress(): string {
  const all = Object.values(networkInterfaces()).flat().filter((a) => a && a.family === "IPv4" && !a.internal);
  const priv = all.find((a) => /^(192\.168|10\.|172\.(1[6-9]|2\d|3[01]))/.test(a!.address));
  return (priv ?? all[0])?.address ?? "127.0.0.1";
}
