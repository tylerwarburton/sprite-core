/**
 * Standalone browser preview — proves the render pipeline end-to-end with no
 * MCP host. Fetches the manifest + atlas from the SpriteCore HTTP handoff
 * (same origin), mounts the real client-js engine, and renders a button per
 * state so you can click through the avatar's emotions.
 */
import {
  mountCharacterAvatar,
  type CharacterAvatarController,
  type NodeGetCharacterManifestResult,
} from "@tylerwarburton/sprite-core-client";

async function getJson<T>(url: string): Promise<T> {
  const res = await fetch(url);
  if (!res.ok) throw new Error(`${url} -> ${res.status}`);
  return (await res.json()) as T;
}

async function getBytes(url: string): Promise<Uint8Array> {
  const res = await fetch(url);
  if (!res.ok) throw new Error(`${url} -> ${res.status}`);
  return new Uint8Array(await res.arrayBuffer());
}

function setStatus(text: string): void {
  const el = document.getElementById("status");
  if (el) el.textContent = text;
}

async function main(): Promise<void> {
  const canvas = document.getElementById("avatar") as HTMLCanvasElement | null;
  const controls = document.getElementById("controls");
  if (!canvas || !controls) return;

  const envelope = await getJson<NodeGetCharacterManifestResult>("/manifest");

  // Render at the sprite's native pixel size; CSS enlarges with crisp
  // nearest-neighbour (image-rendering: pixelated). Without this the engine
  // resamples each frame into a mismatched backing store and it looks blurry.
  const mode = envelope.manifest.modes.find((m) => m in envelope.manifest.content);
  const atlas = mode ? envelope.manifest.content[mode]?.atlas : undefined;
  const native = atlas?.frameSize ?? atlas?.size;
  if (native) {
    canvas.width = native.w;
    canvas.height = native.h;
  }

  const refs = envelope.manifest.assets.refs;
  const assetBytes: Record<string, Uint8Array> = {};
  await Promise.all(
    Object.entries(refs).map(async ([refKey, relPath]) => {
      assetBytes[refKey] = await getBytes(`/assets/${relPath}`);
    }),
  );

  const controller: CharacterAvatarController = mountCharacterAvatar(canvas, {
    agentId: envelope.manifest.agentId,
    envelope,
    assetBytes,
  });

  const states = Object.keys(envelope.manifest.stateMap);
  for (const state of states) {
    const btn = document.createElement("button");
    btn.textContent = state;
    btn.addEventListener("click", () => {
      controller.setState(state, null);
      setStatus(state);
    });
    controls.appendChild(btn);
  }

  setStatus(`${envelope.manifest.agentId} · ${states.length} states · click one`);
  if (states[0]) controller.setState(states[0], null);
}

main().catch((err) => {
  setStatus(`error: ${err instanceof Error ? err.message : String(err)}`);
});
