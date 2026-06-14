import {
  type Animation,
  type CharacterManifest,
  type FrameRef,
  type FrameSequence,
  type ModeContent,
} from "@tylerwarburton/sprite-core-schema/display";

/**
 * Port of the OpenClaw plugin's atlas→wire synthesis (character-manifest.ts),
 * so the MCP server can consume a Pixellab/plugin `*.atlas.json` directly.
 *
 * Kept byte-identical to the plugin's `buildCharacterManifest` output (verified
 * across every avatar) — same field order, same FNV-1a revision. TODO: dedupe
 * by hoisting this pure transform into the shared schema package.
 */

const MODE_HEADSHOT = "headshot";
const DEFAULT_ATLAS_FPS = 12;
const DEFAULT_ATLAS_LOOP = "infinite";

type Rect = { x: number; y: number; w: number; h: number };
type SeqJson = {
  frames: string[];
  fps?: number;
  loop?: string;
  holdLastFrame?: boolean;
  iterations?: number;
};
type AnimJson = SeqJson | { intro?: SeqJson; loop?: SeqJson; outro?: SeqJson };

export type AtlasManifestJson = {
  agent?: string;
  image?: string;
  size?: { w: number; h: number };
  frameSize?: { w: number; h: number };
  frames?: Record<string, Rect>;
  animations?: Record<string, AnimJson>;
  transitions?: Record<string, string | { blend: "crossfade"; ms: number }>;
};

/** Atlas-source shape (frames/animations/image, no wire `stateMap`). */
export function isAtlasShape(raw: unknown): raw is AtlasManifestJson {
  return (
    !!raw &&
    typeof raw === "object" &&
    "frames" in raw &&
    "animations" in raw &&
    "image" in raw &&
    !("stateMap" in raw)
  );
}

export function atlasToWireManifest(
  raw: AtlasManifestJson,
  opts: { agentId: string; assetsRelDir: string },
): { manifest: CharacterManifest; revision: number } {
  const image = typeof raw.image === "string" ? raw.image.trim() : "";
  if (!image || !raw.size || !raw.frames || !raw.animations) {
    throw new Error(
      "atlas manifest missing required fields (image, size, frames, animations)",
    );
  }

  const atlasRefKey = image;
  const dir = opts.assetsRelDir;
  const imagePathRel = dir === "." || dir === "" ? image : `${dir}/${image}`;
  const assets: Record<string, string> = { [atlasRefKey]: imagePathRel };

  const framesMap = raw.frames;
  const animations: Record<string, Animation> = {};
  for (const [name, entry] of Object.entries(raw.animations)) {
    animations[name] = translateAnimation(entry, framesMap, atlasRefKey);
  }

  const content: ModeContent = {
    atlas: {
      image: atlasRefKey,
      size: { w: raw.size.w, h: raw.size.h },
      ...(raw.frameSize
        ? { frameSize: { w: raw.frameSize.w, h: raw.frameSize.h } }
        : {}),
    },
    animations,
  };
  if (raw.transitions && Object.keys(raw.transitions).length > 0) {
    content.transitions = translateTransitions(raw.transitions);
  }

  const stateMap: Record<string, string> = {};
  for (const name of Object.keys(animations)) {
    stateMap[name] = name;
  }

  const manifest: CharacterManifest = {
    version: 1,
    agentId: opts.agentId,
    modes: [MODE_HEADSHOT],
    stateMap,
    content: { [MODE_HEADSHOT]: content },
    assets: { refs: assets },
  };

  return { manifest, revision: computeRevision(manifest) };
}

function translateAnimation(
  entry: AnimJson,
  framesMap: Record<string, Rect>,
  atlasRefKey: string,
): Animation {
  const flat = entry as SeqJson;
  if (Array.isArray(flat.frames)) {
    return { sequence: framesToSequence(flat, framesMap, atlasRefKey) };
  }
  const phased = entry as { intro?: SeqJson; loop?: SeqJson; outro?: SeqJson };
  const out: Animation = {};
  if (phased.intro) out.intro = framesToSequence(phased.intro, framesMap, atlasRefKey);
  if (phased.loop) out.loop = framesToSequence(phased.loop, framesMap, atlasRefKey);
  if (phased.outro) out.outro = framesToSequence(phased.outro, framesMap, atlasRefKey);
  return out;
}

function framesToSequence(
  seq: SeqJson,
  framesMap: Record<string, Rect>,
  atlasRefKey: string,
): FrameSequence {
  const frames: FrameRef[] = seq.frames.map((key) => {
    const rect = framesMap[key];
    if (!rect) {
      return { ref: atlasRefKey };
    }
    return { ref: atlasRefKey, x: rect.x, y: rect.y, w: rect.w, h: rect.h };
  });
  return {
    frames,
    fps: seq.fps ?? DEFAULT_ATLAS_FPS,
    loop: (seq.loop ?? DEFAULT_ATLAS_LOOP) as FrameSequence["loop"],
    ...(seq.holdLastFrame ? { holdLastFrame: true } : {}),
    ...(typeof seq.iterations === "number" ? { iterations: seq.iterations } : {}),
  };
}

function translateTransitions(
  src: Record<string, string | { blend: "crossfade"; ms: number }>,
): Record<string, string | { blend: "crossfade"; ms: number }> {
  const out: Record<string, string | { blend: "crossfade"; ms: number }> = {};
  for (const [pattern, t] of Object.entries(src)) {
    if (typeof t === "string") {
      out[pattern] = t;
    } else if (t && typeof t === "object" && t.blend === "crossfade") {
      out[pattern] = { blend: "crossfade", ms: t.ms };
    }
  }
  return out;
}

function computeRevision(manifest: CharacterManifest): number {
  const bytes = Buffer.from(JSON.stringify(manifest), "utf8");
  let hash = 0x811c9dc5;
  for (let i = 0; i < bytes.length; i++) {
    hash ^= bytes[i] as number;
    hash = Math.imul(hash, 0x01000193) >>> 0;
  }
  return hash & 0x7fffffff;
}
