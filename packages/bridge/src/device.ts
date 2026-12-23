import { generateKeyPair, makeEnvelope, type AgentInfo, type AgentsListResultBody, type AgentMsgBody, type Envelope, type From, type KeyPair } from "@opencoms/relay";
import { BodyCrypto, RelayLink } from "./link.js";
import { pairProof } from "./pair-proof.js";

export interface PairingInfo { relayUrl: string; pair: string; code: string; bridgePub?: string; secure: boolean; /** QR-only secret for pair.accept; never sent to the relay */ secret?: string }

/** Parse the QR payload `opencoms://pair?r=..&p=..&c=..&k=..&e=0|1&s=..`. */
export function parsePairingUrl(s: string): PairingInfo {
  const u = new URL(s.trim());
  if (u.protocol !== "opencoms:") throw new Error("not an opencoms:// pairing link");
  const r = u.searchParams.get("r");
  const p = u.searchParams.get("p");
  const c = u.searchParams.get("c");
  if (!r || !p || !c) throw new Error("pairing link is missing r, p or c");
  return { relayUrl: r.replace(/\/$/, ""), pair: p, code: c, bridgePub: u.searchParams.get("k") ?? undefined, secure: u.searchParams.get("e") !== "0", secret: u.searchParams.get("s") ?? undefined };
}

export function pairingUrl(i: PairingInfo): string {
  const q = new URLSearchParams({ r: i.relayUrl, p: i.pair, c: i.code, e: i.secure ? "1" : "0" });
  if (i.bridgePub) q.set("k", i.bridgePub);
  if (i.secret) q.set("s", i.secret);
  return `opencoms://pair?${q}`;
}

/**
 * A device as the relay sees it. Used by tests (fake device) and by
 * `opencoms simulate`, a terminal stand-in for the phone app. It does exactly
 * what the Android app must do.
 */
export class DeviceClient {
  link!: RelayLink;
  crypto!: BodyCrypto;
  inbox: Envelope[] = [];
  private listeners = new Set<(e: Envelope) => void>();
  constructor(public info: PairingInfo, public token: string, public keys: KeyPair, public from: From = "phone") {}

  static async claim(link: string | PairingInfo, deviceName = "simulator", from: From = "phone"): Promise<DeviceClient> {
    const info = typeof link === "string" ? parsePairingUrl(link) : link;
    const keys = generateKeyPair();
    const r = await fetch(`${info.relayUrl}/v0/pairs/${info.pair}/claim`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ code: info.code, deviceName, devicePub: keys.pub }),
    });
    const j = (await r.json()) as { deviceToken?: string; error?: string };
    if (!r.ok || !j.deviceToken) throw new Error(`pairing failed: ${j.error ?? r.status}`);
    const d = new DeviceClient(info, j.deviceToken, keys, from);
    await d.connect();
    if (info.secure && info.secret && info.bridgePub) {
      const proof = pairProof({ secret: info.secret, pair: info.pair, bridgePub: info.bridgePub, devicePub: keys.pub });
      await d.link.send(makeEnvelope({ pair: info.pair, from, type: "pair.accept", body: { devicePub: keys.pub, proof } }));
    }
    return d;
  }

  async connect() {
    this.crypto = new BodyCrypto(this.info.secure, this.info.pair, this.keys.priv, this.info.bridgePub, "device");
    this.link = new RelayLink({
      relayUrl: this.info.relayUrl,
      pair: this.info.pair,
      token: this.token,
      onEnvelope: (raw) => {
        const env = this.crypto.open(raw);
        this.inbox.push(env);
        for (const l of this.listeners) l(env);
      },
    });
    await this.link.connect();
  }

  onEnvelope(fn: (e: Envelope) => void) {
    this.listeners.add(fn);
    return () => this.listeners.delete(fn);
  }

  /** Resolve with the next envelope matching pred (checks already-received ones first). */
  next<B = unknown>(pred: (e: Envelope) => boolean, timeoutMs = 10_000): Promise<Envelope<B>> {
    const i = this.inbox.findIndex(pred);
    if (i >= 0) return Promise.resolve(this.inbox.splice(i, 1)[0] as Envelope<B>);
    return new Promise((resolve, reject) => {
      const t = setTimeout(() => {
        off();
        reject(new Error("timed out waiting for envelope"));
      }, timeoutMs);
      const off = this.onEnvelope((e) => {
        if (!pred(e)) return;
        clearTimeout(t);
        off();
        this.inbox.splice(this.inbox.indexOf(e), 1);
        resolve(e as Envelope<B>);
      });
    });
  }

  async send<B>(type: string, body: B, extra: { agent?: string; thread?: string } = {}) {
    const env = makeEnvelope({ pair: this.info.pair, from: this.from, type, body, ...extra });
    await this.link.send(this.crypto.seal(env));
    return env;
  }

  async agents(): Promise<AgentInfo[]> {
    await this.send("agents.list", {});
    return (await this.next<AgentsListResultBody>((e) => e.type === "agents.list.result")).body.agents;
  }

  /** Send a message and wait for the agent's reply. */
  async chat(text: string, agent: string, o: { thread?: string; timeoutMs?: number } = {}): Promise<Envelope<AgentMsgBody>> {
    const sent = await this.send("msg.user", { text }, { agent, thread: o.thread });
    return this.next<AgentMsgBody>((e) => e.type === "msg.agent" && (e.body as AgentMsgBody).replyTo === sent.id, o.timeoutMs ?? 120_000);
  }

  close() {
    this.link?.close();
  }
}
