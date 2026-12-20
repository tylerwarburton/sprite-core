import { createSign } from "node:crypto";
import { readFileSync } from "node:fs";

export interface PushPayload { pair: string; id: string; type: string; agent?: string; summary?: string }

export interface Pusher {
  send(tokens: string[], payload: PushPayload): Promise<void>;
}

/** Records pushes; used in tests and when no FCM credentials are configured. */
export class MemoryPusher implements Pusher {
  sent: { tokens: string[]; payload: PushPayload }[] = [];
  async send(tokens: string[], payload: PushPayload) {
    this.sent.push({ tokens, payload });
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

  constructor(serviceAccountJson: string, private fetchImpl: typeof fetch = fetch) {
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
    const enc = (o: object) => Buffer.from(JSON.stringify(o)).toString("base64url");
    const unsigned = `${enc({ alg: "RS256", typ: "JWT" })}.${enc({
      iss: this.sa.client_email,
      scope: "https://www.googleapis.com/auth/firebase.messaging",
      aud: tokenUri,
      iat: now,
      exp: now + 3600,
    })}`;
    const sig = createSign("RSA-SHA256").update(unsigned).sign(this.sa.private_key).toString("base64url");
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

  async send(tokens: string[], payload: PushPayload) {
    if (!tokens.length) return;
    const at = await this.accessToken();
    const data: Record<string, string> = {};
    for (const [k, v] of Object.entries(payload)) if (v !== undefined) data[k] = String(v);
    await Promise.all(
      tokens.map((token) =>
        this.fetchImpl(`https://fcm.googleapis.com/v1/projects/${this.sa.project_id}/messages:send`, {
          method: "POST",
          headers: { authorization: `Bearer ${at}`, "content-type": "application/json" },
          body: JSON.stringify({ message: { token, data, android: { priority: "high", ttl: "86400s" } } }),
        }).then((r) => {
          if (!r.ok) console.warn(`[relay] FCM send failed (${r.status}) for one token`);
        }),
      ),
    );
  }
}
