/**
 * Which relay the bridge talks to.
 *
 * Default: the project's hosted relay. Phone and bridge both dial out to it,
 * so pairing works through firewalls, VPNs and different networks with no
 * setup. `--local` keeps the old same-Wi-Fi relay inside the bridge as an
 * optional fast path; `--relay <url>` (or a saved relayUrl) uses your own.
 */

/** The project's hosted relay (Cloudflare Workers, packages/relay/worker). OPENCOMS_RELAY overrides it. */
export const HOSTED_RELAY_URL = "https://relay.opencoms.app";
/** What the same relay was called before. Pairings made there move by themselves (newAddress). Keep it running until none are left. */
export const FORMER_RELAY_URL = "https://opencoms-relay.tylerw9954.workers.dev";

/** The same address for agents, by the name the relay has now. */
export const currentAddress = (url: string) => (url.startsWith(`${FORMER_RELAY_URL}/`) ? HOSTED_RELAY_URL + url.slice(FORMER_RELAY_URL.length) : url);

/**
 * The relay's own address, for a pairing that still uses the former one. It is the same relay, so nobody pairs again.
 * Undefined when there is nothing to move, or while the relay can't be heard there to say that it knows this pairing.
 */
export async function newAddress(
  p: { relayUrl: string; pair: string; bridgeToken: string },
  { former = FORMER_RELAY_URL, now = HOSTED_RELAY_URL, timeoutMs = 6000 } = {},
): Promise<string | undefined> {
  if (p.relayUrl !== former) return undefined;
  try {
    const r = await fetch(`${now}/v0/pairs/${p.pair}`, { headers: { authorization: `Bearer ${p.bridgeToken}` }, redirect: "error", signal: AbortSignal.timeout(timeoutMs) });
    const j = (await r.json()) as { pair?: string } | null;
    return r.ok && j?.pair === p.pair ? now : undefined;
  } catch {
    return undefined;
  }
}

/** Told to use the former address (`--relay`, saved, or OPENCOMS_RELAY) after the pairing moved: that is the same relay, not another one. */
export const afterMove = (choice: RelayChoice, pairing: { relayUrl: string } | undefined): RelayChoice =>
  choice.mode !== "local" && choice.url === FORMER_RELAY_URL && pairing?.relayUrl !== FORMER_RELAY_URL ? { mode: "hosted", url: HOSTED_RELAY_URL } : choice;

export type RelayChoice = { mode: "local"; tunnel: boolean } | { mode: "hosted" | "custom"; url: string };

export function chooseRelay(
  flags: { local?: boolean; tunnel?: boolean; relay?: string },
  saved: string | undefined,
  hosted: string = process.env.OPENCOMS_RELAY ?? HOSTED_RELAY_URL,
): RelayChoice {
  const clean = (u: string) => u.trim().replace(/\/$/, "");
  if (flags.local || flags.tunnel) return { mode: "local", tunnel: !!flags.tunnel };
  if (flags.relay) return { mode: "custom", url: clean(flags.relay) };
  if (saved) return { mode: "custom", url: clean(saved) };
  if (hosted) return { mode: "hosted", url: clean(hosted) };
  return { mode: "local", tunnel: false };
}

/**
 * A paired computer stays on the hosted relay it was paired on. Otherwise an
 * update that moves HOSTED_RELAY_URL would unpair every phone.
 */
export function keepRelay(choice: RelayChoice, pairing: { relayUrl: string; deviceName?: string } | undefined, override = process.env.OPENCOMS_RELAY): RelayChoice {
  const at = pairing?.relayUrl;
  if (choice.mode !== "hosted" || override || !pairing?.deviceName || !at?.startsWith("https://") || /\.trycloudflare\.com$/.test(at)) return choice;
  return { mode: "hosted", url: at };
}

/** True when the relay answers /healthz like an OpenComs relay. */
export async function relayReachable(url: string, timeoutMs = 6000, fetchImpl: typeof fetch = fetch): Promise<boolean> {
  try {
    const r = await fetchImpl(`${url}/healthz`, { signal: AbortSignal.timeout(timeoutMs) });
    const j = (await r.json().catch(() => null)) as { service?: string } | null;
    return r.ok && j?.service === "opencoms-relay";
  } catch {
    return false;
  }
}
