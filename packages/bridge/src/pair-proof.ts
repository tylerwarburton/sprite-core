import { createHmac, randomBytes, timingSafeEqual } from "node:crypto";

/**
 * Proof that the phone behind a device key really read our QR code (SPEC.md §6).
 * The QR carries a secret the relay never sees; the phone answers with an HMAC
 * over its own public key. Without it a dishonest relay could swap in its key.
 */
export interface Claim {
  /** the QR's `s`, base64url */
  secret: string;
  expiresAt: number;
}

export const newClaim = (expiresAt: number): Claim => ({ secret: randomBytes(32).toString("base64url"), expiresAt });

export interface ProofParts { secret: string; pair: string; bridgePub: string; devicePub: string }

export function pairProof(p: ProofParts): string {
  return createHmac("sha256", Buffer.from(p.secret, "base64url")).update(`opencoms/pair1|${p.pair}|${p.bridgePub}|${p.devicePub}`).digest("base64url");
}

export function proofMatches(p: ProofParts, proof: unknown): boolean {
  if (typeof proof !== "string") return false;
  const a = Buffer.from(proof);
  const b = Buffer.from(pairProof(p));
  return a.length === b.length && timingSafeEqual(a, b);
}
