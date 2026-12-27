// What the agents' videos share: how a conversation runs on the watch, where things stand, and the plan slide.
import { INK, WHT, YEL, back, clamp, ease, mix, out, part, spring } from '../../short-videos/src/stage.js';

export const PAGES = ['claude', 'chatgpt', 'grok', 'openclaw'];

/** The watch turned to one agent's page. */
export const page = (agent, state = {}, more = {}) => {
  const all = PAGES.includes(agent) ? PAGES : [...PAGES.slice(0, 3), agent];
  return { pages: all.map(a => a === agent ? { agent, ...state } : { agent: a }), page: all.indexOf(agent), ...more };
};

/** How loud the voice is, for what moves with it. */
export const voice = t => .35 + .65 * Math.abs(Math.sin(t * 9) * Math.cos(t * 5.3));

/**
 * One question and its answer. Times in seconds: press, ask (the words start), asked (they end), let (the finger goes up), answer.
 * `after`: the page shows an earlier answer when the finger comes down.
 */
export function talk(t, { agent, q, a, press, ask, asked, let: go, answer, after, more }) {
  if (t < press) return page(agent, after ? { stage: 'reply', reply: after } : {});
  const start = ask + .2;
  if (t < start) return page(agent, { listening: true, level: voice(t), ...(after && { stage: 'reply', reply: after }) });
  const n = Math.round(clamp((t - ask) / (asked - ask)) * q.length), saidShown = n >= q.length ? n : q.lastIndexOf(' ', n) + 1; // whole words, the way speech is heard
  if (t < go) return page(agent, { listening: true, level: voice(t), stage: 'you', from: after ? 'reply' : 'logo', reply: after, k: part(t, start, .35), said: q, saidShown });
  if (t < answer) return page(agent, { stage: 'you', said: q }, { t });
  return page(agent, { stage: 'reply', from: 'you', k: part(t, answer, .35), said: q, reply: a, more });
}

/** Rings that spread from the watch: the person's voice, or the agent's. */
export function rings(S, t, from, to, color, spread = .6) {
  if (t < from || t > to + .4) return;
  const a = part(t, from, .3) * (1 - part(t, to, .4));
  for (let i = 0; i < 4; i++) { const q = ((t - from) + i / 4) % 1; S.ring(S.cx, S.cy, S.d * (.5 + q * spread), (1 - q) * .6 * a, color, 12 * (1 - q) + 3); }
}

/** Where the watch and the phone stand when both are there. */
const PAIR = {
  wide: { w: [1110, 700, 420], p: [1560, 550, 960] },
  square: { w: [330, 830, 330], p: [690, 740, 760] },
  tall: { w: [220, 1330, 390], p: [695, 1105, 1210] },
};

/**
 * Puts the watch in its place. It comes in at the start, gives way under a finger, and moves aside while the phone is there.
 * hold: [from, to] moments a finger rests on it. phone: [from, to] when the phone is there.
 */
export function stand(t, S, D, { hold = [], phone, tilt = 0, shake = 0 }) {
  let push = 1;
  for (const [a, b] of hold) if (t >= a && t < b + .6) push = t < b ? 1 - .03 * out(part(t, a, .15)) : mix(.97, 1, spring(part(t, b, .6)));
  const k = ease(part(t, phone[0], .7)) * (1 - ease(part(t, phone[1], .6))), pair = PAIR[S.name], inn = back(part(t, -.35, .7), 1.05);
  const at = i => mix([S.cx, S.cy, S.d * push][i], pair.w[i], k);
  D.watch.place(at(0) + shake * Math.sin(t * 95) * 9, mix(S.H + S.d * .4, at(1), inn), at(2), .07 + Math.sin(t * 1.7) * .035, tilt + Math.sin(t * 1.15) * .16, shake * Math.sin(t * 80) * .025);
  if (k > 0) { const e = back(part(t, phone[0], .8), .7) * (1 - ease(part(t, phone[1], .55))); D.phone.place(pair.p[0], mix(S.H + pair.p[2] * .6, pair.p[1], e), pair.p[2], .02 + Math.sin(t * 1.3) * .02, -.2 + Math.sin(t * .9) * .07, 0); }
}

/** Where the words go. Beside the phone in the wide picture there is less room. */
export const words = (S, list, t, o = {}) => S.lines(list.map(([s, at, q = {}]) => [s, at, { size: .86, ...q }]), t, o);
export const beside = S => S.name === 'wide' ? { size: 124 } : {};

/** A line of small print at the bottom, readable, clear of what the apps cover. */
export function small(S, t, at, text, color) {
  const y = { wide: S.H - 84, square: S.H - 72, tall: S.H - 440 }[S.name];
  S.lines([[text, at, { col: color, weight: 500 }]], t, { x: S.W / 2, y, w: S.W * .86, size: S.sub * .62, align: 'center', valign: 'top', step: .015 });
}
export { INK, WHT, YEL, clamp, ease, mix, out, part };
