import WebSocket from "ws";
import { decryptBody, deriveKey, encryptBody, isEncBody, openSealed, type Envelope } from "@opencoms/relay";

/**
 * Encrypts/decrypts envelope bodies for one side of a pairing (suite x1).
 * Anyone who knows a public key can make a sealed (x1s) body for it, so only a
 * device takes those, and only from the relay's MCP endpoint. The bridge takes
 * nothing but bodies made with the paired phone's shared key.
 */
export class BodyCrypto {
  private key: Uint8Array | null = null;
  constructor(public secure: boolean, private pairId: string, private myPriv?: string, peerPub?: string, private side: "bridge" | "device" = "bridge") {
    if (secure && myPriv && peerPub) this.setPeer(peerPub);
  }
  setPeer(peerPub: string) {
    if (this.myPriv) this.key = deriveKey(this.myPriv, peerPub, this.pairId);
  }
  get ready() {
    return !this.secure || !!this.key;
  }
  seal<B>(env: Envelope<B>): Envelope {
    if (!this.secure) return env;
    if (!this.key) throw new Error("no peer key yet: pair a device first");
    return { ...env, body: encryptBody(this.key, env, env.body) };
  }
  /** Returns the cleartext envelope, or throws when a secure pair receives plaintext or bad ciphertext. */
  open<B = unknown>(env: Envelope): Envelope<B> {
    const b = env.body as { $enc?: string };
    if (b && b.$enc === "x1") {
      if (!this.key) throw new Error("encrypted envelope but no key");
      return { ...env, body: decryptBody<B>(this.key, env) };
    }
    if (b && b.$enc === "x1s") {
      if (this.side === "bridge" || env.from !== "mcp") throw new Error(`refusing a sealed ${env.type} from ${env.from}`);
      if (!this.myPriv) throw new Error("sealed envelope but no private key");
      return { ...env, body: openSealed<B>(this.myPriv, env) };
    }
    if (this.secure && !isEncBody(env.body) && !env.type.startsWith("pair.") && (this.side === "bridge" || env.from !== "mcp")) {
      throw new Error(`refusing plaintext ${env.type} on an encrypted pairing`);
    }
    return env as Envelope<B>;
  }
}

export interface LinkOptions {
  relayUrl: string;
  pair: string;
  token: string;
  /** Return false to leave the envelope for the bridge it's meant for (it isn't acked). */
  onEnvelope: (env: Envelope) => Promise<void | boolean> | void | boolean;
  onState?: (s: "open" | "closed") => void;
  /** how often to check that the connection is still alive */
  pingMs?: number;
  log?: (m: string) => void;
}

/** How long a message is worth sending again. */
const RESEND_MS = 60 * 60_000;

/**
 * Outbound WebSocket to the relay with automatic reconnect. Envelopes are
 * acked only after the handler finishes, so nothing is lost on a crash.
 * Sends fall back to HTTP POST while the socket is down.
 */
export class RelayLink {
  private ws: WebSocket | null = null;
  private closed = false;
  private backoff = 500;
  private seen = new Set<string>();
  private handling = new Set<string>();
  /** Sent, but the relay hasn't said it has them. A dead connection swallows messages without an error. */
  private unconfirmed = new Map<string, { text: string; ws: WebSocket; at: number }>();
  constructor(private o: LinkOptions) {}

  setOnState(fn: (s: "open" | "closed") => void) {
    this.o.onState = fn;
  }

  get open() {
    return this.ws?.readyState === WebSocket.OPEN;
  }

  connect(): Promise<void> {
    return new Promise((resolve) => {
      const url = `${this.o.relayUrl.replace(/^http/, "ws").replace(/\/$/, "")}/v0/ws?token=${encodeURIComponent(this.o.token)}`;
      const ws = new WebSocket(url);
      this.ws = ws;
      let opened = false;
      // A connection can die without a close (sleep, Wi-Fi change). Without this
      // check the bridge would sit on it and miss messages.
      let alive = true;
      const ping = setInterval(() => {
        if (ws.readyState !== WebSocket.OPEN) return;
        if (!alive) return ws.terminate();
        alive = false;
        ws.ping();
      }, this.o.pingMs ?? 10_000);
      ws.on("pong", () => (alive = true));
      ws.on("open", () => {
        opened = true;
        this.backoff = 500;
        this.resend(ws);
        this.o.onState?.("open");
        resolve();
      });
      ws.on("message", (data) => void this.onFrame(String(data)));
      ws.on("close", (code) => {
        clearInterval(ping);
        this.o.onState?.("closed");
        if (code === 4001) this.closed = true; // unlinked
        if (this.closed) return resolve();
        const wait = this.backoff;
        this.backoff = Math.min(this.backoff * 2, 15_000);
        setTimeout(() => void this.connect().then(() => !opened && resolve()), wait);
      });
      ws.on("error", (e) => this.o.log?.(`relay connection error: ${e.message}`));
    });
  }

  private async onFrame(raw: string) {
    let m: any;
    try {
      m = JSON.parse(raw);
    } catch {
      return;
    }
    if (m.ctl) {
      if (m.ctl === "accepted" || m.ctl === "nack") this.unconfirmed.delete(m.id);
      if (m.ctl === "nack") this.o.log?.(`relay rejected ${m.id}: ${m.error}`);
      return;
    }
    const env = m as Envelope;
    if (this.seen.has(env.id)) return this.ack([env.id]);
    // After a reconnect the relay sends unacked envelopes again; don't run one twice.
    if (this.handling.has(env.id)) return;
    this.handling.add(env.id);
    let mine: void | boolean = true;
    try {
      mine = await this.o.onEnvelope(env);
    } catch (e) {
      this.o.log?.(`handler error for ${env.type}: ${(e as Error).message}`);
    }
    this.handling.delete(env.id);
    if (mine === false) return;
    this.seen.add(env.id);
    if (this.seen.size > 2000) this.seen = new Set([...this.seen].slice(-1000));
    this.ack([env.id]);
  }

  /** Send again what an earlier connection may have lost. The phone drops a repeated id. */
  private resend(ws: WebSocket) {
    for (const [id, m] of this.unconfirmed) {
      if (Date.now() - m.at > RESEND_MS) this.unconfirmed.delete(id);
      else if (m.ws !== ws) {
        m.ws = ws;
        ws.send(m.text);
      }
    }
  }

  private ack(ids: string[]) {
    if (this.open) this.ws!.send(JSON.stringify({ ctl: "ack", ids }));
  }

  async send(env: Envelope) {
    if (this.open) {
      const text = JSON.stringify(env);
      this.unconfirmed.set(env.id, { text, ws: this.ws!, at: Date.now() });
      this.ws!.send(text);
      return;
    }
    const r = await fetch(`${this.o.relayUrl}/v0/pairs/${this.o.pair}/envelopes`, {
      method: "POST",
      headers: { "content-type": "application/json", authorization: `Bearer ${this.o.token}` },
      body: JSON.stringify(env),
    });
    if (!r.ok) throw new Error(`relay refused envelope: ${r.status} ${await r.text()}`);
  }

  close() {
    this.closed = true;
    this.ws?.close();
  }
}
