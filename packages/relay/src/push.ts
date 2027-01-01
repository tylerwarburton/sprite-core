import { readFileSync } from "node:fs";
import { p256 } from "@noble/curves/nist.js";

/** All that Google gets besides the phone's push address. It is the same for everyone and every message. */
const WAKE = { wake: "1" };

export interface Pusher {
  /** Resolves to the addresses that no longer exist, if any. */
  send(tokens: string[]): Promise<string[] | void>;
}

/** How an iPhone's or iPad's address is registered: this, then Apple's token in hex. Any other address is Firebase's. */
const APNS = "apns:";

/** Each address to its own service. One that isn't set up, or fails, doesn't keep the other from sending. */
export class PushRouter implements Pusher {
  constructor(private fcm: Pusher | null, private apns: Pusher | null, private log: (m: string) => void = (m) => console.warn(m)) {}

  async send(tokens: string[]) {
    const gone: string[] = [];
    const to = async (name: string, pusher: Pusher | null, list: string[]) => {
      if (!pusher || !list.length) return;
      try {
        gone.push(...((await pusher.send(list)) ?? []));
      } catch (e) {
        this.log(`[relay] ${name} push failed: ${(e as Error).message}`);
      }
    };
    await Promise.all([
      to("Firebase", this.fcm, tokens.filter((t) => !t.startsWith(APNS))),
      to("Apple", this.apns, tokens.filter((t) => t.startsWith(APNS))),
    ]);
    return gone;
  }
}

/** Records pushes; used in tests and when no FCM credentials are configured. */
export class MemoryPusher implements Pusher {
  sent: string[][] = [];
  async send(tokens: string[]): Promise<string[] | void> {
    this.sent.push(tokens);
  }
}

interface ServiceAccount { project_id: string; client_email: string; private_key: string; token_uri?: string }

/**
 * Firebase Cloud Messaging HTTP v1 sender. Sends a high-priority *data* message
 * that only means "fetch your mailbox now"; no message content leaves the relay.
 */
export class FcmPusher implements Pusher {
  private sa: ServiceAccount;
  private token: { value: string; exp: number } | null = null;

  constructor(serviceAccountJson: string, private fetchImpl: typeof fetch = (input, init) => fetch(input, init)) {
    this.sa = JSON.parse(serviceAccountJson) as ServiceAccount;
  }

  static fromEnv(): FcmPusher | null {
    const inline = process.env.FCM_SERVICE_ACCOUNT;
    const file = process.env.GOOGLE_APPLICATION_CREDENTIALS;
    if (inline) return new FcmPusher(inline);
    if (file) return new FcmPusher(readFileSync(file, "utf8"));
    return null;
  }

  private async accessToken(): Promise<string> {
    if (this.token && this.token.exp > Date.now() + 60_000) return this.token.value;
    const now = Math.floor(Date.now() / 1000);
    const tokenUri = this.sa.token_uri ?? "https://oauth2.googleapis.com/token";
    const enc = (o: object) => b64url(new TextEncoder().encode(JSON.stringify(o)));
    const unsigned = `${enc({ alg: "RS256", typ: "JWT" })}.${enc({
      iss: this.sa.client_email,
      scope: "https://www.googleapis.com/auth/firebase.messaging",
      aud: tokenUri,
      iat: now,
      exp: now + 3600,
    })}`;
    const sig = await signRs256(this.sa.private_key, unsigned);
    const res = await this.fetchImpl(tokenUri, {
      method: "POST",
      headers: { "content-type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion: `${unsigned}.${sig}` }),
    });
    if (!res.ok) throw new Error(`FCM auth failed: ${res.status}`);
    const j = (await res.json()) as { access_token: string; expires_in: number };
    this.token = { value: j.access_token, exp: Date.now() + j.expires_in * 1000 };
    return j.access_token;
  }

  async send(tokens: string[]) {
    const gone: string[] = [];
    if (!tokens.length) return gone;
    const at = await this.accessToken();
    await Promise.all(
      tokens.map((token) =>
        this.fetchImpl(`https://fcm.googleapis.com/v1/projects/${this.sa.project_id}/messages:send`, {
          method: "POST",
          headers: { authorization: `Bearer ${at}`, "content-type": "application/json" },
          body: JSON.stringify({ message: { token, data: WAKE, android: { priority: "high", ttl: "86400s" } } }),
        }).then(async (r) => {
          if (r.ok) return;
          // A 404 alone can also mean that the project is wrong.
          const said = (await r.json().catch(() => ({}))) as { error?: { details?: { errorCode?: string }[] } };
          if (r.status === 404 && said.error?.details?.some((d) => d.errorCode === "UNREGISTERED")) gone.push(token);
          else console.warn(`[relay] FCM send failed (${r.status}) for one token`);
        }),
      ),
    );
    return gone;
  }
}

/** All that Apple gets besides the device's push address. It is the same for everyone and every message; the app looks up what it is about. */
const ALERT = JSON.stringify({ aps: { alert: { title: "OpenComs", body: "You have a new message." }, sound: "default", "mutable-content": 1 } });

export interface ApnsSettings {
  /** The text of the .p8 file from Apple */
  APNS_KEY?: string;
  APNS_KEY_ID?: string;
  APNS_TEAM_ID?: string;
  /** The app's ID */
  APNS_TOPIC?: string;
}

/** Apple's push service. Apple holds silent pushes back, so this one shows. It accepts only HTTP/2: Node needs `http2Fetch` (http2.ts) for that. */
export class ApnsPusher implements Pusher {
  private secret: Promise<Uint8Array> | null = null;
  private token = { iat: 0, value: "" };

  constructor(
    private key: string, private keyId: string, private teamId: string, private topic: string,
    private fetchImpl: typeof fetch = (input, init) => fetch(input, init), private host = "https://api.push.apple.com",
  ) {}

  /** null when not all settings are there. */
  static from(s: ApnsSettings, fetchImpl?: typeof fetch): ApnsPusher | null {
    return s.APNS_KEY && s.APNS_KEY_ID && s.APNS_TEAM_ID && s.APNS_TOPIC
      ? new ApnsPusher(s.APNS_KEY, s.APNS_KEY_ID.trim(), s.APNS_TEAM_ID.trim(), s.APNS_TOPIC, fetchImpl)
      : null;
  }

  /**
   * Apple refuses a new token within 20 minutes of the last one on a connection, and one older than an hour. The hosted relay
   * runs as many small objects that may share a connection, so all of them have to make the very same token: the time is
   * rounded to half an hour, and noble signs the same text the same way each time, which WebCrypto doesn't.
   */
  private async bearer(now = Date.now()): Promise<string> {
    const iat = Math.floor(now / 1_800_000) * 1800;
    if (this.token.iat !== iat) {
      const enc = (o: object) => b64url(new TextEncoder().encode(JSON.stringify(o)));
      const unsigned = `${enc({ alg: "ES256", kid: this.keyId })}.${enc({ iss: this.teamId, iat })}`;
      const signature = p256.sign(new TextEncoder().encode(unsigned), await (this.secret ??= ecSecret(this.key)));
      this.token = { iat, value: `${unsigned}.${b64url(signature)}` };
    }
    return this.token.value;
  }

  async send(tokens: string[]) {
    const authorization = `bearer ${await this.bearer()}`;
    const gone: string[] = [];
    await Promise.all(
      tokens.map(async (token) => {
        const hex = token.slice(APNS.length);
        // It becomes part of an address.
        if (!/^[0-9a-f]{1,200}$/i.test(hex)) return void gone.push(token);
        const r = await this.fetchImpl(`${this.host}/3/device/${hex}`, {
          method: "POST",
          headers: {
            authorization, "apns-topic": this.topic, "apns-push-type": "alert", "apns-priority": "10",
            "apns-expiration": String(Math.floor(Date.now() / 1000) + 86_400), "content-type": "application/json",
          },
          body: ALERT,
        });
        if (r.ok) return void (await r.body?.cancel());
        const { reason } = (await r.json().catch(() => ({}))) as { reason?: string };
        if (r.status === 410 || reason === "BadDeviceToken") gone.push(token);
        else console.warn(`[relay] Apple refused a push (${r.status} ${reason ?? ""})`);
      }),
    );
    return gone;
  }
}

const der = (pem: string) => Buffer.from(pem.replace(/-----[^-]+-----/g, "").replace(/\s+/g, ""), "base64");

async function ecSecret(pem: string): Promise<Uint8Array> {
  const key = await crypto.subtle.importKey("pkcs8", der(pem), { name: "ECDSA", namedCurve: "P-256" }, true, ["sign"]);
  return Buffer.from(((await crypto.subtle.exportKey("jwk", key)) as JsonWebKey).d!, "base64url");
}

const b64url = (b: Uint8Array) => Buffer.from(b).toString("base64url");

/** RS256 with WebCrypto, so the same code runs on Node and Cloudflare Workers. */
async function signRs256(pem: string, data: string): Promise<string> {
  const key = await crypto.subtle.importKey("pkcs8", der(pem), { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]);
  return b64url(new Uint8Array(await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(data))));
}
