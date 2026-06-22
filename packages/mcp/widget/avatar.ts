/**
 * SpriteCore MCP App widget — runs inside the host's sandboxed iframe.
 *
 * Bundled (esbuild) with the host-neutral `@tylerwarburton/sprite-core-client`
 * render engine and the `@modelcontextprotocol/ext-apps` App bridge, then
 * inlined into the app-resource HTML the server serves. It renders the server's
 * *active* character and remounts when `use_character` switches it — so a
 * freshly-created character renders in the same session.
 */
import { App } from "@modelcontextprotocol/ext-apps";
import {
  mountCharacterAvatar,
  type CharacterAvatarController,
  type NodeGetCharacterManifestResult,
} from "@tylerwarburton/sprite-core-client";

const MANIFEST_URI = "sprite://manifest";
const ASSET_URI_PREFIX = "sprite://asset/";

type ExpressPayload = {
  state?: unknown;
  count?: unknown;
  agentId?: unknown;
  active?: unknown;
};

function base64ToBytes(b64: string): Uint8Array {
  const bin = atob(b64);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i += 1) {
    out[i] = bin.charCodeAt(i);
  }
  return out;
}

async function readManifest(app: App): Promise<NodeGetCharacterManifestResult> {
  const res = await app.readServerResource({ uri: MANIFEST_URI });
  const content = res.contents[0];
  if (!content || typeof (content as { text?: unknown }).text !== "string") {
    throw new Error("manifest resource returned no text content");
  }
  return JSON.parse((content as { text: string }).text) as NodeGetCharacterManifestResult;
}

async function readAssetBytes(app: App, refKey: string): Promise<Uint8Array | null> {
  const res = await app.readServerResource({
    uri: ASSET_URI_PREFIX + encodeURIComponent(refKey),
  });
  const content = res.contents[0] as { blob?: unknown } | undefined;
  if (content && typeof content.blob === "string") {
    return base64ToBytes(content.blob);
  }
  return null;
}

async function loadAssets(
  app: App,
  envelope: NodeGetCharacterManifestResult,
): Promise<Record<string, Uint8Array>> {
  const refs = envelope.manifest.assets.refs;
  const assetBytes: Record<string, Uint8Array> = {};
  await Promise.all(
    Object.keys(refs).map(async (refKey) => {
      const bytes = await readAssetBytes(app, refKey);
      if (bytes) assetBytes[refKey] = bytes;
    }),
  );
  return assetBytes;
}

function sizeCanvasToNative(
  canvas: HTMLCanvasElement,
  envelope: NodeGetCharacterManifestResult,
): void {
  const mode = envelope.manifest.modes.find((m) => m in envelope.manifest.content);
  const atlas = mode ? envelope.manifest.content[mode]?.atlas : undefined;
  const native = atlas?.frameSize ?? atlas?.size;
  if (native) {
    canvas.width = native.w;
    canvas.height = native.h;
  }
}

function setStatus(text: string): void {
  const el = document.getElementById("status");
  if (el) el.textContent = text;
}

async function main(): Promise<void> {
  const canvasEl = document.getElementById("avatar");
  if (!(canvasEl instanceof HTMLCanvasElement)) return;
  const canvas: HTMLCanvasElement = canvasEl;

  const app = new App({ name: "sprite-core-avatar", version: "0.5.10" }, {});

  let controller: CharacterAvatarController | null = null;
  let currentAgentId: string | null = null;
  const pending: { current: { state: string; count: number | null } | null } = {
    current: null,
  };

  // Serialize (re)mounts so rapid tool results never double-mount.
  let chain: Promise<void> = Promise.resolve();
  const enqueue = (fn: () => Promise<void>): void => {
    chain = chain.then(fn).catch(() => {
      setStatus("avatar unavailable");
    });
  };

  // Mount whatever character the server currently reports as active. No-op if
  // it's already mounted; remounts (and disposes the old) when it changed.
  async function mountActive(): Promise<void> {
    let envelope: NodeGetCharacterManifestResult;
    try {
      envelope = await readManifest(app);
    } catch {
      setStatus("waiting for a character…");
      return;
    }
    if (controller && envelope.manifest.agentId === currentAgentId) return;

    const assetBytes = await loadAssets(app, envelope);
    sizeCanvasToNative(canvas, envelope);
    const next = mountCharacterAvatar(canvas, {
      agentId: envelope.manifest.agentId,
      envelope,
      assetBytes,
    });
    const old = controller;
    controller = next;
    currentAgentId = envelope.manifest.agentId;
    if (old) await old.dispose();

    if (pending.current) {
      next.setState(pending.current.state, pending.current.count);
      setStatus(pending.current.state);
      pending.current = null;
    } else {
      setStatus(envelope.manifest.agentId);
    }
  }

  const onResult = (payload: ExpressPayload | undefined): void => {
    if (!payload) return;
    if (payload.active === false) {
      setStatus("no active character");
      return;
    }
    const agentId = typeof payload.agentId === "string" ? payload.agentId : null;
    const state = typeof payload.state === "string" ? payload.state : null;
    const count = typeof payload.count === "number" ? payload.count : null;

    // Character switched (or not mounted yet) → remount, then apply the state.
    if (!controller || (agentId && agentId !== currentAgentId)) {
      if (state) pending.current = { state, count };
      enqueue(mountActive);
      return;
    }
    if (state) {
      controller.setState(state, count);
      setStatus(state);
    }
  };

  app.addEventListener("toolresult", (params) =>
    onResult(params.structuredContent as ExpressPayload | undefined),
  );

  await app.connect();
  enqueue(mountActive);
}

void main();
