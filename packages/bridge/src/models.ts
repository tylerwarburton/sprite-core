import { randomBytes } from "node:crypto";
import type { Adapter, Choice, ModelInfo } from "./adapters/types.js";

export interface AgentModels extends Choice { agent: string; models: ModelInfo[] }
export interface ModelsState { session: string; agents: AgentModels[] }
export interface ModelsSet extends Choice { session: string; agent: string }

/** Strict on purpose: an unknown field means the request is dropped. */
export function parseModelsSet(body: unknown): ModelsSet | null {
  if (!body || typeof body !== "object" || Array.isArray(body)) return null;
  const b = body as Record<string, unknown>;
  if (Object.keys(b).some((k) => !["session", "agent", "model", "effort"].includes(k))) return null;
  if (typeof b.session !== "string" || typeof b.agent !== "string") return null;
  if ([b.model, b.effort].some((x) => x !== undefined && (typeof x !== "string" || !x))) return null;
  return b as unknown as ModelsSet;
}

/** From least to most thinking, by the names the vendors use. */
const LEVELS = ["none", "minimal", "low", "medium", "high", "xhigh", "max", "ultra"];

/** The levels among `names`, least first. A name that isn't a known level is left out: nobody could say what it does. */
export function efforts(names: unknown): { efforts?: string[] } {
  const known = Array.isArray(names) ? LEVELS.filter((l) => names.includes(l)) : [];
  return known.length ? { efforts: known } : {};
}

/** The level closest to `want` that isn't more than it, or the least one there is. */
export function closestEffort(want: string | undefined, offers: string[] = []): string | undefined {
  if (!want || offers.includes(want)) return want;
  const known = efforts(offers).efforts ?? [];
  return known.findLast((o) => LEVELS.indexOf(o) <= LEVELS.indexOf(want)) ?? known[0];
}

/** Marks one of the newest model of a family, by the version in its id. `nth` 1 takes the one before it, if there is one. */
export function recommend(list: ModelInfo[], family: RegExp, nth = 0): ModelInfo[] {
  const version = (m: ModelInfo) => (/\d+([.-]\d{1,2}(?!\d))?/.exec(m.id)?.[0] ?? "0").split(/[.-]/).map(Number);
  const own = list.filter((m) => family.test(m.id)).sort((a, b) => {
    const [x, y] = [version(a), version(b)];
    return y[0]! - x[0]! || (y[1] ?? 0) - (x[1] ?? 0);
  });
  const pick = own[Math.min(nth, own.length - 1)];
  return list.map((m) => (m === pick ? { ...m, recommended: true as const } : m));
}

const line = (x: unknown, max: number) => (typeof x === "string" ? x.replace(/\s+/g, " ").trim().slice(0, max) : "");

/** One entry of a vendor's list, or nothing if it has no usable id. */
export function model(id: unknown, name: unknown, about: unknown, levels: unknown, isDefault = false): ModelInfo[] {
  if (typeof id !== "string" || !/^[\w][\w.:/@[\]-]{0,127}$/.test(id)) return [];
  const what = line(about, 200);
  return [{ id, name: line(name, 128) || id, ...(what ? { about: what } : {}), ...efforts(levels), ...(isDefault ? { isDefault: true as const } : {}) }];
}

export interface ModelDeskOptions {
  /** may this phone choose? (its pairing proof checked out) */
  allowed: () => boolean;
  /** what the person chose for each agent */
  saved: { get: (agent: string) => Choice | undefined; set: (agent: string, c: Choice) => void };
  /** this computer started out with the recommended model and little thinking, so that counts until the person chooses */
  quick?: boolean;
  log?: (m: string) => void;
}

const MAX_MODELS = 100;
/** Models come and go rarely, and asking some tools takes seconds. */
const KEEP_MS = 10 * 60_000;
/** For an agent whose model is set in its own app: long enough to not ask twice for one look at the screen. */
const KEEP_OWN_MS = 5_000;

/**
 * Which model each agent uses for OpenComs and how long it thinks (SPEC.md §3,
 * `models.*`). The lists are the vendors' own. A choice goes along with each
 * message, so the person's own settings for these tools stay as they are.
 */
export class ModelDesk {
  readonly session = "m_" + randomBytes(12).toString("base64url");
  onChange: (s: ModelsState) => void = () => {};
  /** the agents in use now; set by the bridge */
  agents: () => Adapter[] = () => [];
  private lists = new Map<string, { at: number; models: ModelInfo[] }>();
  private asking = new Map<string, Promise<void>>();
  private log: (m: string) => void;

  constructor(private o: ModelDeskOptions) {
    this.log = o.log ?? (() => {});
  }

  /** A choice is checked against the lists, and a quick start takes its model from them. */
  start() {
    for (const a of this.agents()) if (!this.lists.has(a.id) && (this.o.quick || this.o.saved.get(a.id))) void this.look(a);
  }

  /** Done once every agent's tool has said what it offers. */
  async ready() {
    await Promise.all(this.agents().map((a) => this.look(a)));
  }

  /** What to use for the next message. */
  choice(a: Adapter): Choice {
    if (a.showsModel) return {};
    const list = this.lists.get(a.id)?.models;
    const saved = this.o.saved.get(a.id);
    if (!list?.length) return saved ?? {};
    const want = saved ?? (this.o.quick ? { model: (list.find((m) => m.recommended) ?? list.find((m) => m.isDefault))?.id, effort: "low" } : {});
    // A model the vendor took away: the recommended one is what a new computer would get.
    const id = want.model && !list.some((m) => m.id === want.model) ? list.find((m) => m.recommended)?.id : want.model;
    const effort = closestEffort(want.effort, usedModel(list, id)?.efforts);
    return { ...(id ? { model: id } : {}), ...(effort ? { effort } : {}) };
  }

  /** What is known now. Lists that are missing or old are asked for, and follow through onChange. */
  state(): ModelsState {
    if (!this.o.allowed()) return { session: this.session, agents: [] };
    for (const a of this.agents()) if (Date.now() - (this.lists.get(a.id)?.at ?? 0) > (a.showsModel ? KEEP_OWN_MS : KEEP_MS)) void this.look(a);
    return this.snapshot();
  }

  /** Another account may have other models. */
  forget(a: Adapter) {
    this.lists.delete(a.id);
  }

  async set(body: unknown): Promise<ModelsState> {
    const d = parseModelsSet(body);
    const a = d && this.agents().find((x) => x.id === d.agent);
    const list = a && this.lists.get(a.id)?.models;
    const m = list && usedModel(list, d.model);
    if (!d || !a || a.showsModel || !m || !this.o.allowed() || d.session !== this.session || (d.model && m.id !== d.model) || (d.effort && !m.efforts?.includes(d.effort))) {
      this.log("ignored a model choice this computer didn't offer");
      return this.state();
    }
    this.o.saved.set(a.id, { ...(d.model ? { model: d.model } : {}), ...(d.effort ? { effort: d.effort } : {}) });
    this.log(`${a.name}: the phone chose ${d.model ?? "the usual model"}, thinking ${d.effort ?? "as usual"}`);
    a.choiceChanged?.();
    return this.snapshot();
  }

  private snapshot(): ModelsState {
    const agents = this.agents().flatMap((a) => {
      const models = this.lists.get(a.id)?.models;
      return models?.length ? [{ agent: a.id, ...this.choice(a), models }] : [];
    });
    return { session: this.session, agents };
  }

  /** Ask the agent's tool for its models. One that can't say now keeps the list it had. */
  private look(a: Adapter): Promise<void> {
    if (!a.models) return Promise.resolve();
    const running = this.asking.get(a.id);
    if (running) return running;
    const mine = (async () => {
      const found = await a.models!().catch(() => undefined);
      const before = [JSON.stringify(this.snapshot()), JSON.stringify(this.choice(a))];
      const models = found ? found.slice(0, MAX_MODELS) : (this.lists.get(a.id)?.models ?? []);
      this.lists.set(a.id, { at: Date.now(), models });
      if (JSON.stringify(this.choice(a)) !== before[1]) a.choiceChanged?.();
      const s = this.snapshot();
      if (JSON.stringify(s) !== before[0] && this.o.allowed()) this.onChange(s);
    })().finally(() => this.asking.delete(a.id));
    this.asking.set(a.id, mine);
    return mine;
  }
}

/** The one that answers when `id` is chosen, or when nothing is. */
const usedModel = (list: ModelInfo[], id?: string) => (id ? list.find((m) => m.id === id) : (list.find((m) => m.isDefault) ?? list[0]));
