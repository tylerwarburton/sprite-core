/**
 * How the relay keeps what it has to read in passing: locked, so that its storage and the copies its host
 * makes of it are of no use alone.
 *
 * Each pairing has a key pair. The public half lies open and locks things. The private half is kept only
 * wrapped, once for each secret that may open it: the tokens of the computer and the phone, the pairing code,
 * the key in the agents' address, and the tokens of agents that signed in. Those secrets are kept as hashes.
 * So the relay can open something only while somebody who has one of them is asking.
 */
import { xchacha20poly1305 } from "@noble/ciphers/chacha.js";
import { hkdf } from "@noble/hashes/hkdf.js";
import { sha256 } from "@noble/hashes/sha2.js";
import { randomBytes } from "node:crypto";
import { b64u, openSealed, sealBody } from "./crypto.js";
import type { SealedEncBody } from "./envelope.js";

const utf8 = (s: string) => new TextEncoder().encode(s);

/** Constant-time string compare for secrets (tokens, codes, MCP secrets). Works on Node and Workers. */
export function sameSecret(a: string | undefined | null, b: string | undefined | null): boolean {
  if (typeof a !== "string" || typeof b !== "string" || !a || a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}

export const hash = (s: string) => b64u.enc(sha256(utf8(s)));

/** Locked with a secret both sides have. Only for long random secrets: nothing here slows down guessing. */
export interface Wrapped { n: string; c: string }
const keyOf = (secret: string) => hkdf(sha256, utf8(secret), undefined, utf8("opencoms/stored"), 32);

export function wrap(secret: string, text: string): Wrapped {
  const n = new Uint8Array(randomBytes(24));
  return { n: b64u.enc(n), c: b64u.enc(xchacha20poly1305(keyOf(secret), n).encrypt(utf8(text))) };
}
export const unwrap = (secret: string, w: Wrapped) => new TextDecoder().decode(xchacha20poly1305(keyOf(secret), b64u.dec(w.n)).decrypt(b64u.dec(w.c)));

/** A secret that opens the pairing's private key: only its hash, and that key wrapped with it. */
export interface Held { hash: string; key: Wrapped }
export const hold = (secret: string, key: string): Held => ({ hash: hash(secret), key: wrap(secret, key) });

/** The private key, or null when it's another secret. */
export function unlock(held: Held | undefined, secret: string | undefined | null): string | null {
  return held && secret && sameSecret(held.hash, hash(secret)) ? unwrap(secret, held.key) : null;
}

/** Locked with a public key. */
export type Locked = SealedEncBody;
const header = (pair: string) => ({ v: 0 as const, id: "", ts: 0, pair, from: "relay" as const, type: "stored" });
export const lock = (pub: string, pair: string, value: unknown): Locked => sealBody(pub, header(pair), value);
export const open = <T>(key: string, pair: string, locked: Locked): T => openSealed<T>(key, { ...header(pair), body: locked });
