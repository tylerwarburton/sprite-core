import WebSocket from "ws";
import { decryptBody, deriveKey, encryptBody, isEncBody, openSealed, type Envelope } from "@opencoms/relay";

/** About the computer itself: agent and thread mean nothing here. A computer that went back to an older version can still be updated with these. */
const NO_AGENT = /^setup\./;

/**
 * Encrypts/decrypts envelope bodies for one side of a pairing (suite x1).
 * Anyone who knows a public key can make a sealed (x1s) body for it, so only a
 * device takes those, and only from the relay's MCP endpoint. The bridge takes
 * nothing but bodies made with the paired phone's shared key.
 *
 * A body that carries `h` also proves its agent, thread and time. Older versions send none, so a body without is
 * taken until this peer has sent its first one with. After that, a missing `h` means somebody took it off.
 */
export class BodyCrypto {
  /** this peer has sent `h` before. Reset by setPeer; whoever keeps the pairing keeps this too */
  proves = false;
  onProves?: () => void;
  private key: Uint8Array | null = null;
  constructor(public secure: boolean, private pairId: string, private myPriv?: string, peerPub?: string, private side: "bridge" | "device" = "bridge") {
    if (secure && myPriv && peerPub) this.setPeer(peerPub);
  }
  setPeer(peerPub: string) {
    this.proves = false;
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
      const body = decryptBody<B>(this.key, env);
      if ((b as { h?: string }).h !== undefined) {
        if (!this.proves) {
          this.proves = true;
          try {
            this.onProves?.();
          } catch {
            // It couldn't be saved. The message itself is fine, and the next start learns this again.
          }
        }
      } else if (this.proves && !NO_AGENT.test(env.type)) throw new Error(`refusing ${env.type}: nothing proves which agent it is for`);
      return { ...env, body };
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
  /** Asked before connecting again: the relay's new address, if it has one. */
  move?: () => Promise<string | undefined>;
  /** Return false to leave the envelope for the bridge it's meant for (it isn't acked). */
  onEnvelope: (env: Envelope) => Promise<void | boolean> | void | boolean;
  onState?: (s: "open" | "closed") => void;
  /** how often to check that the connection is still alive */
  pingMs?: number;
  /** how long connecting may take before it starts over */
  connectMs?: number;
  log?: (m: string) => void;
}

/** The longest wait before asking a relay again that turned us away. */
const REFUSED_MAX_MS = 5 * 60_000;
/** How long a message is worth sending again. */
const RESEND_MS = 60 * 60_000;
/** One that was never sent waits longer: a laptop may sleep all night. */
const KEEP_MS = 24 * 60 * 60_000;

/**
 * Outbound WebSocket to the relay with automatic reconnect. Envelopes are
 * acked only after the handler finishes, so nothing is lost on a crash.
 * Sends fall back to HTTP POST while the socket is down.
 */
export class RelayLink {
  private ws: WebSocket | null = null;
  private closed = false;
  private backoff = 500;
  /** Times in a row the relay answered but let nobody in: full, or in trouble. */
  private refused = 0;
  private seen = new Set<string>();
  private handling = new Set<string>();
  /** Sent, but the relay hasn't said it has them. A dead connection swallows messages without an error. Without `ws`: not sent at all yet. */
  private unconfirmed = new Map<string, { text: string; ws?: WebSocket; at: number }>();
  constructor(private o: LinkOptions) {}

  setOnState(fn: (s: "open" | "closed") => void) {
    this.o.onState = fn;
  }

  get open() {
    return this.ws?.readyState === WebSocket.OPEN;
  }

  /** Something waits here for a connection, and a restart would lose it. */
  get holding() {
    return [...this.unconfirmed.values()].some((m) => !m.ws && Date.now() - m.at <= KEEP_MS);
  }

  connect(): Promise<void> {
    return new Promise((resolve) => {
      const url = `${this.o.relayUrl.replace(/^http/, "ws").replace(/\/$/, "")}/v0/ws`;
      const ws = new WebSocket(url, { handshakeTimeout: this.o.connectMs ?? 15_000, headers: { authorization: `Bearer ${this.o.token}` } });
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
        this.refused = 0;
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
        // Every computer coming back every few seconds would keep a full relay full.
        const wait = opened || !this.refused ? this.backoff : Math.min(1000 * 2 ** this.refused, REFUSED_MAX_MS) * (0.75 + Math.random() / 2);
        this.backoff = Math.min(this.backoff * 2, 15_000);
        setTimeout(async () => {
          // Moving can wait, connecting can't: a full disk, for example, must not end the program here.
          this.o.relayUrl = (await this.o.move?.().catch(() => undefined)) ?? this.o.relayUrl;
          if (this.closed) return resolve();
          await this.connect();
          if (!opened) resolve();
        }, wait);
      });
      ws.on("error", (e) => {
        const status = Number(/server response: (\d+)/.exec(e.message)?.[1]);
        if (!status) {
          this.refused = 0;
          return this.o.log?.(`relay connection error: ${e.message}`);
        }
        this.refused++;
        if (status !== 429 && status !== 503) this.o.log?.(`relay connection error: ${e.message}`);
        else if (this.refused === 1) this.o.log?.("The OpenComs relay is full right now. Your computer is fine. This keeps trying by itself.");
      });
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
      if (Date.now() - m.at > (m.ws ? RESEND_MS : KEEP_MS)) {
        if (!m.ws) this.o.log?.("an answer that couldn't be sent for a day was dropped");
        this.unconfirmed.delete(id);
      } else if (m.ws !== ws) {
        if (!m.ws) m.at = Date.now();
        m.ws = ws;
        ws.send(m.text);
      }
    }
  }

  private ack(ids: string[]) {
    if (this.open) this.ws!.send(JSON.stringify({ ctl: "ack", ids }));
  }

  /** Throws when it can't be sent now. With `keep`, one the relay can't take right now goes out with the next connection instead. */
  async send(env: Envelope, keep = false): Promise<void> {
    const text = JSON.stringify(env);
    if (this.open) {
      this.unconfirmed.set(env.id, { text, ws: this.ws!, at: Date.now() });
      this.ws!.send(text);
      return;
    }
    let later = keep;
    try {
      const r = await fetch(`${this.o.relayUrl}/v0/pairs/${this.o.pair}/envelopes`, {
        method: "POST",
        headers: { "content-type": "application/json", authorization: `Bearer ${this.o.token}` },
        body: text,
      });
      if (r.ok) return;
      if (r.status < 500 && r.status !== 429) later = false; // it won't take it later either
      throw new Error(`relay refused envelope: ${r.status} ${await r.text()}`);
    } catch (e) {
      if (!later) throw e;
      if (this.open) return this.send(env, keep); // connected meanwhile
      this.unconfirmed.set(env.id, { text, at: Date.now() });
      this.o.log?.(`no connection to the relay, ${env.type} goes out once it's back`);
    }
  }

  close() {
    this.closed = true;
    this.ws?.close();
  }
}
