# SpriteCore MCP — Character Authoring (Pixellab) Spec

**Status:** draft v1 · **Goal:** let an agent create, animate, export, and link
Pixellab pixel-art characters through MCP tools — closing the loop with the
existing `express` render flow so you *create and use* characters in one place.

> Picture it in VS Code / Claude: *"make me a grumpy wizard avatar"* → the agent
> calls `create_character` → shows the rotations → `animate_character` with
> emotions → `export_character` → and it's instantly renderable via `express`.

---

## 1. User stories

1. **Create + use:** "Make me a wizard avatar." → created, animated, exported,
   renderable — no manual steps.
2. **Link to an agent:** "Give agent `support-bot` this character." → an exported
   character is attached to an existing agent.
3. **Create without a target:** no agent specified/detected → the character is
   stored in the library **by name + id**, listable, and linkable later.
4. **Browse:** "What characters do I have?" → list the library with states +
   which agents each is linked to.

---

## 2. Reuse strategy (verified)

The heavy lifting already exists in `packages/plugin` and is **host-neutral**
(audited — no `openclaw`/host imports):

| File | Role | Coupling |
|---|---|---|
| `pixellab-bridge.ts` (330) | Pixellab `/v2` API client + job tracking (`startJob`, `awaitJob`, `getJob`, 3-job cap) | **none — portable** |
| `pixellab-export-lib.ts` (637) | download finished character → pack `atlas.{json,webp}` + frames | **none — portable** |
| `pixellab-fs.ts`, `pixellab-paths.ts` | fs helpers | **none — portable** |
| `pixellab-auth.ts` | API-key resolution | openclaw `SecretInput` + `host/services` → **replace with env read** |

**Plan:** extract the four portable files into a shared package
**`@tylerwarburton/sprite-core-pixellab`** (`packages/pixellab`) consumed by
*both* the OpenClaw plugin and the MCP server. Key resolution in the MCP server
is a tiny `process.env.PIXELLAB_API_KEY` reader. (Alternative: copy into the MCP
package — rejected; the shared package is low-risk since these files are already
decoupled, and it dedupes.)

Carry over (and fix during extraction) two known rough edges:
- exporter writes `*->thinking` transitions even when the `thinking` animation
  has no intro/outro phases (lint noise; ~10-line guard).
- `animate` v3 mode emits `custom-<slug>` animation names; the exporter papers
  over it with a `--rename` map → the tool takes an explicit `emotion→state` map.

---

## 3. Storage model — the Library

The MCP server manages a **character library** directory (not a single
manifest). Config: `SPRITE_CORE_LIBRARY` (default: `SPRITE_CORE_ASSETS` or
`./characters`).

```
<library>/
  index.json                      # agentId -> characterId links + unlinked list
  <characterId>/
    <characterId>.atlas.json      # wire-renderable (same as today)
    <characterId>.atlas.webp
    frames/<state>/NN.webp
    meta.json                     # name, description, pixellabCharacterId,
                                  #   createdAt, states[], linkedAgents[], rotationUrls[]
```

- The exporter already writes the `atlas.*` + `frames/` layout — we add
  `meta.json` + the top-level `index.json`.
- **"Named storage if no agent":** the character lives under its id (slug of the
  name + a disambiguator) with `meta.linkedAgents = []` until linked. `name` is
  preserved in `meta.json` so it's findable by name.

---

## 4. Linking logic

`export_character` / `link_character` take an **optional `agentId`**:

- **`agentId` provided & resolvable** → write `index.json[agentId] = characterId`,
  append to `meta.linkedAgents`. (Optionally also write OpenClaw config so the
  gateway sees it — see Open Question Q4.)
- **No `agentId`** → store unlinked; return the `characterId` + a hint to link
  later via `link_character`.
- **Detection ("if it sees an existing agent"):** v1 uses an explicit `agentId`
  param plus an optional default (`SPRITE_CORE_AGENT` env). Auto-detecting the
  active agent from the MCP host context (`getHostContext`) is a **stretch**
  (Q1/Q3) — documented, not v1.

---

## 5. MCP tool surface

All authoring tools register **only when `PIXELLAB_API_KEY` is set**; otherwise
they're absent and a `pixellab_status` tool reports the config state. (Same
conditional-registration pattern as the avatar UI capability check.)

| Tool | Input | Output / behavior |
|---|---|---|
| `pixellab_status` | — | `{ configured, library, characters: n }` (always present) |
| `list_characters` | — | library entries: `{ id, name, states[], linkedAgents[] }` (no spend) |
| `create_character` | `{ name, description }` | submits Pixellab create → returns `{ characterId, jobId, status, rotationUrls[]? }` |
| `get_character_status` | `{ characterId }` | job/character status, rotations, available animations |
| `animate_character` | `{ characterId, emotions: [{ emotion, state? }] }` | submit animate jobs per emotion → `{ jobIds[], status }` |
| `export_character` | `{ characterId, agentId?, overwrite? }` | download+pack into library, write `meta.json`, link if `agentId` → `{ characterId, libraryPath, states[], linked }` |
| `link_character` | `{ characterId, agentId }` | attach an exported character to an agent |
| `use_character` | `{ characterId }` | set the active render target so `express` renders it (see §6) |
| `list_jobs` / `get_job` | `{ jobId? }` | expose the bridge's job tracking for async visibility |

**Cost note:** `create_character` and `animate_character` spend Pixellab credits.
Tools echo that intent in their description; read-only tools never spend.

---

## 6. Async (long-running) handling

Pixellab create ≈ minutes; animate ≈ minutes/emotion. Tool calls shouldn't hang
indefinitely.

**Decision:** submit-tools return a **`jobId` + initial status immediately**; the
agent polls `get_job` / `get_character_status` (the bridge already tracks jobs).
This keeps tools responsive and lets the agent narrate progress. A convenience
`wait: true` flag on submit-tools can block up to a bounded timeout for simple
"just do it" flows.

---

## 7. Render integration (closing the loop)

After `export_character`, the character's `atlas.json` is in the library and is
already wire-renderable. `use_character(characterId)` points the running render
server (the `express` + avatar-widget side) at that character's manifest, so the
**create → render loop** is:

```
create_character → (approve rotations) → animate_character → export_character
  → use_character → express(state)   # avatar renders in chat
```

v1 may keep render single-active-character (`use_character` swaps it); a
multi-agent library-aware render mode is a later evolution.

---

## 8. Auth & safety

- `PIXELLAB_API_KEY` from env; absent → authoring tools unregistered + clear
  `pixellab_status`.
- Spend actions (`create`/`animate`) are the only paid calls; surfaced in tool
  descriptions so the agent (and user-consent prompts) are explicit.
- All writes confined to `<library>`; ids are slugified; no path traversal.

---

## 9. Phased build plan

- **P1 — Plumbing (no spend):** extract `packages/pixellab` (shared); MCP server
  imports it + env key reader. Ship `pixellab_status` + `list_characters`.
  Verifies wiring with zero credits.
- **P2 — Create:** `create_character` + `get_character_status` + job tools.
  First real Pixellab call (spends credits) — verify rotations come back.
- **P3 — Animate + Export:** `animate_character`, `export_character` → library +
  `meta.json`. Reuse export-lib; fix the two rough edges.
- **P4 — Link + Render:** `link_character` + `index.json` model + `use_character`
  → render the freshly-created character via `express`. (Auto-detect agent =
  stretch.)
- **P5 — Polish:** consent/cost UX, docs, update the `openclaw-pixellab-avatar`
  skill to drive the MCP tools.

---

## 10. Decisions (resolved 2026-06-22)

North star: **work with ALL AI tools** — the authoring path stays host-neutral
and standalone, no OpenClaw coupling.

- **Q1 — Agent model:** the **library is the source of truth**; an `agentId` is a
  label/slot recorded in `index.json`. It *optionally* syncs to a gateway by
  sharing the library dir — never by reaching into gateway internals.
- **Q2 — Library location:** **standalone, configurable.** `SPRITE_CORE_LIBRARY`
  env sets it; default to a tool-agnostic user dir (`~/.sprite-core/characters`)
  so it persists across projects and isn't tied to any one host. Point it at the
  OpenClaw assets dir if you *want* the gateway to share it.
- **Q3 — Long-running UX:** **job handle + poll.** Submit returns a `jobId` +
  status; agent polls `get_job`. (Optional `wait` flag is a later nicety.)
- **Q4 — Gateway config writes:** **No.** The MCP server never edits
  `openclaw.json`. Sharing happens via the library dir on disk only.
