/**
 * SpriteCore MCP App widget — runs inside the host's sandboxed iframe.
 *
 * Bundled (esbuild) with the host-neutral `@tylerwarburton/sprite-core-client`
 * render engine and the `@modelcontextprotocol/ext-apps` App bridge, then
 * inlined into the app-resource HTML the server serves. On connect it pulls the
 * manifest + atlas bytes from the server over the bridge, mounts the avatar on
 * a canvas, and swaps animation on every `express` tool result the host pushes.
 */
import { App } from "@modelcontextprotocol/ext-apps";
import {
  mountCharacterAvatar,
  type CharacterAvatarController,
  type NodeGetCharacterManifestResult,
} from "@tylerwarburton/sprite-core-client";

const MANIFEST_URI = "sprite://manifest";
const ASSET_URI_PREFIX = "sprite://asset/";

type ExpressPayload = { state?: unknown; count?: unknown };

function base64ToBytes(b64: string): Uint8Array {
  const bin = atob(b64);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i += 1) {
    out[i] = bin.charCodeAt(i);
  }
  return out;
}

async function readManifest(
  app: App,
): Promise<NodeGetCharacterManifestResult> {
  const res = await app.readServerResource({ uri: MANIFEST_URI });
  const content = res.contents[0];
  if (!content || typeof (content as { text?: unknown }).text !== "string") {
    throw new Error("manifest resource returned no text content");
  }
  return JSON.parse((content as { text: string }).text) as NodeGetCharacterManifestResult;
}

async function readAssetBytes(
  app: App,
  relPath: string,
): Promise<Uint8Array | null> {
  const res = await app.readServerResource({
    uri: ASSET_URI_PREFIX + encodeURIComponent(relPath),
  });
  const content = res.contents[0] as { blob?: unknown; text?: unknown } | undefined;
  if (content && typeof content.blob === "string") {
    return base64ToBytes(content.blob);
  }
  return null;
}

function setStatus(text: string): void {
  const el = document.getElementById("status");
  if (el) {
    el.textContent = text;
  }
}

async function main(): Promise<void> {
  const canvas = document.getElementById("avatar") as HTMLCanvasElement | null;
  if (!canvas) {
    return;
  }

  const app = new App(
    { name: "sprite-core-avatar", version: "0.5.10" },
    {},
  );

  // Buffer express() results that arrive before the avatar finishes mounting,
  // then replay the latest once the controller exists. `pending.current` is a
  // ref (not a closure-mutated local) so the post-mount read narrows cleanly.
  let controller: CharacterAvatarController | null = null;
  const pending: { current: { state: string; count: number | null } | null } = {
    current: null,
  };

  const applyExpression = (payload: ExpressPayload | undefined): void => {
    if (!payload || typeof payload.state !== "string") {
      return;
    }
    const state = payload.state;
    const count =
      typeof payload.count === "number" ? payload.count : null;
    if (controller) {
      controller.setState(state, count);
    } else {
      pending.current = { state, count };
    }
    setStatus(state);
  };

  // Register before connect so no early tool result is missed.
  app.addEventListener("toolresult", (params) => {
    applyExpression(params.structuredContent as ExpressPayload | undefined);
  });

  await app.connect();

  let envelope: NodeGetCharacterManifestResult;
  try {
    envelope = await readManifest(app);
  } catch (err) {
    setStatus("avatar unavailable");
    throw err;
  }

  // Asset bytes are keyed by ref key, fetched by the manifest's relative path
  // (matching the client SDKs' fetchAsset(relativePath) contract).
  const refs = envelope.manifest.assets.refs;
  const assetBytes: Record<string, Uint8Array> = {};
  await Promise.all(
    Object.entries(refs).map(async ([refKey, relPath]) => {
      const bytes = await readAssetBytes(app, relPath);
      if (bytes) {
        assetBytes[refKey] = bytes;
      }
    }),
  );

  controller = mountCharacterAvatar(canvas, {
    agentId: envelope.manifest.agentId,
    envelope,
    assetBytes,
  });

  // Reflect the express() result that opened this view, if one arrived before
  // the avatar finished mounting.
  if (pending.current) {
    controller.setState(pending.current.state, pending.current.count);
    pending.current = null;
  } else {
    setStatus("ready");
  }
}

void main();
