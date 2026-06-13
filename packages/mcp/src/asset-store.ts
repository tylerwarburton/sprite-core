import { readFile } from "node:fs/promises";
import path from "node:path";
import type {
  CharacterManifest,
  NodeGetCharacterManifestResult,
} from "@tylerwarburton/sprite-core-schema/display";

const MIME_BY_EXT: Record<string, string> = {
  ".webp": "image/webp",
  ".png": "image/png",
  ".gif": "image/gif",
  ".jpg": "image/jpeg",
  ".jpeg": "image/jpeg",
  ".json": "application/json",
};

function mimeFor(relPath: string): string {
  return MIME_BY_EXT[path.extname(relPath).toLowerCase()] ?? "application/octet-stream";
}

/**
 * Serves one character's manifest + atlas bytes from a local directory. The
 * single source of truth shared by every surface: the MCP App iframe reads it
 * over the bridge, and the HTTP handoff serves the byte-identical thing to the
 * phone / wearable / iPhone kits (their `fetchManifest`/`fetchAsset` hooks).
 *
 * Asset refs in the manifest are directory-relative; lookups are confined to
 * `assetsDir` (no `..` traversal).
 */
export class AssetStore {
  private readonly assetsDir: string;

  constructor(
    readonly manifest: CharacterManifest,
    assetsDir: string,
    /** Bumped when the manifest/assets change; clients re-fetch on change. */
    readonly revision: number = 1,
  ) {
    this.assetsDir = path.resolve(assetsDir);
  }

  /** The render-ready envelope every client SDK consumes. */
  envelope(): NodeGetCharacterManifestResult {
    return { manifest: this.manifest, revision: this.revision };
  }

  /** Manifest ref keys (e.g. `idle.00`) — slash-free, safe as a URI segment. */
  refKeys(): readonly string[] {
    return Object.keys(this.manifest.assets.refs);
  }

  /** The directory-relative asset paths declared by the manifest. */
  relPaths(): readonly string[] {
    return Object.values(this.manifest.assets.refs);
  }

  /**
   * Read bytes by manifest ref key. Used by the MCP App resource path
   * (`sprite://asset/{refKey}`) — ref keys are slash-free, so they survive
   * URI-template matching where relative paths (with `/`) would not.
   */
  readByRef(
    refKey: string,
  ): Promise<{ bytes: Buffer; mimeType: string } | null> {
    const rel = this.manifest.assets.refs[refKey];
    return typeof rel === "string" ? this.readRel(rel) : Promise.resolve(null);
  }

  /**
   * Read bytes by directory-relative path. Used by the HTTP handoff — matches
   * the client SDKs' `fetchAsset(relativePath)` contract.
   */
  readAsset(
    relPath: string,
  ): Promise<{ bytes: Buffer; mimeType: string } | null> {
    return this.relPaths().includes(relPath)
      ? this.readRel(relPath)
      : Promise.resolve(null);
  }

  /** Read a manifest-declared relative path, guarding against dir escape. */
  private async readRel(
    relPath: string,
  ): Promise<{ bytes: Buffer; mimeType: string } | null> {
    const resolved = path.resolve(this.assetsDir, relPath);
    if (
      resolved !== this.assetsDir &&
      !resolved.startsWith(this.assetsDir + path.sep)
    ) {
      return null;
    }
    try {
      const bytes = await readFile(resolved);
      return { bytes, mimeType: mimeFor(relPath) };
    } catch {
      return null;
    }
  }
}
