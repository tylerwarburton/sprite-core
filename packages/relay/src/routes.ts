/**
 * What a pairing answers over HTTP and WebSocket, for both relays: the Node one
 * (server.ts) and the hosted one (worker/worker.ts). They find the pairing and
 * keep it; everything a phone or computer can ask of it is here.
 */
import { makeEnvelope, validateEnvelope, type Envelope } from "./envelope.js";
import type { Hub } from "./hub.js";
import { answerConnection, connections } from "./oauth.js";
import { authInPair, claimCode, keepWaiting, mcpSecret, refreshCode, removeDevice, renewMcpSecret, type NewPair, type PairRecord, type Side } from "./store.js";

export interface PairHost {
  hub: Hub;
  mcpUrl(pair: PairRecord, secret: string): string;
  /** the address without a key, where agents sign in */
  plainMcpUrl(pair: PairRecord): string;
  /** The pair record changed: keep it. */
  save(): void;
  /** Unlinked: delete the pairing and everything in it. */
  forget(): void | Promise<void>;
  /** The pairing was deleted, or nobody waits for this answer any more. */
  gone?(): boolean;
  log?(m: string): void;
}

export interface PairRequest {
  method: string;
  /** the part after /v0/pairs/:pair/ */
  action?: string;
  token?: string;
  /** seconds to wait for mail (GET envelopes) */
  wait?: string | null;
  json(): Promise<unknown>;
}

export interface Answer { status: number; body?: unknown }

const answer = (status: number, body: unknown): Answer => ({ status, body });
const otherSide = (side: Side): Side => (side === "device" ? "bridge" : "device");

/** What POST /v0/pairs asks for, or why it can't have it. */
export function newPairOptions(body: unknown, allowInsecure: boolean): { secure: boolean; bridgePub?: string } | Answer {
  const b = body as { bridgePub?: string; secure?: boolean } | undefined;
  const secure = b?.secure !== false;
  if (!secure && !allowInsecure) return answer(400, { error: "this relay requires end-to-end encrypted pairs" });
  if (secure && !b?.bridgePub) return answer(400, { error: "bridgePub required for secure pairs" });
  return { secure, bridgePub: b?.bridgePub };
}

export const newPairAnswer = ({ pair: p, bridgeToken, code }: NewPair, mcpUrl: string): Answer =>
  answer(201, { pair: p.id, bridgeToken, code, codeExpiresAt: p.codeExpiresAt, mcpUrl, secure: p.secure });

/** Phones up to app 0.1.1173 send their model. It isn't kept or passed on. */
const DEVICE_NAME = "phone";

/** /v0/pairs/:pair and everything below it. */
export async function routePair(h: PairHost, pair: PairRecord, req: PairRequest): Promise<Answer> {
  const { hub } = h;
  const { method, action } = req;

  // POST claim: the phone joins with the one-time code, so it has no token yet
  if (method === "POST" && action === "claim") {
    const b = (await req.json()) as { code?: string; devicePub?: string } | undefined;
    if (pair.secure && !b?.devicePub) return answer(400, { error: "devicePub required for secure pairs" });
    const r = claimCode(pair, String(b?.code ?? ""), { devicePub: b?.devicePub });
    if (r === "bad-code") return answer(403, { error: "pairing code is wrong, used, or expired; show a new QR" });
    h.save();
    h.log?.(`a phone joined ${pair.id}`);
    // Tell the bridge (cleartext pair.done from "relay"; contains only the device public key).
    hub.deliver(pair, "bridge", makeEnvelope({ pair: pair.id, from: "relay", type: "pair.done", body: { deviceName: DEVICE_NAME, devicePub: r.device.devicePub ?? null } }));
    return answer(200, { deviceToken: r.token, pair: pair.id, secure: pair.secure, bridgePub: pair.bridgePub ?? null });
  }

  const auth = authInPair(pair, req.token);
  if (!auth) return answer(401, { error: "bad token" });
  if (keepWaiting(pair)) h.save();
  const { side, key } = auth;
  const other = otherSide(side);
  const online = () => ({ [`${other}Online`]: hub.isOnline(pair.id, other) });

  if (method === "POST" && action === "envelopes") {
    const b = await req.json();
    const list = (Array.isArray(b) ? b : [b]) as Envelope[];
    const accepted: string[] = [];
    const rejected: { id?: string; error: string }[] = [];
    for (const env of list) {
      const err = validateEnvelope(env) ?? hub.accept(pair, side, env);
      if (err) rejected.push({ id: env?.id, error: err });
      else accepted.push(env.id);
    }
    return answer(rejected.length && !accepted.length ? 400 : 200, { accepted, rejected, ...online() });
  }

  // GET envelopes?wait=25 (long poll)
  if (method === "GET" && action === "envelopes") {
    const deadline = Date.now() + Math.min(Number(req.wait ?? 0) || 0, 55) * 1000;
    let pending = hub.waiting(pair.id, side);
    while (!pending.length && Date.now() < deadline) {
      await new Promise((r) => setTimeout(r, 100));
      if (h.gone?.()) break;
      pending = hub.waiting(pair.id, side);
    }
    return answer(200, { envelopes: pending, ...online() });
  }

  if (method === "POST" && action === "ack") {
    const b = (await req.json()) as { ids?: string[] } | undefined;
    hub.ack(pair.id, side, Array.isArray(b?.ids) ? b.ids.map(String) : []);
    return answer(200, { ok: true });
  }

  if (method === "POST" && action === "push-token" && side === "device") {
    const b = (await req.json()) as { token?: string } | undefined;
    if (!b?.token) return answer(400, { error: "token required" });
    if (!pair.pushTokens.includes(b.token)) pair.pushTokens = [...pair.pushTokens.slice(-4), b.token];
    h.save();
    return answer(200, { ok: true });
  }

  // POST leave {pushToken?}: this phone unlinked itself
  if (method === "POST" && action === "leave" && auth.device) {
    const b = (await req.json()) as { pushToken?: string } | undefined;
    if (removeDevice(pair, auth.device, b?.pushToken)) {
      hub.clear(pair.id, "device");
      hub.clearMcpInbox(pair.id);
    }
    h.save();
    return answer(200, { ok: true });
  }

  // POST code: the bridge wants a fresh one-time code (to show the QR again)
  if (method === "POST" && action === "code" && side === "bridge") {
    const code = refreshCode(pair, key);
    h.save();
    return answer(200, { code, codeExpiresAt: pair.codeExpiresAt });
  }

  // The address agents use (/mcp/<pair>/<secret>). GET shows it, POST makes a new one, for when it leaked.
  if (action === "mcp-url" && (method === "GET" || method === "POST")) {
    if (method === "POST") {
      renewMcpSecret(pair, key);
      h.save();
      h.log?.(`pair ${pair.id} has a new address for agents`);
    }
    return answer(200, { mcpUrl: h.mcpUrl(pair, mcpSecret(pair, key)) });
  }

  // Who may use the address without a key. Only the phone says so: an agent on the computer could allow itself.
  // Phones from before the number was typed ask for "connections". They get 404 and keep using the address with a key.
  if (action === "sign-ins" && side === "device" && (method === "GET" || method === "POST")) {
    if (method === "POST") {
      const done = answerConnection(pair, (await req.json()) as object | undefined, key);
      if (done === "gone") return answer(404, { error: "no such request, it may have expired" });
      h.save();
      if (done === "wrong number") return answer(403, { error: done });
    }
    return answer(200, connections(pair, h.plainMcpUrl(pair), key));
  }

  if (method === "GET" && !action) {
    return answer(200, {
      pair: pair.id, secure: pair.secure, devices: pair.devices.map((d) => ({ name: DEVICE_NAME, hasKey: !!d.devicePub })),
      bridgeOnline: hub.isOnline(pair.id, "bridge"), deviceOnline: hub.isOnline(pair.id, "device"),
      mcpUrl: side === "bridge" ? h.mcpUrl(pair, mcpSecret(pair, key)) : undefined,
    });
  }

  // DELETE: unlink (either side) revokes everything
  if (method === "DELETE" && !action) {
    for (const s of ["bridge", "device"] as const) hub.clear(pair.id, s);
    await h.forget();
    h.log?.(`pair ${pair.id} unlinked`);
    return answer(200, { ok: true });
  }

  return answer(404, { error: "not found" });
}

/** One WebSocket frame from a phone or computer. Returns what to send back, if anything. */
export function onFrame(hub: Hub, pair: PairRecord, side: Side, data: string): object | undefined {
  let msg: unknown;
  try {
    msg = JSON.parse(data);
  } catch {
    return { ctl: "error", error: "invalid JSON" };
  }
  const m = msg as { ctl?: string; ids?: string[] };
  if (m.ctl === "ack") return void hub.ack(pair.id, side, Array.isArray(m.ids) ? m.ids.map(String) : []);
  if (m.ctl === "ping") return { ctl: "pong", otherOnline: hub.isOnline(pair.id, otherSide(side)) };
  const err = validateEnvelope(msg) ?? hub.accept(pair, side, msg as Envelope);
  return err ? { ctl: "nack", id: (msg as Envelope)?.id, error: err } : { ctl: "accepted", id: (msg as Envelope).id };
}
