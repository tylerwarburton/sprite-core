/**
 * End-to-end body encryption (SPEC.md §3), suite "x1":
 *   key = HKDF-SHA256(ikm = X25519(myPriv, theirPub), salt = utf8(pairId), info = "opencoms/x1"), 32 bytes
 *   body = XChaCha20-Poly1305(key, nonce = 24 random bytes, aad = "v|id|pair|from|type")
 * Sealed variant "x1s" (relay MCP -> device): fresh ephemeral X25519 key per envelope, ephemeral pub in `e`.
 * All binary values are base64url without padding. Compatible with libsodium
 * (crypto_scalarmult + crypto_aead_xchacha20poly1305_ietf) plus any HKDF.
 */
import { x25519 } from "@noble/curves/ed25519.js";
import { xchacha20poly1305 } from "@noble/ciphers/chacha.js";
import { hkdf } from "@noble/hashes/hkdf.js";
import { sha256 } from "@noble/hashes/sha2.js";
import { randomBytes } from "node:crypto";
import { aadFor, type Envelope, type SealedEncBody, type SharedEncBody } from "./envelope.js";

export const b64u = {
  enc: (b: Uint8Array) => Buffer.from(b).toString("base64url"),
  dec: (s: string) => new Uint8Array(Buffer.from(s, "base64url")),
};

export interface KeyPair { priv: string; pub: string }

export function generateKeyPair(): KeyPair {
  const priv = x25519.utils.randomSecretKey();
  return { priv: b64u.enc(priv), pub: b64u.enc(x25519.getPublicKey(priv)) };
}

export function deriveKey(myPriv: string, theirPub: string, pairId: string): Uint8Array {
  const shared = x25519.getSharedSecret(b64u.dec(myPriv), b64u.dec(theirPub));
  return hkdf(sha256, shared, new TextEncoder().encode(pairId), new TextEncoder().encode("opencoms/x1"), 32);
}

type Header = Pick<Envelope, "v" | "id" | "pair" | "from" | "type">;

export function encryptBody(key: Uint8Array, header: Header, body: unknown): SharedEncBody {
  const n = new Uint8Array(randomBytes(24));
  const c = xchacha20poly1305(key, n, aadFor(header)).encrypt(new TextEncoder().encode(JSON.stringify(body)));
  return { $enc: "x1", n: b64u.enc(n), c: b64u.enc(c) };
}

export function decryptBody<B = unknown>(key: Uint8Array, env: Envelope): B {
  const b = env.body as SharedEncBody;
  if (!b || b.$enc !== "x1") throw new Error("body is not x1-encrypted");
  const pt = xchacha20poly1305(key, b64u.dec(b.n), aadFor(env)).decrypt(b64u.dec(b.c));
  return JSON.parse(new TextDecoder().decode(pt)) as B;
}

export function sealBody(recipientPub: string, header: Header, body: unknown): SealedEncBody {
  const eph = generateKeyPair();
  const key = deriveKey(eph.priv, recipientPub, header.pair);
  const inner = encryptBody(key, header, body);
  return { $enc: "x1s", e: eph.pub, n: inner.n, c: inner.c };
}

export function openSealed<B = unknown>(recipientPriv: string, env: Envelope): B {
  const b = env.body as SealedEncBody;
  if (!b || b.$enc !== "x1s") throw new Error("body is not x1s-sealed");
  const key = deriveKey(recipientPriv, b.e, env.pair);
  return decryptBody<B>(key, { ...env, body: { $enc: "x1", n: b.n, c: b.c } });
}

export function randomToken(bytes = 24): string {
  return b64u.enc(new Uint8Array(randomBytes(bytes)));
}
