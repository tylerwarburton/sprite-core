import { networkInterfaces } from "node:os";
import { pairingUrl, type PairingInfo } from "./device.js";
import type { PairState } from "./config.js";
import { newClaim, type Claim } from "./pair-proof.js";
import { currentAddress } from "./relay-choice.js";

export interface CreatedPair extends PairState { code: string; codeExpiresAt: number; link: string }

/** A code to show: the QR link, plus what the bridge must remember to check the phone that scans it. */
export interface PairCode { link: string; claim?: Claim }

/** Ask the relay for a new pairing; returns the state to save plus the QR link. */
export async function createPair(relayUrl: string, o: { secure: boolean; bridgePub?: string }): Promise<CreatedPair> {
  const r = await fetch(`${relayUrl}/v0/pairs`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify(o.secure ? { bridgePub: o.bridgePub } : { secure: false }),
  });
  const j = (await r.json()) as { pair: string; bridgeToken: string; code: string; codeExpiresAt: number; mcpUrl: string; error?: string };
  if (!r.ok) throw new Error(`relay refused pairing: ${j.error ?? r.status}`);
  const claim = o.secure ? newClaim(j.codeExpiresAt) : undefined;
  const info: PairingInfo = { relayUrl, pair: j.pair, code: j.code, bridgePub: o.bridgePub, secure: o.secure, secret: claim?.secret };
  return { relayUrl, pair: j.pair, bridgeToken: j.bridgeToken, secure: o.secure, mcpUrl: j.mcpUrl, claim, code: j.code, codeExpiresAt: j.codeExpiresAt, link: pairingUrl(info) };
}

/** Has the relay delete a pairing this computer leaves, so that its token and addresses are worth nothing any more. False when that didn't work. */
export async function leavePair(p: PairState): Promise<boolean> {
  const r = await fetch(`${p.relayUrl}/v0/pairs/${p.pair}`, { method: "DELETE", headers: { authorization: `Bearer ${p.bridgeToken}` }, signal: AbortSignal.timeout(5000) }).catch(() => undefined);
  return !!r && (r.ok || r.status === 401 || r.status === 404);
}

/** The relay doesn't know this pairing (any more). It drops one that waited too long for its first phone. */
export class PairingGone extends Error {
  constructor() {
    super("The relay no longer has this pairing. Press Ctrl+C and start OpenComs again to get a new code.");
  }
}

/** Fresh one-time code for an existing pairing (to pair another phone or re-pair). */
export async function newCode(p: PairState, bridgePub?: string): Promise<PairCode> {
  const r = await fetch(`${p.relayUrl}/v0/pairs/${p.pair}/code`, { method: "POST", headers: { authorization: `Bearer ${p.bridgeToken}` } });
  if (r.status === 401 || r.status === 404) throw new PairingGone();
  if (!r.ok) throw new Error(`relay refused new code: ${r.status}`);
  const j = (await r.json()) as { code: string; codeExpiresAt: number };
  const claim = p.secure ? newClaim(j.codeExpiresAt) : undefined;
  return { link: pairingUrl({ relayUrl: p.relayUrl, pair: p.pair, code: j.code, bridgePub, secure: p.secure, secret: claim?.secret }), claim };
}

/** The address agents that run elsewhere use to reach the person. The phone can replace it too, so the relay knows best. */
export async function agentAddress(p: PairState, renew = false): Promise<string> {
  const r = await fetch(`${p.relayUrl}/v0/pairs/${p.pair}/mcp-url`, { method: renew ? "POST" : "GET", headers: { authorization: `Bearer ${p.bridgeToken}` } });
  const j = (await r.json().catch(() => ({}))) as { mcpUrl?: string };
  if (!r.ok || !j.mcpUrl) throw new Error(`the relay answered ${r.status}`);
  return currentAddress(j.mcpUrl);
}

const VIRTUAL = /vethernet|wsl|hyper-v|virtualbox|vmware|vbox|docker|br-|veth|utun|tun|tap|wg|wireguard|pia|vpn|nord|proton|mullvad|expressvpn|openvpn|tailscale|zerotier|hamachi|loopback|bluetooth/i;

/**
 * This machine's LAN IPv4 addresses, best first: real Wi-Fi/Ethernet before
 * virtual adapters (WSL, Hyper-V, Docker, VPNs), 192.168.x before 10.x before 172.16-31.x.
 */
export function lanAddresses(ifaces: ReturnType<typeof networkInterfaces> = networkInterfaces()): string[] {
  const rank = (name: string, ip: string) =>
    (VIRTUAL.test(name) ? 100 : 0) + (/^192\.168\./.test(ip) ? 0 : /^10\./.test(ip) ? 1 : /^172\.(1[6-9]|2\d|3[01])\./.test(ip) ? 2 : /^169\.254\./.test(ip) ? 50 : 3) + (/wi-?fi|wlan|wl|en0/i.test(name) ? -0.5 : 0);
  return Object.entries(ifaces)
    .flatMap(([name, list]) => (list ?? []).filter((a) => a.family === "IPv4" && !a.internal).map((a) => ({ name, ip: a.address })))
    .sort((a, b) => rank(a.name, a.ip) - rank(b.name, b.ip))
    .map((a) => a.ip);
}

/** Best guess at this machine's LAN address, for --local mode. */
export function lanAddress(): string {
  return lanAddresses()[0] ?? "127.0.0.1";
}
