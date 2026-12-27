// The launch video, scene by scene. frame(t) draws the picture at t seconds.
import * as THREE from 'three';
import { loadKit, makeWatch, makePhone, makeFinger, studio, swipe, strokes } from '../../kit/kit.js';
import { loadScreens, watchScreen, phoneScreen } from './screens.js';
import { AGENTS, LOGOS, NEUTRAL, makeBadge } from './agents.js';
import { makeLaptop, laptopDesk, laptopSetup, fakeCode } from './laptop.js';
import { makePlane } from './props.js';
import { makeIcon } from './icon.js';
import {
  W, H, COL, FONT, MONO, clamp, lerp, prog, inOut, out, outQuint, into, back, spring, rnd,
  canvas, rounded, disc, ring, glow, shadow, words, burst, bars, opening,
} from './lib.js';
import TIMES from '../timeline.json';

const { scenes: S, cues: C, length: LENGTH } = TIMES;
const { ink, yellow, sky, green, white, coral } = COL;

const main = canvas(W, H), renderer = new THREE.WebGLRenderer({ antialias: true, alpha: true, preserveDrawingBuffer: true });
renderer.setSize(W, H, false); renderer.setClearColor(0, 0);
const world = new THREE.Scene(), camera = new THREE.PerspectiveCamera(30, W / H, 0.1, 200);
let icon, hero, coralWatch, yellowWatch, phone, laptop, badges, plane, finger;
let actors = [], starAt; // starAt: the height of the Highlight button
let g; // the picture being drawn; two at once while one scene opens over another

export async function init() {
  await Promise.all([loadKit('../kit/models/'), loadScreens(), ...['750 90px "Inter Display"', '500 40px "Inter Display"', '600 60px "JetBrains Mono"'].map(f => document.fonts.load(f))]);
  studio(world, renderer, { shadow: false });
  icon = makeIcon();
  hero = makeWatch({ model: 'classic', metal: 'silver' });
  coralWatch = makeWatch({ model: 'slim', metal: 'graphite', band: '#E8694B' });
  yellowWatch = makeWatch({ model: 'pebble', metal: 'black', band: '#F2B90F' });
  phone = makePhone({ model: 'slab' });
  laptop = makeLaptop();
  badges = AGENTS.map(a => makeBadge(a));
  plane = makePlane();
  finger = makeFinger({ size: 0.72 });
  actors = [hero, coralWatch, yellowWatch, phone, laptop, plane, finger, ...badges];
  for (const a of actors) world.add(a);
}

// ---------- staging
const WATCH = 0.62, PHONE = 0.29; // the kit is in centimetres; this brings a watch to about 3 units, the picture is 6.4 high
function put(o, x, y, z, size, rx = 0, ry = 0, rz = 0) {
  o.visible = size > 0.002;
  o.position.set(x, y, z); o.scale.setScalar(Math.max(0.001, size)); o.rotation.set(rx, ry, rz);
  o.updateMatrixWorld(true);
}
const watchAt = (o, x, y, z, size, ...turn) => put(o, x, y, z, size * WATCH, ...turn);
const phoneAt = (x, y, z, size, ...turn) => put(phone, x, y, z, size * PHONE, ...turn);
/** `far` moves the camera back and zooms in as much: the same picture, with less of a wide angle. A hand near the camera needs that. */
function look(x = 0, y = 0, z = 12, tx = x, ty = y, far = 1) {
  camera.fov = 2 * Math.atan(Math.tan(Math.PI / 12) / far) * 180 / Math.PI; camera.updateProjectionMatrix();
  camera.position.set(x, y, z * far); camera.lookAt(tx, ty, 0); camera.updateMatrixWorld();
}
const HAND = 1.75; // `far` for the scenes with the hand
const point = new THREE.Vector3();
/** Where a place in the world is in the picture, in pixels. */
function seen(x, y, z = 0) {
  point.set(x, y, z).project(camera);
  return [(point.x + 1) * W / 2, (1 - point.y) * H / 2];
}
const fill = color => { g.fillStyle = color; g.fillRect(0, 0, W, H); };
function gradient(top, bottom) {
  const q = g.createLinearGradient(0, 0, 0, H);
  q.addColorStop(0, top); q.addColorStop(1, bottom); g.fillStyle = q; g.fillRect(0, 0, W, H);
}
function logo(x, y, size, turn = 0) {
  g.save(); g.translate(x, y); g.rotate(turn);
  rounded(g, -size / 2, -size / 2, size, size, size * 0.24); g.clip();
  g.drawImage(icon, -size / 2, -size / 2, size, size); g.restore();
}
/** Slow drift, so nothing ever stands quite still. */
const sway = (t, speed = 1, size = 1, seed = 0) => Math.sin(t * speed + seed) * size;

// ---------- the hand
/** Extra height that brings the hand in from below the picture before `from`, and takes it away again after `to`. */
const away = (t, from, to) => 9 * (1 - inOut(prog(t, from - 0.6, 0.55))) + 9 * inOut(prog(t, to + 0.05, 0.5));
/** The fingertip on a screen. path: moments [t, u, v, lift] it passes, resting at each. */
function tipAt(device, t, path, from, to, side) {
  const i = Math.max(0, path.findLastIndex(p => t >= p[0])), a = path[i], b = path[i + 1] ?? a, k = b === a ? 0 : inOut(prog(t, a[0], b[0] - a[0]));
  reach(device, lerp(a[1], b[1], k), lerp(a[2], b[2], k), lerp(a[3], b[3], k) + away(t, from, to), side);
}
/** side: more than 0 brings the hand in from the right, so it covers less. */
function reach(device, u, v, lift, side = 0) {
  finger.visible = lift < 8.95;
  if (finger.visible) finger.touch(device, u, v, lift, { side });
}
/** A tap at time t, as moments for tipAt(). */
const tap = (t, u, v) => [[t - 0.22, u, v, 0.9], [t - 0.04, u, v, 0], [t + 0.1, u, v, 0], [t + 0.3, u, v, 0.9]];
/** What the phone's camera sees while it scans: the laptop's code, a little crooked. */
function finderView(x, w, h) {
  x.fillStyle = '#0B0F15'; x.fillRect(0, 0, w, h);
  x.translate(w / 2, h * 0.44); x.rotate(-0.05); x.fillStyle = '#fff'; rounded(x, -92, -92, 184, 184, 12); x.fill();
  x.translate(-78, -78); fakeCode(x, 156);
}

/** How far one push turns the ring. */
const TURN = 0.8;

// ---------- the scenes: `back` is drawn behind the 3D things, `front` over them
const scenes = {
  desk: {
    back(t) {
      look(sway(t, 0.5, 0.15), 0.25, lerp(12.6, 11.2, inOut(prog(t, 0, 3))), 0, 0);
      gradient('#0A0E14', '#141C28'); glow(g, 960, 720, 900, '#2C4468', 0.75);
      const up = outQuint(prog(t, 0, 0.8)), go = into(prog(t, C.leap, 1.25));
      const [sx, sy] = seen(0, -2.75); shadow(g, sx, sy + 22, 900 * up, 0.65);
      put(laptop, 0, lerp(-4, -2.62, up), 0, 0.96, 0.17, sway(t, 0.6, 0.05), 0);
      laptop.setScreen(x => laptopDesk(x, t, AGENTS));
      badges.forEach((b, i) => {
        const a = back(prog(t, 0.25 + i * 0.09, 0.5)), x0 = (i - (badges.length - 1) / 2) * 1.2, stir = t > C.leap - 0.4 && t < C.leap ? sway(t, 60, 0.03, i) : 0;
        const k = into(prog(t, C.leap + i * 0.06, 1.05));
        const hop = Math.abs(Math.sin((t * 1.0 + i * 0.2) * Math.PI)) * 0.1 * (1 - prog(t, C.leap - 0.6, 0.3));
        put(b, lerp(x0, x0 * 2.6, k) + stir, -0.42 + hop + Math.sin(k * Math.PI * 0.62) * 2.1, lerp(0.2, 9.5, k), 0.42 * a, 0.05 + go * 4, sway(t, 1.6, 0.3, i * 1.3) + go * 3, 0);
      });
    },
    front(t) {
      words(g, 'Your AI agents live on your computer.', 960, 172, 96, t, 0.1, { align: 'center', step: 0.05 });
      words(g, "You don't.", 960, 288, 96, t, 1.25, { align: 'center', step: 0.12, color: yellow });
    },
  },

  reveal: {
    back(t) {
      const u = t - S.reveal, k = outQuint(prog(u, 0, 1.3));
      look(0, 0, 12);
      gradient('#FFD54A', '#FDBB12');
      const [cx, cy] = seen(2.9, 0);
      glow(g, cx, cy, 760, '#FFF3C4', 0.8);
      for (let i = 0; i < 4; i++) { const r = (u * 300 + i * 170) % 680; ring(g, cx, cy, 240 + r, 0.55 * (1 - r / 680), white, 7); }
      shadow(g, cx, 985, 430 * k, 0.34);
      watchAt(hero, 2.9, lerp(-7, 0.05, back(prog(u, 0, 0.9), 1)) + sway(u, 2, 0.04), 0, 1.36, 0.06 + sway(u, 1.3, 0.05), lerp(-7.4, -0.36, k) + sway(u, 1.2, 0.1), 0);
      hero.setDial(-u * 1.4);
      const hits = badges.map((_, i) => 0.95 + i * 0.25), now = hits.findLastIndex(h => u >= h);
      hero.setScreen(x => (now < 0 ? watchScreen.icon(x, icon) : watchScreen.face(x, Math.max(0, now - 1), now, now ? out(prog(u, hits[now], 0.2)) : 1)));
      badges.forEach((b, i) => {
        const q = prog(u, hits[i] - 0.85, 0.85);
        if (q <= 0 || q >= 1) return;
        const a = i * 1.5 + q * 3.8, r = lerp(5, 0.05, inOut(q));
        put(b, 2.9 + Math.cos(a) * r, Math.sin(a) * r * 0.8, lerp(2.4, 0.6, q), lerp(0.62, 0.3, into(q)), 0, q * 6.3, 0);
      });
    },
    front(t) {
      const u = t - S.reveal, [cx, cy] = seen(2.9, 0), k = back(prog(u, 0.25, 0.6));
      g.save(); g.translate(236, 398); g.scale(k, k); logo(0, 0, 200, (1 - k) * -0.7); g.restore();
      words(g, 'OpenComs', 130, 680, 176, t, C.logo - 0.45, { color: ink, weight: 800 });
      words(g, 'All your agents, on your wrist.', 138, 772, 52, t, C.logo + 0.25, { color: ink, weight: 600, step: 0.05 });
      badges.forEach((_, i) => burst(g, cx, cy, u, 0.95 + i * 0.25, 10, [AGENTS[i].color, white, ink], { speed: 700, fall: 300, seed: i * 40 }));
    },
  },

  talk: {
    back(t) {
      const answer = inOut(prog(t, C.answer - 0.35, 0.9));
      look(lerp(0, 0.35, answer), 0, lerp(12, 11, inOut(prog(t, S.talk, 6))), undefined, 0, HAND);
      gradient('#0B0F16', '#10151E');
      const holding = t > C.hold && t < C.letGo, talking = t > C.answer && t < C.answer + 2.6, at = [2.6, -0.05];
      const [cx, cy] = seen(...at);
      glow(g, cx, cy, 900, talking ? '#7A5F16' : '#6B3524', 0.9);
      if (holding) for (let i = 0; i < 3; i++) { const q = ((t - C.hold) * 0.9 + i / 3) % 1; ring(g, cx, cy, 360 + q * 380, (1 - q) * 0.6, coral, 6); }
      if (talking) for (let i = 0; i < 4; i++) { const q = ((t - C.answer) * 0.7 + i / 4) % 1; ring(g, cx, cy, 360 + q * 520, (1 - q) * 0.5, yellow, 10 * (1 - q) + 2); }
      shadow(g, cx, 1000, 420, 0.75);
      const press = holding ? 1 - 0.03 * out(prog(t, C.hold, 0.15)) : lerp(0.97, 1, spring(prog(t, C.letGo, 0.7)));
      const come = outQuint(prog(t, S.talk - 0.3, 1.2));
      watchAt(coralWatch, at[0], lerp(5.5, at[1], come), 0, 1.52 * press, 0.04 + sway(t, 1.1, 0.05), lerp(-1.4, -0.3, come) + sway(t, 0.8, 0.13), (1 - come) * 0.5);
      const voice = Math.abs(Math.sin(t * 9) * Math.cos(t * 4.1)), since = (at, d = 0.35) => prog(t, at, d);
      const said = "What's left on my calendar?", reply = 'Dentist at 3.\nDinner with Sam at 7.';
      let page = {};
      if (t >= C.answer - 0.1) page = { stage: 'reply', from: 'you', k: since(C.answer - 0.1), said, reply };
      else if (t >= C.letGo) page = { stage: 'you', said };
      else if (t >= C.ask + 0.05) page = { stage: 'you', from: 'logo', k: since(C.ask + 0.05), listening: true, level: 0.25 + 0.7 * voice, said, saidShown: Math.ceil(said.length * prog(t, C.ask + 0.1, 1.3)) };
      else if (t >= C.hold) page = { listening: true, level: 0.3 + 0.4 * voice };
      coralWatch.setScreen(x => watchScreen.talk(x, page, t));
      tipAt(coralWatch, t, [[C.hold - 0.22, 0.66, 0.8, 0.9], [C.hold, 0.66, 0.8, 0], [C.letGo, 0.66, 0.8, 0], [C.letGo + 0.2, 0.68, 0.82, 0.9]], C.hold, C.letGo, 0.4);
    },
    front(t) {
      const lit = (from, to) => (t >= from && t < to ? white : '#5B6675');
      words(g, 'Hold.', 130, 372, 168, t, C.hold - 0.35, { color: lit(0, C.ask + 0.1) });
      words(g, 'Ask.', 130, 548, 168, t, C.ask, { color: lit(C.ask + 0.1, C.letGo) });
      words(g, 'Let go.', 130, 724, 168, t, C.letGo - 0.1, { color: lit(C.letGo - 0.1, C.answer + 0.2) });
      const speaking = t < C.letGo ? prog(t, C.ask, 0.15) * (1 - prog(t, C.ask + 1.5, 0.2)) : prog(t, C.answer, 0.15) * (1 - prog(t, C.answer + 2.5, 0.3));
      if (t > C.ask) bars(g, 138, 850, t, 24, t < C.letGo ? coral : yellow, speaking, { height: 110 });
      words(g, 'It answers out loud.', 134, 978, 54, t, C.answer + 0.3, { color: yellow, weight: 600, step: 0.06 });
    },
  },

  dial: {
    back(t) {
      const turns = C.turns, now = turns.findLastIndex(x => t >= x - 0.12) + 1, i = now % AGENTS.length, since = now ? t - turns[now - 1] + 0.12 : t - S.dial;
      look(0, 0, 12, 0, 0, HAND);
      const from = AGENTS[Math.max(0, now - 1) % AGENTS.length], to = AGENTS[i];
      fill(now ? from.back : to.back);
      if (now) disc(g, 1400, 540, 1560 * outQuint(prog(since, 0, 0.6)), to.back);
      glow(g, 1400, 540, 900, white, 0.22);
      const name = (agent, y, alpha) => {
        g.save(); g.beginPath(); g.rect(0, 456, 1150, 234); g.clip(); g.globalAlpha = alpha; g.fillStyle = white;
        g.font = `800 176px ${FONT}`; g.letterSpacing = '-6px'; g.fillText(agent.name, 112, 626 + y); g.restore();
      };
      // The names roll by like the ring does.
      const k = outQuint(prog(since, 0, 0.55));
      if (now && k < 1) name(from, -240 * k, 1 - k);
      name(to, now ? 240 * (1 - k) : 240 * (1 - outQuint(prog(t, S.dial + 0.1, 0.7))), 1);
      const [sx] = seen(2.65, 0); shadow(g, sx, 1000, 420, 0.34);
      // The finger pushes the ring round, lifts, goes back and takes it again.
      const s = strokes(t - turns[0] + 0.55, { count: turns.length, by: TURN, push: 0.5, back: 0.5 }), page = Math.min(turns.length, s.dial / TURN), at = Math.min(turns.length - 1, Math.floor(page));
      watchAt(hero, 2.65, -0.05 + sway(t, 1.7, 0.03), 0, 1.52 * lerp(0.7, 1, back(prog(t, S.dial - 0.2, 0.6))), 0.06 + sway(t, 1.2, 0.04), -0.22 + sway(t, 0.9, 0.14), 0);
      hero.setDial(s.dial);
      hero.setScreen(x => watchScreen.face(x, at % AGENTS.length, (at + 1) % AGENTS.length, page - at));
      const lift = s.lift + away(t, turns[0] - 0.35, turns.at(-1) + 0.25);
      finger.visible = lift < 8.95;
      if (finger.visible) finger.turn(hero, s.angle, lift, { side: 0.4 });
    },
    front(t) { words(g, 'One dial. All your agents.', 118, 424, 62, t, S.dial + 0.15, { step: 0.07, weight: 700 }); },
  },

  allow: {
    back(t) {
      const yes = t >= C.allowTap, u = t - S.allow, x0 = -2.65, buzz = [0, 0.42].some(d => t > C.buzz + d && t < C.buzz + d + 0.32) ? 1 : 0;
      look(lerp(0, -0.25, inOut(prog(t, C.read - 0.5, 1.6))), 0, lerp(12, 11.3, inOut(prog(t, C.read - 0.5, 1.8))) + out(prog(t, C.allowTap, 0.5)) * 0.7, undefined, 0, HAND);
      gradient('#0B0F16', '#141A24');
      const [cx, cy] = seen(x0, -0.05);
      glow(g, cx, cy, 860, '#5A4610', 0.9);
      if (yes) { disc(g, cx, cy, 2300 * outQuint(prog(t, C.allowTap, 0.9)), green); glow(g, cx, cy, 900, '#B9F5CF', 0.5 * prog(t, C.allowTap, 0.5)); }
      if (buzz) for (const side of [-1, 1]) for (let i = 0; i < 3; i++) {
        g.strokeStyle = yellow; g.globalAlpha = 0.35 + 0.6 * Math.abs(Math.sin(t * 40 + i)); g.lineWidth = 10; g.lineCap = 'round';
        g.beginPath(); g.arc(cx, cy, 440 + i * 44, side > 0 ? -0.3 : Math.PI - 0.3, side > 0 ? 0.3 : Math.PI + 0.3); g.stroke(); g.globalAlpha = 1;
      }
      shadow(g, cx, 1000, 420, 0.55);
      const press = yes ? lerp(0.965, 1, spring(prog(t, C.allowTap + 0.1, 0.8))) : 1 - 0.035 * prog(t, C.allowTap - 0.1, 0.1);
      watchAt(yellowWatch, x0 + buzz * sway(t, 95, 0.035), lerp(-6.5, -0.05, back(prog(u, -0.15, 0.7), 1)), 0, 1.52 * press, 0.04 + sway(t, 1.1, 0.04), 0.3 + sway(t, 0.8, 0.12), buzz * sway(t, 80, 0.03));
      // A flick: the page sticks to the finger, then glides on by itself.
      const flick = swipe(t - C.read + 0.22, { from: [0.62, 0.78], to: [0.58, 0.36] }), scroll = flick.moved;
      let spots = {};
      yellowWatch.setScreen(x => { spots = watchScreen.approval(x, { t, scroll, pressed: prog(t, C.allowTap - 0.1, 0.1) * (1 - prog(t, C.allowTap + 0.25, 0.2)), done: prog(t, C.allowTap + 0.45, 0.35) }); });
      const lifted = C.read + 0.36, allowAt = [0.74, (spots.allow ?? [0, 0.5])[1] + 0.01];
      if (t < lifted) reach(yellowWatch, flick.u, flick.v, flick.lift + away(t, C.read - 0.1, 99));
      else { // it waits beside the screen while the page can be read, then taps
        const end = swipe(lifted - C.read + 0.22, { from: [0.62, 0.78], to: [0.58, 0.36] });
        tipAt(yellowWatch, t, [[lifted, end.u, end.v, end.lift], [lifted + 0.55, 0.98, 0.95, 1.3], [C.allowTap - 0.65, 0.98, 0.95, 1.3], ...tap(C.allowTap, ...allowAt)], 0, C.allowTap + 0.15);
      }
      const q = prog(t, C.allowTap + 0.35, 1.4), e = inOut(q);
      if (q > 0 && q < 1) put(plane, lerp(-2.65, 8.2, e), lerp(0.4, 2.45, out(q)), 2.2, 0.8 * back(prog(q, 0, 0.2)), -0.5, 0, lerp(-0.3, 0.6, e));
    },
    front(t) {
      const yes = t > C.allowTap + 0.12, [cx, cy] = seen(-2.65, -0.05);
      words(g, 'They can', 985, 392, 146, t, S.allow + 0.5);
      words(g, 'ask first.', 985, 546, 146, t, S.allow + 0.7, { color: yes ? ink : yellow });
      words(g, 'You say yes or no, right on your wrist.', 990, 652, 44, t, C.read + 0.2, { weight: 600, step: 0.05 });
      for (let i = 0; i < 3; i++) { const q = prog(t, C.allowTap + i * 0.1, 0.8); if (q > 0) ring(g, cx, cy, 330 + q * 760, (1 - q) * 0.8, white, 16 * (1 - q) + 2); }
      burst(g, cx, cy, t, C.allowTap, 46, [white, yellow, ink], { speed: 1300, seed: 300 });
    },
  },

  inbox: {
    back(t) {
      const u = t - S.inbox;
      look(sway(u, 0.6, 0.2), 0, lerp(12, 11.5, prog(u, 0, 4)));
      gradient('#7AD0FA', '#46B2EA'); glow(g, 1300, 480, 800, '#E3F6FF', 0.6);
      const k = outQuint(prog(u, -0.15, 1.1));
      phoneAt(1.72, lerp(-9, -2.05, k) + sway(u, 1.4, 0.03), -0.4, 2.25, 0, -0.12 + (1 - k) * -1.2 + sway(u, 0.9, 0.04), 0);
      phone.setScreen(x => phoneScreen.inbox(x, C.dings.map(d => outQuint(prog(t, d, 0.45))), t));
      const w = back(prog(u, 0.35, 0.7), 1);
      watchAt(hero, 3.98, lerp(-6, -1.7, w) + sway(u, 1.7, 0.04, 1), 1.6, 0.68, 0.02, -0.3 + sway(u, 1.1, 0.1), 0);
      hero.setDial(0);
      const from = ['claude', 'chatgpt', 'openclaw'].map((agent, i) => ({ agent, count: 1, shown: back(prog(t, C.dings[i], 0.45)) })).filter(m => m.shown > 0).reverse();
      hero.setScreen(x => (from.length ? watchScreen.waiting(x, from, t) : watchScreen.face(x, 0, 0, 0)));
    },
    front(t) {
      words(g, 'They message', 110, 400, 102, t, S.inbox + 0.2, { color: ink });
      words(g, "you when it's", 110, 508, 102, t, S.inbox + 0.4, { color: ink });
      words(g, 'done.', 110, 616, 102, t, C.dings[0] - 0.1, { color: white });
      words(g, 'Or when they need an answer.', 113, 700, 42, t, C.dings[2] - 0.2, { color: ink, weight: 600, step: 0.05 });
    },
  },

  record: {
    back(t) {
      const u = t - S.record, x0 = 2.6, on = t >= C.recordTap + 0.1;
      look(0, 0, lerp(12, 11.5, prog(u, 0, 3)), 0, 0, HAND);
      gradient('#0B0F16', '#141A24');
      const [cx, cy] = seen(x0, 0);
      glow(g, cx, cy, 880, '#6A1F24', on ? 0.75 + 0.25 * Math.sin(u * 6.283) : 0.4);
      shadow(g, cx, 1000, 420, 0.6);
      const push = Math.max(1 - Math.abs(t - C.recordTap) / 0.12, 1 - Math.abs(t - C.star) / 0.12, 0);
      const come = outQuint(prog(u, -0.2, 1));
      watchAt(hero, x0, lerp(-6, -0.05, come), 0, 1.5 * (1 - 0.025 * push), 0.05 + sway(u, 1.2, 0.04), lerp(1.6, -0.28, come) + sway(u, 0.9, 0.1), 0);
      hero.setDial(0);
      let spots = {};
      const seconds = Math.max(0, t - C.recordTap), marked = t >= C.star;
      hero.setScreen(x => { spots = on ? watchScreen.recording(x, { seconds, marks: marked ? 1 : 0, pressed: 1 - clamp(Math.abs(t - C.star) / 0.15), pop: marked ? 1 - prog(t, C.star, 0.9) : 0, t }) : watchScreen.recorder(x, prog(t, C.recordTap - 0.08, 0.08), t); });
      starAt ??= watchScreen.recording(hero.canvas.cloneNode().getContext('2d'), { seconds: 0, marks: 0, pressed: 0, pop: 0, t: 0 }).highlight[1];
      tipAt(hero, t, [...tap(C.recordTap, 0.56, 0.47), ...tap(C.star, 0.76, starAt)], C.recordTap - 0.1, C.star + 0.15, 0.4);
    },
    front(t) {
      words(g, 'Record', 130, 440, 168, t, S.record + 0.2);
      words(g, 'a meeting.', 130, 612, 168, t, S.record + 0.4, { color: coral });
      words(g, 'Star the part that matters.', 138, 730, 54, t, C.star - 0.35, { color: yellow, weight: 600, step: 0.06 });
    },
  },

  setup: {
    back(t) {
      const u = t - S.setup, b = inOut(prog(t, C.code - 0.1, 0.8)), flip = inOut(prog(t, C.connected - 0.25, 0.55));
      look(0, 0, 12);
      gradient('#FFD54A', '#FDBB12'); glow(g, 960, 560, 900, '#FFF3C4', 0.6);
      const x = lerp(0, -2.05, b), [sx] = seen(x, 0); shadow(g, sx, 992, 740, 0.3);
      put(laptop, x, lerp(-6.5, -2.35, outQuint(prog(u, -0.15, 0.9))), 0, lerp(0.88, 0.76, b), 0.22, lerp(0, 0.32, b) + sway(u, 0.9, 0.03), 0);
      laptop.setScreen(c => laptopSetup(c, { typed: prog(t, C.type, 0.95), code: back(prog(t, C.code, 0.4)), blink: t % 0.5 < 0.25 }));
      const p = back(prog(t, C.code + 0.1, 0.7), 0.9);
      if (p > 0) {
        phoneAt(lerp(8, 3.05, p), -0.62 + sway(u, 1.6, 0.04), 0.6, 0.98, 0.02, -0.32 + flip * 2 * Math.PI + sway(u, 1.1, 0.05), lerp(0.4, 0.03, p));
        phone.setScreen(c => (flip < 0.5 ? phoneScreen.scan(c, t, finderView, prog(t, C.scan, 0.2)) : phoneScreen.connected(c, prog(t, C.connected, 0.6), t)));
      }
    },
    front(t) {
      const title = { align: 'center', color: ink, step: 0.09 };
      words(g, 'One command.', 960, 172, 124, t, S.setup + 0.15, { ...title, leave: C.code - 0.25 });
      words(g, 'One scan.', 960, 172, 124, t, C.code + 0.05, { ...title, leave: C.connected - 0.3 });
      words(g, "You're connected.", 960, 172, 124, t, C.connected, title);
      if (t > C.code + 0.6 && t < C.connected - 0.2) {
        const [ax, ay] = seen(-1.4, 0.3), [bx, by] = seen(1.95, 0.75), k = out(prog(t, C.code + 0.6, 0.4));
        g.save(); g.setLineDash([3, 24]); g.lineCap = 'round'; g.lineDashOffset = -t * 200; g.lineWidth = 11; g.strokeStyle = ink; g.globalAlpha = k * (1 - prog(t, C.connected - 0.4, 0.2));
        g.beginPath(); g.moveTo(ax, ay); g.quadraticCurveTo((ax + bx) / 2, ay - 230, bx, by); g.stroke(); g.restore();
      }
      const [px, py] = seen(3, 0.4); burst(g, px, py, t, C.connected + 0.05, 64, [coral, '#12A583', white, ink, sky], { speed: 1250, fall: 1000, seed: 700 });
      words(g, 'Works with the plans you already pay for.', 960, 244, 46, t, C.connected + 0.45, { align: 'center', color: ink, weight: 600, step: 0.04 });
    },
  },

  end: {
    back(t) {
      const u = t - S.end;
      look(sway(u, 0.5, 0.25), 0, lerp(12.8, 12, outQuint(prog(u, 0, 3))));
      gradient('#0B0F16', '#0D1117'); glow(g, 960, 800, 1150, '#33507A', 0.85);
      const row = [[coralWatch, -3.55, -1.33, 0.9, 0.1, 1], [hero, 0, -1.33, 1.06, 0, 0], [yellowWatch, 3.55, -1.33, 0.9, 0.2, 2]];
      row.forEach(([o, x, y, size, d, agent], i) => {
        const k = back(prog(u, d - 0.1, 0.75), 1), [sx] = seen(x, 0);
        shadow(g, sx, 1022, 300 * clamp(k), 0.75);
        watchAt(o, x, lerp(-6, y, k) + sway(u, 1.8, 0.04, i), 0, size, 0.05, lerp(-5, x * -0.075, outQuint(prog(u, d, 1.2))) + sway(u, 1.1, 0.12, i), 0);
        o.setDial(u * 0.8);
        // The watches go through the agents together, one per second.
        const step = Math.floor(u), k2 = inOut(prog(u % 1, 0, 0.35)), n = AGENTS.length;
        o.setScreen(c => watchScreen.face(c, (agent + Math.max(0, step - 1)) % n, (agent + step) % n, step ? k2 : 1));
      });
    },
    front(t) {
      const k = back(prog(t, S.end + 0.2, 0.55));
      g.save(); g.translate(610, 146); g.scale(k, k); logo(0, 0, 150, (1 - k) * -0.7); g.restore();
      words(g, 'OpenComs', 712, 196, 138, t, S.end + 0.3, { weight: 800 });
      words(g, NEUTRAL ? 'Open source. For your watch and phone. Early test version.' : 'Open source. Android and Wear OS, early test version.', 960, 282, 40, t, S.end + 0.5, { align: 'center', step: 0.035, weight: 500, color: '#C3CEDD' });
      const c = back(prog(t, S.end + 0.9, 0.5));
      if (c > 0) {
        g.save(); g.translate(960, 362); g.scale(c, c); g.fillStyle = yellow; rounded(g, -218, -42, 436, 84, 42); g.fill();
        g.font = `700 42px ${MONO}`; g.fillStyle = ink; g.textAlign = 'center'; g.textBaseline = 'middle'; g.fillText('npx opencoms', 0, 3); g.restore();
      }
      burst(g, 330, 1080, t, S.end + 0.55, 46, [yellow, coral, '#12A583', white, sky], { speed: 1500, seed: 20 });
      burst(g, 1590, 1080, t, S.end + 0.55, 46, [yellow, coral, '#12A583', white, sky], { speed: 1500, seed: 140 });
      if (!NEUTRAL) {
        g.globalAlpha = 0.6 * prog(t, S.end + 0.8, 0.5); g.fillStyle = white; g.font = `500 19px ${FONT}`; g.textAlign = 'center'; g.textBaseline = 'alphabetic';
        g.fillText(`The agents' names${LOGOS ? ' and logos' : ''} belong to their owners. OpenComs isn't affiliated with them.`, 960, 1060); g.globalAlpha = 1; g.textAlign = 'left';
      }
    },
  },
};

const ORDER = Object.keys(S);
/** Where the next scene opens from, as a part of the picture. */
const FROM = { reveal: [0.5, 0.62], talk: [0.72, 0.5], dial: [0.72, 0.5], allow: [0.5, 0.43], inbox: [0.27, 0.5], record: [0.85, 0.65], setup: [0.7, 0.5], end: [0.77, 0.55] };
const buffers = [canvas(W, H), canvas(W, H)];

function draw(name, t, into) {
  g = into.getContext('2d');
  g.clearRect(0, 0, W, H);
  for (const a of actors) a.visible = false;
  scenes[name].back(t);
  renderer.render(world, camera);
  g.drawImage(renderer.domElement, 0, 0);
  scenes[name].front(t);
  return into;
}

export function frame(t) {
  const m = main.getContext('2d');
  let i = ORDER.findLastIndex(n => t >= S[n]);
  const next = ORDER[i + 1], half = 0.21, near = next && t > S[next] - half ? i + 1 : i > 0 && t < S[ORDER[i]] + half ? i : 0;
  if (!near) m.drawImage(draw(ORDER[i], t, buffers[0]), 0, 0);
  else {
    const name = ORDER[near], [fx, fy] = FROM[name], k = opening(t, S[name]), x = fx * W, y = fy * H;
    const far = Math.hypot(Math.max(x, W - x), Math.max(y, H - y));
    m.drawImage(draw(ORDER[near - 1], t, buffers[0]), 0, 0);
    disc(m, x, y, far * 1.12 * k, white, 0.92);
    m.save(); m.beginPath(); m.arc(x, y, far * 1.02 * k * (0.86 + 0.14 * k), 0, 7); m.clip();
    m.drawImage(draw(name, t, buffers[1]), 0, 0);
    m.restore();
  }
  const dark = Math.max(1 - prog(t, 0, 0.35), prog(t, LENGTH - 0.6, 0.55));
  if (dark > 0) { m.globalAlpha = dark; m.fillStyle = '#05070A'; m.fillRect(0, 0, W, H); m.globalAlpha = 1; }
  return main;
}
window.film = { init, frame, LENGTH };
