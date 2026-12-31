import { createHash } from "node:crypto";
import { mkdirSync, mkdtempSync, renameSync, rmSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { gunzipSync } from "node:zlib";
import { setTimeout as sleep } from "node:timers/promises";
import { bundleFromJSON } from "@sigstore/bundle";
import { TrustedRoot } from "@sigstore/protobuf-specs";
import { DEFAULT_MIRROR_URL, getTrustedRoot } from "@sigstore/tuf";
import seeds from "@sigstore/tuf/seeds.json" with { type: "json" };
import { toSignedEntity, toTrustMaterial, Verifier } from "@sigstore/verify";
import { configDir } from "../config.js";
import { installed, isVersion, newer, versionDir, versionsDir } from "./versions.js";

/**
 * Finding, checking and unpacking a release.
 *
 * What gets installed must have been built by this project's release workflow,
 * from the tag of that same version or, in the new repository, from main. npm
 * publishes a signed statement of that (provenance), so a stolen npm token alone can't push code to people's
 * computers. The package has no dependencies to install: every byte that will
 * run is covered by that one signature.
 */
const REGISTRY = "https://registry.npmjs.org/opencoms";
const MOVES_TO = "tylerwarburton/OpenComs";
/** Where releases are built: today's repository, and the one the project moves to. Spelled exactly as on GitHub: the signature tells OpenComs from opencoms. */
const REPOSITORIES = ["tylerwarburton/sprite-core", MOVES_TO];
const ISSUER = "https://token.actions.githubusercontent.com";
const PROVENANCE = "https://slsa.dev/provenance/v1";
const MAX_TARBALL = 50 * 1024 * 1024;

export interface Release {
  version: string;
  tarball: string;
  /** "sha512-<base64>" */
  integrity: string;
  attestations: string;
  /** set when this computer can't run it */
  problem?: string;
}

type Fetch = typeof fetch;

async function get(url: string, f: Fetch, accept = "application/json"): Promise<Response> {
  if (!url.startsWith("https://registry.npmjs.org/")) throw new Error("unexpected download address");
  const r = await f(url, { headers: { accept }, signal: AbortSignal.timeout(60_000) });
  if (!r.ok) throw new Error(`npm answered ${r.status}`);
  return r;
}

/** The published version, if it is newer than `current`. Never an older one, and never one marked as withdrawn. */
export async function findNewer(current: string, f: Fetch = fetch, node = process.versions.node): Promise<Release | null> {
  const doc = (await (await get(REGISTRY, f, "application/vnd.npm.install-v1+json")).json()) as any;
  const version = doc["dist-tags"]?.latest;
  const v = doc.versions?.[version];
  if (!isVersion(version) || !v || v.deprecated || !newer(version, current)) return null;
  const needs = Number(/^>=\s*(\d+)/.exec(v.engines?.node ?? "")?.[1] ?? 0);
  return {
    version,
    tarball: String(v.dist?.tarball),
    integrity: String(v.dist?.integrity),
    attestations: String(v.dist?.attestations?.url),
    ...(needs > parseInt(node, 10) ? { problem: `Version ${version} needs Node.js ${needs} or newer on this computer.` } : {}),
  };
}

/** Keys that Sigstore signs with: today's list, or the one this version shipped with if that can't be fetched. */
async function trustedRoot(): Promise<TrustedRoot> {
  try {
    const cachePath = join(configDir(), "sigstore");
    mkdirSync(cachePath, { recursive: true });
    return await getTrustedRoot({ cachePath });
  } catch {
    return shippedRoot();
  }
}

export function shippedRoot(): TrustedRoot {
  const b64 = (seeds as Record<string, { targets: Record<string, string> }>)[DEFAULT_MIRROR_URL]!.targets["trusted_root.json"]!;
  return TrustedRoot.fromJSON(JSON.parse(Buffer.from(b64, "base64").toString()));
}

/**
 * Who may have signed `version`: our release workflow, run on the tag of exactly that version. In the new
 * repository also on `main`, where only the owner can merge and each new version is released by itself.
 */
export function signers(version: string): RegExp {
  const quote = (t: string) => t.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const file = quote(".github/workflows/release-bridge.yml");
  return new RegExp(`^https://github\\.com/(?:(?:${REPOSITORIES.map(quote).join("|")})/${file}@refs/tags/${quote(`opencoms-v${version}`)}|${quote(MOVES_TO)}/${file}@refs/heads/main)$`);
}

/** Throws unless `integrity` is the package that our release workflow built as `version`. */
export function checkProvenance(r: Pick<Release, "version" | "integrity">, attestations: unknown, root: TrustedRoot) {
  const list = (attestations as { attestations?: { predicateType: string; bundle: unknown }[] })?.attestations ?? [];
  const found = list.find((a) => a.predicateType === PROVENANCE);
  if (!found) throw new Error("this release isn't signed by our build");
  const bundle = bundleFromJSON(found.bundle);
  new Verifier(toTrustMaterial(root)).verify(toSignedEntity(bundle), {
    subjectAlternativeName: signers(r.version),
    extensions: { issuer: ISSUER },
  });
  if (bundle.content.$case !== "dsseEnvelope") throw new Error("unexpected signature format");
  const said = JSON.parse(bundle.content.dsseEnvelope.payload.toString()) as { predicateType?: string; subject?: { name: string; digest: { sha512?: string } }[] };
  const hash = Buffer.from(/^sha512-([A-Za-z0-9+/=]+)$/.exec(r.integrity)?.[1] ?? "", "base64").toString("hex");
  const s = said.subject ?? [];
  if (said.predicateType !== PROVENANCE || hash.length !== 128 || s.length !== 1 || s[0]!.name !== `pkg:npm/opencoms@${r.version}` || s[0]!.digest.sha512 !== hash)
    throw new Error("the signature is for a different package");
}

/** Files of an npm tarball, without the leading "package/". */
export function untar(tgz: Buffer): Map<string, Buffer> {
  const tar = gunzipSync(tgz, { maxOutputLength: 4 * MAX_TARBALL });
  const files = new Map<string, Buffer>();
  const text = (b: Buffer) => b.toString("utf8").replace(/\0.*$/s, "");
  let pos = 0;
  while (pos + 512 <= tar.length && tar[pos] !== 0) {
    const h = tar.subarray(pos, pos + 512);
    const size = parseInt(text(h.subarray(124, 136)).trim(), 8);
    if (!(size >= 0) || pos + 512 + size > tar.length) throw new Error("damaged package");
    const type = String.fromCharCode(h[156]!);
    const prefix = text(h.subarray(345, 500));
    const name = (prefix ? prefix + "/" : "") + text(h.subarray(0, 100));
    const parts = name.split("/");
    // Only plain files under package/. Anything else (links, odd paths) doesn't belong in our package.
    if (type !== "0" && type !== "\0") throw new Error(`unexpected entry ${name}`);
    if (parts[0] !== "package" || parts.length < 2 || parts.some((p) => !p || p === "." || p === ".." || /[\\:]/.test(p))) throw new Error(`unexpected path ${name}`);
    files.set(parts.slice(1).join("/"), Buffer.from(tar.subarray(pos + 512, pos + 512 + size)));
    pos += 512 + Math.ceil(size / 512) * 512;
  }
  return files;
}

/** Download, check and unpack. After this, the version is in its folder, complete. */
export async function install(r: Release, o: { fetch?: Fetch; root?: () => Promise<TrustedRoot> } = {}) {
  if (installed().includes(r.version)) return;
  const f = o.fetch ?? fetch;
  const [statement, root] = await Promise.all([get(r.attestations, f).then((x) => x.json()), (o.root ?? trustedRoot)()]);
  checkProvenance(r, statement, root);
  const res = await get(r.tarball, f, "*/*");
  if (Number(res.headers.get("content-length") ?? 0) > MAX_TARBALL) throw new Error("the download is too big");
  const tgz = Buffer.from(await res.arrayBuffer());
  if ("sha512-" + createHash("sha512").update(tgz).digest("base64") !== r.integrity) throw new Error("the download doesn't match its signature");
  await unpack(r.version, untar(tgz));
}

export async function unpack(version: string, files: Map<string, Buffer>) {
  if (!files.has("dist/cli.js") || !files.has("package.json")) throw new Error("the package is incomplete");
  mkdirSync(versionsDir(), { recursive: true, mode: 0o700 });
  const tmp = mkdtempSync(join(versionsDir(), "new-"));
  try {
    for (const [name, data] of files) {
      const to = join(tmp, name);
      mkdirSync(dirname(to), { recursive: true });
      writeFileSync(to, data);
    }
    // Virus scanners on Windows hold new files open for a moment.
    for (let i = 0; ; i++) {
      try {
        renameSync(tmp, versionDir(version));
        return;
      } catch (e) {
        if (installed().includes(version)) return;
        if (i === 5) throw e;
        await sleep(500);
      }
    }
  } finally {
    rmSync(tmp, { recursive: true, force: true });
  }
}
