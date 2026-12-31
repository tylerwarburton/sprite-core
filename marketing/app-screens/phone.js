// The phone app, drawn live. Each part follows its Kotlin file in apps/android/phone, named above it.
import { MONO, agentOf, alpha, badge, clamp, clipped, clock, disc, heightOf, icon, layer, lerp, ring, round, text, widthOf, wrap } from './lib.js';

const W = 360, H = 780; // dp
const TOP = 34, END = H - 18; // the status bar and the gesture bar
const L = 20, R = W - 20, IN = R - L; // PageEdge
const Bg = '#0E1116', Card = '#181D25', Hairline = '#262D38', Ink = '#F3F5F8', Muted = '#9DA7B6', Good = '#68D391', Warn = '#F6AD55', Bad = '#FC8181', Brand = '#7DD3FC';
const Gold = '#FFD166', Red = '#E5484D';
const type = (size, o = {}) => ({ size, line: 24, spacing: 0.5, color: Ink, ...o });
const strong = (size, o = {}) => type(size, { weight: 600, spacing: -0.01 * size, ...o });

/**
 * Draws one moment of the phone. The same state always gives the same picture. See README.md for every field.
 * `state.screen` names the screen; `state.from` and `state.k` (0..1) show the change from another one.
 * Returns where things to tap are, as { name: [u, v] } with 0..1 from the top left.
 */
export function drawPhone(ctx, state, { logos = 'cleared', size = ctx.canvas.width } = {}) {
  const env = { x: ctx, logos, t: state.t ?? 0, hits: {}, press: state.press ?? {}, dy: 0 };
  ctx.save();
  ctx.scale(size / W, size / W);
  ctx.fillStyle = Bg;
  ctx.fillRect(0, 0, W, H);
  const k = clamp(state.k ?? 1);
  // MainActivity.kt: 0.22 s, the new screen slides in a little while the old one goes
  if (state.from && k < 1) layer(ctx, clamp(1 - k * 1.8), 1, 0, 0, () => SCREENS[state.from.screen]({ ...env, hits: {}, press: {} }, state.from));
  ctx.save();
  if (state.from) ctx.translate((1 - k) * (W / 12), 0);
  layer(ctx, state.from ? k : 1, 1, 0, 0, () => SCREENS[state.screen](env, state));
  ctx.restore();
  if (state.screen !== 'scanner') round(ctx, W / 2 - 54, H - 9, 108, 4, 2, 'rgba(255,255,255,.55)');
  ctx.restore();
  return Object.fromEntries(Object.entries(env.hits).map(([n, [a, b]]) => [n, [a / W, b / H]]));
}

// ---------------------------------------------------------------- Design.kt
const hit = (env, name, x, y) => { env.hits[name] = [x, y + env.dy]; };
function touched(env, name, l, t, w, h, r) {
  const p = env.press[name] ?? 0;
  if (p) round(env.x, l, t, w, h, r, `rgba(255,255,255,${0.16 * p})`);
  hit(env, name, l + w / 2, t + h / 2);
}
const say = (env, s, y, o, max = IN, l = L) => text(env.x, s, l, y, max, o);
const middle = (env, s, y, o, max = IN) => text(env.x, s, L, y, max, { align: 'center', ...o });

function topBar(env, title, { back = true, menu, right = [], rename } = {}) {
  const y = TOP + 6;
  let from = L;
  if (menu) { icon(env.x, 'menu', L + 24, y + 28, 22, Ink); hit(env, 'menu', L + 24, y + 28); if (menu.dot) dot(env, L + 24 + 9, y + 28 - 9, Brand); from = L + 52; }
  else if (back) { icon(env.x, 'back', 28, y + 28, 30, Ink); hit(env, 'back', 28, y + 28); from = 60; }
  if (title) {
    const o = strong(22, { line: 27 }), room = R - from - right.length * 48 - (rename ? 28 : 0);
    say(env, title, y + 14.5, { ...o, lines: 1 }, room, from);
    if (rename) icon(env.x, 'pencil', from + Math.min(room, widthOf(env.x, title, o)) + 16, y + 28, 16, Muted);
  }
  right.forEach((r, i) => {
    const cx = R - 24 - (right.length - 1 - i) * 48;
    icon(env.x, r.icon, cx, y + 28, 22, Ink);
    if (r.dot) dot(env, cx + 9, y + 19, r.dot);
    hit(env, r.icon, cx, y + 28);
  });
  return y + 56;
}
const dot = ({ x }, cx, cy, color) => { disc(x, cx, cy, 6, Bg); disc(x, cx, cy, 4, color); };

function progress(env, y, at, n, color = Brand) {
  let l = W / 2 - (28 + 14 * (n - 1) + 6 * (n - 1)) / 2;
  for (let i = 0; i < n; i++) { const w = i === at ? 28 : 14; round(env.x, l, y + 12, w, 4, 2, i <= at ? color : Hairline); l += w + 6; }
  return y + 28;
}
function heading(env, y, title, hint) {
  y += middle(env, title, y, strong(26, { line: 32 }));
  if (hint) y += 6 + middle(env, hint, y + 6, type(15, { line: 21, color: Muted }));
  return y;
}
/** Things pinned at the bottom, from the last one up. Returns where they start. */
function bottom(env, big, quiet, { color = Muted, enabled = true, name = 'main' } = {}) {
  let y = END - 12;
  if (quiet) { y -= 48; middle(env, quiet, y + 12, type(15, { weight: 500, color, spacing: 0.1 })); hit(env, 'quiet', W / 2, y + 24); }
  if (big) {
    y -= 54;
    round(env.x, L, y, IN, 54, 27, enabled ? Brand : Card);
    touched(env, name, L, y, IN, 54, 27);
    middle(env, big, y + 15, type(17, { weight: 600, spacing: 0.1, color: enabled ? Bg : Muted }));
  }
  return y - 12;
}
function pill(env, s, l, t, color) {
  const o = type(12, { weight: 500, color, line: 24 }), w = widthOf(env.x, s, o) + 20;
  round(env.x, l, t, w, 24 + 8, 16, alpha(color, 0.14));
  text(env.x, s, l + 10, t + 4, 300, o);
  return w;
}
function tick(env, cx, cy, on) {
  if (on > 0) { disc(env.x, cx, cy, 12 * on, Brand); icon(env.x, 'check', cx, cy, 14 * on, Bg); }
  if (on < 1) ring(env.x, cx, cy, 11.25, 1.5, alpha(Muted, 0.6 * (1 - on)));
}
/** Rows on one card, split by hairlines. rows = [{ h, draw(y), light, name }] */
function group(env, y, rows, start = 72) {
  if (!rows.length) return y;
  const total = rows.reduce((a, r) => a + r.h, 0) + rows.length - 1;
  round(env.x, L, y, IN, total, 20, Card);
  clipped(env.x, (p) => p.roundRect(L, y, IN, total, 20), () => {
    let at = y;
    rows.forEach((r, i) => {
      if (i) { env.x.fillStyle = Hairline; env.x.fillRect(L + start, at, IN - start, 1); at += 1; }
      if (r.light) { env.x.fillStyle = alpha(Brand, 0.12 * r.light); env.x.fillRect(L, at, IN, r.h); }
      if (r.name) touched(env, r.name, L, at, IN, r.h, 0);
      r.draw(at);
      at += r.h;
    });
  });
  return y + total;
}
const vendor = (id) => ({
  claude: ['Your plan', 'API key'], chatgpt: ['Your plan', 'API key'], gemini: ['Free API key'], grok: ['Your plan', 'API key'], copilot: ['Your plan'], openrouter: ['API key'],
}[id] ?? ['On your computer']);
function vendorRow(env, id, end, light) {
  const a = agentOf(id);
  return {
    h: 82, name: id, light,
    draw(y) {
      badge(env.x, a, L + 38, y + 41, 52, 'idle', env.t, env.logos);
      text(env.x, a.name, L + 72, y + 12, 200, type(17, { weight: 500, line: 22 }));
      let l = L + 72;
      for (const w of vendor(id)) l += pill(env, w, l, y + 38, w === 'Your plan' ? Brand : Muted) + 6;
      end(R - 28, y + 41);
    },
  };
}

const section = (env, y, words) => { say(env, words, y + 20, type(14, { weight: 500, color: Muted }), IN, L + 4); return y + 52; };
function lead(env, y, words) { return y + 4 + say(env, words, y + 4, type(16, { line: 23, color: Muted })) + 20; }
const tile = (env, name, color = Ink) => (cx, cy) => { round(env.x, cx - 20, cy - 20, 40, 40, 12, color === Ink ? Hairline : alpha(color, 0.16)); icon(env.x, name, cx, cy, 20, color); };
const face = (env, id) => (cx, cy) => badge(env.x, agentOf(id), cx, cy, 52, 'idle', env.t, env.logos);
/** ListRow: `lead(cx, cy)` on the left, `end(cx, cy)` on the right, `tag` = [words, colour] under the detail */
function listRow(env, title, { detail, lead: left, end, tag, name, light } = {}) {
  const inner = 22 + (detail ? 20 : 0) + (tag ? 29 : 0), h = Math.max(72, inner + 24);
  return {
    h, name, light,
    draw(y) {
      const at = y + (h - inner) / 2;
      left?.(L + 38, y + h / 2);
      text(env.x, title, L + 72, at, 206, type(17, { line: 22, weight: 500, lines: 1 }));
      if (detail) text(env.x, detail, L + 72, at + 22, 216, type(14, { line: 20, color: Muted, lines: 1 }));
      if (tag) smallPill(env, tag[0], L + 72, at + (detail ? 47 : 27), tag[1]);
      end?.(R - 28, y + h / 2);
    },
  };
}
function smallPill(env, s, l, t, color) {
  const o = type(12, { weight: 500, color, line: 16 }), w = widthOf(env.x, s, o) + 20;
  round(env.x, l, t, w, 24, 12, alpha(color, 0.14));
  text(env.x, s, l + 10, t + 4, 300, o);
  return w;
}
const arrow = (env) => (cx, cy) => icon(env.x, 'next', cx + 3, cy, 18, Muted);
const good = (env) => (cx, cy) => icon(env.x, 'check', cx + 3, cy, 18, Good);
/** A page that scrolls between the top bar and `end`. `draw(y)` returns where it stops; `scroll` in dp, or 'end'. */
function scrolling(env, y0, end, scroll, draw) {
  const run = (dy) => { let stop; clipped(env.x, (p) => p.rect(0, y0, W, end - y0), () => { env.x.save(); env.dy = -dy; env.x.translate(0, -dy); stop = draw(y0); env.dy = 0; env.x.restore(); }); return stop; };
  if (scroll !== 'end') return run(scroll ?? 0);
  env.x.save(); env.x.globalAlpha = 0; const stop = run(0); env.x.restore();
  return run(Math.max(0, stop - end));
}

// ---------------------------------------------------------------- Illustrations.kt
const Line = '#3A4250', Screen = '#0B0E13';
function picture(env, y, scene, color, p) {
  const h = 232, x = env.x;
  round(x, L, y, IN, h, 24, Card);
  const w = IN - 56, u = Math.min(w / 1.6, h - 56), cx = W / 2, cy = y + h / 2;
  x.save();
  if (scene === 'terminal') {
    const sw = u * 1.3, sh = u * 0.78, l = cx - sw / 2, t = cy - u / 2 + u * 0.04, lh = u * 0.09;
    round(x, l, t, sw, sh, u * 0.05, Line);
    round(x, l + u * 0.04, t + u * 0.04, sw - u * 0.08, sh - u * 0.08, u * 0.03, Screen);
    round(x, l - u * 0.12, t + sh, sw + u * 0.24, u * 0.07, u * 0.035, Line);
    const ol = l + u * 0.04, ot = t + u * 0.04, ow = sw - u * 0.08, typed = Math.min(1, p * 1.6);
    round(x, ol + u * 0.06, ot + u * 0.08, u * 0.05, lh * 0.6, 1, color);
    round(x, ol + u * 0.14, ot + u * 0.08, Math.max(1, (ow - u * 0.2) * typed), lh * 0.6, 1, 'rgba(255,255,255,.85)');
    if (p > 0.7) round(x, ol + u * 0.06, ot + u * 0.08 + lh * 1.6, ow * 0.5, lh * 0.5, 1, alpha(color, 0.7));
    if (p > 0.85) round(x, ol + u * 0.06, ot + u * 0.08 + lh * 2.9, ow * 0.35, lh * 0.5, 1, alpha(color, 0.5));
  } else if (scene === 'scan') {
    const pw = u * 0.55, ph = u * 0.98, l = cx - pw / 2, t = cy - ph / 2;
    round(x, l, t, pw, ph, u * 0.08, Line);
    round(x, l + u * 0.03, t + u * 0.05, pw - u * 0.06, ph - u * 0.1, u * 0.05, Screen);
    const q = (pw - u * 0.06) * 0.7, c = q / 7, qx = cx - q / 2, qy = cy - q / 2;
    [0b1110111, 0b1010101, 0b1110111, 0b0001000, 0b1101011, 0b1010110, 0b1110101].forEach((row, r) => { for (let k = 0; k < 7; k++) if ((row >> (6 - k)) & 1) { x.fillStyle = 'rgba(255,255,255,.85)'; x.fillRect(qx + k * c, qy + r * c, c * 0.9, c * 0.9); } });
    Object.assign(x, { strokeStyle: color, lineWidth: u * 0.02, lineCap: 'round' });
    for (const [ox, oy] of [[0, 0], [1, 0], [0, 1], [1, 1]]) {
      const px = qx - c * 0.4 + ox * (q + c * 0.8), py = qy - c * 0.4 + oy * (q + c * 0.8), b = q * 0.18;
      x.beginPath(); x.moveTo(px + (ox ? -b : b), py); x.lineTo(px, py); x.lineTo(px, py + (oy ? -b : b)); x.stroke();
    }
    const ly = qy + q * (p < 0.5 ? p * 2 : 2 - p * 2);
    x.lineWidth = u * 0.012; x.beginPath(); x.moveTo(qx - c * 0.3, ly); x.lineTo(qx + q + c * 0.3, ly); x.stroke();
  } else {
    const k = Math.min(1, p / 0.25), r = u * 0.18 * k, w2 = (p * 1.5) % 1;
    disc(x, cx, cy, u * 0.45, alpha(Good, 0.18));
    disc(x, cx, cy, u * 0.32 * k, Good);
    Object.assign(x, { strokeStyle: '#fff', lineWidth: r * 0.35, lineCap: 'round', lineJoin: 'miter' });
    x.beginPath(); x.moveTo(cx - r * 0.9, cy); x.lineTo(cx - r * 0.25, cy + r * 0.65); x.lineTo(cx + r * 0.95, cy - r * 0.6); x.stroke();
    ring(x, cx, cy, u * (0.35 + 0.15 * w2), u * 0.015, alpha(color, 1 - w2));
  }
  x.restore();
  return y + h;
}

// ---------------------------------------------------------------- SetupScreens.kt
function hero(env, cy, size, agent) {
  const { x } = env, cx = W / 2, r = size * 0.33;
  round(x, cx - r * 0.62, cy - size / 2, r * 1.24, size, r * 0.3, Card);
  round(x, cx + r * 0.98, cy - r * 0.2, r * 0.17, r * 0.4, r * 0.06, '#4A5464');
  disc(x, cx, cy, r * 1.07, '#39424F');
  disc(x, cx, cy, r * 0.97, '#07090C');
  badge(x, agentOf(agent), cx, cy, size * 0.54, 'listening', env.t, env.logos);
}
/** A step of linking one agent: whose it is, how far, a moving picture, a title. Returns where the rest goes. */
function step(env, s, scene, at, title, hint, big, quiet) {
  const a = agentOf(s.agent ?? 'claude');
  let y = topBar(env, '');
  bottom(env, big, quiet, { enabled: !/…$/.test(big ?? '') });
  badge(env.x, a, W / 2, y + 44, 64, 'idle', env.t, env.logos);
  y = progress(env, y + 80, at, 3, a.accent) + 8;
  y = picture(env, y, scene, a.accent, s.p ?? (env.t / 2.4) % 1) + 24;
  return heading(env, y, title, hint) + 20;
}
function command(env, y, where, line) {
  round(env.x, L, y, IN, 88, 16, '#07090C', Hairline);
  say(env, where, y + 18, type(13, { color: Muted }), 200, L + 18);
  say(env, line, y + 46, type(15, { font: MONO }), 240, L + 18);
  icon(env.x, 'copy', R - 76, y + 44, 18, Brand);
  say(env, 'Copy', y + 32, type(14, { weight: 500, color: Brand }), 60, R - 18 - 38);
  return y + 88;
}
function spinner(env, y, color) {
  ring(env.x, W / 2, y + 18, 16, 4, Hairline);
  ring(env.x, W / 2, y + 18, 16, 4, color, env.t * 300, 90 + 60 * Math.sin(env.t * 3));
}

const SCREENS = {
  welcome(env, s) {
    const y = TOP + (END - 90 - TOP - 356) / 2;
    hero(env, y + 130, 260, s.agent ?? 'claude');
    middle(env, 'OpenComs', y + 296, type(36, { weight: 600, line: 24, spacing: 0.5 }));
    middle(env, 'Your agents, on your wrist', y + 332, type(17, { color: Muted }));
    bottom(env, 'Get started');
  },
  /** `picked` = { claude: 1, … }, each 0..1 while its tick appears. `scroll` in dp. */
  pick(env, s) {
    const y0 = topBar(env, ''), end = bottom(env, 'Continue', null, { enabled: Object.values(s.picked ?? {}).some((v) => v > 0.5) });
    clipped(env.x, (p) => p.rect(0, y0, W, end - y0), () => {
      env.x.save();
      env.x.translate(0, -(s.scroll ?? 0));
      env.dy = -(s.scroll ?? 0);
      const y = heading(env, progress(env, y0, 0, 3), 'Which agents do you use?') + 20;
      group(env, y, ['claude', 'chatgpt', 'gemini', 'grok', 'copilot', 'openrouter', 'openclaw', 'hermes', 'ollama', 'lmstudio'].map((id) => vendorRow(env, id, (cx, cy) => tick(env, cx, cy, s.picked?.[id] ?? 0), s.picked?.[id] ?? 0)));
      env.dy = 0;
      env.x.restore();
    });
  },
  /** `list`, and `done`, the ones already linked */
  first(env, s) {
    const done = s.done ?? [];
    const y0 = topBar(env, '');
    if (done.length) bottom(env, 'Next: your watch'); else bottom(env, null, 'Skip to my watch');
    const y = heading(env, progress(env, y0, 1, 3), done.length ? 'Set up the next one' : 'Which one first?') + 20;
    group(env, y, (s.list ?? ['claude', 'chatgpt']).map((id) => vendorRow(env, id, (cx, cy) => (done.includes(id) ? icon(env.x, 'check', cx + 3, cy, 18, Good) : icon(env.x, 'next', cx + 3, cy, 18, Muted)))));
  },
  connect(env, s) {
    const a = agentOf(s.agent ?? 'claude');
    let y = topBar(env, '');
    bottom(env, null, 'Skip for now');
    badge(env.x, a, W / 2, y + 68, 112, 'idle', env.t, env.logos);
    y = heading(env, y + 128, `Connect ${a.name}`) + 28;
    const option = (name, title, detail, best) => {
      const o = type(14, { color: Muted }), h = 40 + (best ? 40 : 0) + 28 + heightOf(env.x, detail, o, IN - 70);
      round(env.x, L, y, IN, h, 20, Card, best ? alpha(Brand, 0.6) : null);
      touched(env, name, L, y, IN, h, 20);
      if (best) pill(env, 'Recommended', L + 20, y + 20, Brand);
      const t = y + 20 + (best ? 40 : 0);
      say(env, title, t, type(18, { weight: 500 }), IN, L + 20);
      say(env, detail, t + 28, o, IN - 70, L + 20);
      icon(env.x, 'next', R - 29, y + h / 2, 18, Muted);
      y += h + 12;
    };
    option('plan', `Use my ${a.name} plan`, `${s.plans ?? 'Pro, Max or Team'}, through your computer`, true);
    option('key', 'Use an API key', 'Billed separately');
  },
  command(env, s) {
    // longer than most phones, so the middle scrolls behind the button
    const end = END - 12 - 54 - 12, far = Math.max(0, 736 - end) * clamp(s.scroll ?? 0);
    clipped(env.x, (p) => p.rect(0, TOP + 62, W, end - TOP - 62), () => {
      env.x.save();
      env.x.translate(0, -far);
      const y = step({ ...env, hits: {} }, s, 'terminal', 0, 'Run this on your computer', 'Just once. The rest happens here.');
      command(env, command(env, y, 'Windows', 'npx.cmd opencoms') + 10, 'Mac or Linux', 'npx opencoms');
      env.x.restore();
    });
    topBar(env, '');
    bottom(env, 'Done');
  },
  /** `busy` = the code was read */
  scan(env, s) {
    const y = step(env, s, 'scan', 1, 'Scan the code', null, s.busy ? 'Connecting…' : 'Scan QR code', 'Paste the link instead');
    middle(env, 'No code? Type qr where the command runs.', y, type(14, { color: Muted }));
  },
  /** Google's scanner, not ours: the camera picture (`camera(ctx, w, h)` draws it) with a frame. `found` 0..1 */
  scanner(env, s) {
    const { x } = env;
    x.fillStyle = '#15181d';
    x.fillRect(0, 0, W, H);
    x.save();
    s.camera?.(x, W, H);
    x.restore();
    const q = lerp(236, 216, s.found ?? 0), l = (W - q) / 2, t = H * 0.44 - q / 2;
    x.beginPath(); x.rect(0, 0, W, H); x.roundRect(l, t, q, q, 28);
    x.fillStyle = 'rgba(0,0,0,.45)'; x.fill('evenodd');
    round(x, l, t, q, q, 28, null, s.found ? '#8AB4F8' : '#fff', 4);
    middle(env, 'Scan QR code', H * 0.17, type(22, { line: 28, color: '#fff', spacing: 0 }));
  },
  /** `title` and `hint` as the app words them: Checking DESKTOP-1…, Saying hello to Claude… */
  linking(env, s) {
    const a = agentOf(s.agent ?? 'claude');
    spinner(env, step(env, s, s.scene ?? 'terminal', 2, s.title, s.hint, null, 'Cancel'), a.accent);
  },
  connected(env, s) {
    const a = agentOf(s.agent ?? 'claude');
    const top = topBar(env, ''), end = bottom(env, s.next === false ? 'Done' : 'Next', `Unlink ${a.name}`, { color: Bad });
    const cy = (top + end - 219) / 2 + 74;
    badge(env.x, a, W / 2, cy, 148, 'idle', env.t, env.logos);
    disc(env.x, W / 2 + 46, cy + 46, 22, Bg);
    disc(env.x, W / 2 + 46, cy + 46, 18, Good);
    icon(env.x, 'check', W / 2 + 46, cy + 46, 20, Bg);
    heading(env, cy + 86, `${a.name} connected`, s.how ?? `Your ${a.name} plan`);
  },
  /** HomeScreen.kt, SettingsScreen. `agents`, `scroll` in dp */
  settings(env, s) {
    const y0 = topBar(env, 'Settings');
    scrolling(env, y0, END, s.scroll, (top) => {
      let y = group(env, top + 12, [listRow(env, 'Your watch', { detail: 'Connected nearby', lead: tile(env, 'watch'), end: good(env) }), listRow(env, 'Your computer', { detail: 'Connected to this phone', lead: tile(env, 'computer'), end: good(env) })]);
      y = group(env, y + 16, [listRow(env, 'Voice', { lead: tile(env, 'play'), end: arrow(env), name: 'voice' }), listRow(env, 'Recorder', { detail: 'Experimental', lead: tile(env, 'record'), end: arrow(env) })]);
      y = section(env, y, 'Your agents');
      y = group(env, y, [...(s.agents ?? ['claude', 'chatgpt', 'grok']).map((id) => listRow(env, agentOf(id).name, { lead: face(env, id), end: good(env), name: id })), listRow(env, 'Add an agent', { lead: tile(env, 'plus', Brand), end: arrow(env) })]);
      y = group(env, y + 16, [listRow(env, 'Urgent calls', { detail: 'Who may ring you', lead: tile(env, 'phone'), end: arrow(env) }), listRow(env, 'Connection details', { detail: 'Where each agent runs, and usage', lead: tile(env, 'bars'), end: arrow(env) })]);
      return y + 24;
    });
  },
  /**
   * SetupScreens.kt, a linked agent's page. `model`, `thinking` = ModelCard; `mode` = ask, auto or full and `name` for ModeCard
   * ("Before Codex acts"); `slide` = [from mode, 0..1] while the choice changes, `confirm` 0..1 = the question before Full auto.
   */
  agent(env, s) {
    const a = agentOf(s.agent ?? 'claude'), { x } = env;
    const top = topBar(env, ''), end = bottom(env, 'Done', `Unlink ${a.name}`, { color: Bad });
    scrolling(env, top, end, s.scroll ?? 'end', (y0) => {
      const cy = y0 + 74;
      badge(x, a, W / 2, cy, 148, 'idle', env.t, env.logos);
      disc(x, W / 2 + 46, cy + 46, 22, Bg); disc(x, W / 2 + 46, cy + 46, 18, Good); icon(x, 'check', W / 2 + 46, cy + 46, 20, Bg);
      let y = heading(env, cy + 86, `${a.name} connected`, `Your ${a.name} plan`);
      if (s.model) {
        y += 24;
        round(x, L, y, IN, 152, 20, Card);
        say(env, `How ${a.name} answers`, y + 16, type(16, { weight: 500 }), IN, L + 16);
        [['model', 'Model', s.model], ['thinking', 'Thinking', s.thinking]].forEach(([name, label, value], i) => {
          const t = y + 48 + i * 48;
          touched(env, name, L, t, IN, 48, 0);
          say(env, label, t + 12, type(15, { color: Muted }), 100, L + 16);
          say(env, value, t + 12, type(15, { align: 'right' }), IN - 40 - 78, L + 78);
          icon(x, 'next', R - 24, t + 24, 16, Muted);
        });
        y += 152;
      }
      if (s.mode) {
        y += 24;
        const k = s.confirm ?? 0, who = s.name ?? a.name, note = type(14, { line: 19 });
        const lines = { ask: 'You decide each time', auto: 'You decide only what its safety check stops', full: 'Nothing is checked' };
        const warn = `Nothing is checked. A bad email or web page could make ${who} delete or send your files.`;
        const more = heightOf(x, warn, note, IN - 32) + 12 + 44, h = 32 + 24 + 12 + 52 + 12 + lerp(heightOf(x, lines[s.mode], note, IN - 32), more, k);
        round(x, L, y, IN, h, 20, Card);
        say(env, `Before ${who} acts`, y + 16, type(16, { weight: 500 }), IN, L + 16);
        const t = y + 52, w = (IN - 32 - 8) / 3, all = ['ask', 'auto', 'full'], names = ['Ask', 'Auto', 'Full auto'];
        round(x, L + 16, t, IN - 32, 52, 26, Hairline);
        all.forEach((id, i) => {
          const on = s.mode === id, l = L + 20 + i * w;
          if (on) round(x, l, t + 4, w, 44, 22, Brand);
          touched(env, id, l, t + 4, w, 44, 22);
          text(x, names[i], l, t + 14, w, type(15, { weight: 600, align: 'center', color: on ? Bg : Ink }));
        });
        layer(x, 1 - k, 1, 0, 0, () => say(env, lines[s.mode], t + 64, { ...note, color: s.mode === 'full' ? Warn : Muted }, IN - 32, L + 16));
        layer(x, k, 1, 0, 0, () => {
          const b = t + 64 + say(env, warn, t + 64, { ...note, color: Warn }, IN - 32, L + 16) + 12, half = (IN - 44) / 2;
          round(x, L + 16, b, half, 44, 22, Hairline); round(x, L + 28 + half, b, half, 44, 22, Warn);
          if (k > 0.9) { touched(env, 'cancel', L + 16, b, half, 44, 22); touched(env, 'turnOn', L + 28 + half, b, half, 44, 22); }
          text(x, 'Cancel', L + 16, b + 10, half, type(15, { weight: 600, align: 'center' }));
          text(x, 'Turn on', L + 28 + half, b + 10, half, type(15, { weight: 600, align: 'center', color: Bg }));
        });
        y += h;
      }
      return y + 12;
    });
  },
  /** ModelScreens.kt, TunePage. `title` = Model or Thinking, `hint`, `list` = [{ id, name, about, best }], `on` = the chosen id, `was` and `turn` 0..1 while it changes */
  tune(env, s) {
    const y = lead(env, topBar(env, s.title), s.hint);
    group(env, y, s.list.map((c) => {
      const about = type(14, { line: 20, color: Muted }), h = Math.max(60, 20 + 21 + (c.about ? 20 : 0));
      const k = s.on === c.id ? s.turn ?? 1 : s.was === c.id ? 1 - (s.turn ?? 1) : 0;
      return { h, name: c.id, draw(t) {
        const at = t + (h - (c.about ? 41 : 21)) / 2;
        text(env.x, c.name, L + 16, at, 230, type(16, { line: 21, weight: 500 }));
        if (c.about) text(env.x, c.about, L + 16, at + 21, c.best ? 160 : 250, { ...about, lines: 1 });
        if (c.best) { const o = type(12, { weight: 500 }); smallPill(env, 'Recommended', R - 28 - 24 - widthOf(env.x, 'Recommended', o) - 20, t + h / 2 - 12, Brand); }
        tick(env, R - 28, t + h / 2, k);
      } };
    }), 0);
  },
  /** VoiceSettings.kt, VoiceMain. `voices` = [{ agent, detail, tag: [words, good] }] */
  voice(env, s) {
    let y = topBar(env, 'Voice');
    y = section(env, y, 'Who sounds like what');
    y = group(env, y, s.voices.map((v) => listRow(env, agentOf(v.agent).name, { detail: v.detail, tag: [v.tag[0], v.tag[1] ? Good : Muted], lead: face(env, v.agent), end: arrow(env), name: v.agent, light: v.light })));
    y = section(env, y, 'Listening');
    y = group(env, y, [listRow(env, 'Speech to text', { detail: `With ${agentOf(s.hears ?? 'chatgpt').name}`, lead: face(env, s.hears ?? 'chatgpt'), end: arrow(env) })]);
    y = section(env, y, 'Extra');
    group(env, y, [listRow(env, 'Kokoro', { detail: 'On this phone', lead: heart(env), end: arrow(env), name: 'kokoro' })]);
  },
  /** VoiceSettings.kt, VoicePick for an agent without its own voice. `with` = the chosen service, `services` = its choices, `voices` = [{ id, name, note }], `on`, `playing` */
  voicePick(env, s) {
    const a = agentOf(s.agent), local = s.with === 'kokoro', { x } = env;
    const y0 = topBar(env, `${a.name}'s voice`);
    scrolling(env, y0, END, s.scroll, (top) => {
      let y = top + 12;
      const h = local ? 164 : 196;
      round(x, L, y, IN, h, 20, Card);
      say(env, `${a.name} has no voice for other apps`, y + 16, type(16, { line: 22, weight: 500 }), IN - 32, L + 16);
      say(env, local ? 'Kokoro speaks, ChatGPT listens for it.' : 'ChatGPT speaks and listens for it.', y + 38, type(14, { line: 20, color: Muted }), IN - 32, L + 16);
      ['Talking', ...(local ? [] : ['Listening'])].forEach((n, i) => {
        const t = y + 68 + i * 32;
        say(env, n, t + 4, type(16), 200, L + 16);
        smallPill(env, 'Works', R - 16 - widthOf(x, 'Works', type(12, { weight: 500 })) - 20, t + 4, Good);
      });
      say(env, 'Test again', y + h - 16 - 36, type(15, { weight: 500, color: Brand, spacing: 0.1 }), 200, L + 28);
      y = section(env, y + h, 'Speak with');
      y = group(env, y, [
        listRow(env, 'ChatGPT', { detail: 'Borrowed', lead: face(env, 'chatgpt'), end: (cx, cy) => tick(env, cx, cy, local ? 0 : 1), name: 'chatgpt' }),
        listRow(env, 'Kokoro', { detail: 'On this phone', lead: heart(env), end: (cx, cy) => tick(env, cx, cy, local ? 1 : 0), name: 'kokoro' }),
      ]);
      y = section(env, y, `${local ? 'Kokoro' : 'ChatGPT'} voices`);
      return group(env, y, s.voices.map((v) => listRow(env, v.name, { detail: v.note, lead: tile(env, 'play'), end: (cx, cy) => tick(env, cx, cy, s.on === v.id ? 1 : 0), name: v.id }))) + 24;
    });
  },
  /** ApprovalScreens.kt, ModeStep. `mode` = auto, ask or full */
  mode(env, s) {
    const a = agentOf(s.agent ?? 'claude'), mode = s.mode ?? 'auto';
    const names = { auto: 'Auto', ask: 'Ask', full: 'Full auto' };
    let y = topBar(env, '');
    bottom(env, `Use ${names[mode]}`);
    badge(env.x, a, W / 2, y + 44, 64, 'idle', env.t, env.logos);
    y = heading(env, y + 80, `What may ${a.name} do by itself?`, 'You can change this any time') + 24;
    for (const [id, line] of [['auto', 'You decide only what its safety check stops'], ['ask', 'You decide each time'], ['full', `Nothing is checked. A bad email or web page could make ${a.name} delete or send your files.`]]) {
      const o = type(14, { line: 19, color: id === 'full' ? Warn : Muted }), first = id === 'auto' ? 36 : 0;
      const h = 40 + first + 28 + heightOf(env.x, line, o, IN - 76);
      round(env.x, L, y, IN, h, 20, Card, mode === id ? Brand : null);
      touched(env, id, L, y, IN, h, 20);
      if (first) pill(env, 'Recommended', L + 20, y + 20, Brand);
      say(env, names[id], y + 20 + first, type(18, { weight: 500 }), IN, L + 20);
      say(env, line, y + 48 + first, o, IN - 76, L + 20);
      tick(env, R - 32, y + h / 2, mode === id ? 1 : 0);
      y += h + 12;
    }
  },
  /** The last step. `watch` = its name; without one it is still looking. `sent` = the test hello went out */
  watch(env, s) {
    let y = topBar(env, '');
    if (s.watch) bottom(env, 'Finish'); else bottom(env, "Open my watch's app", 'Later');
    y = progress(env, y, 2, 3);
    hero(env, y + 148, 240, s.agent ?? 'claude');
    y += 296;
    y = s.watch ? heading(env, y, `${s.watch} connected`, 'Turn the dial to pick an agent.\nHold to talk, let go to send.') : heading(env, y, 'Connect your watch', 'Looking for it…');
    if (!s.watch) return;
    const c = s.sent ? Good : Brand, words = s.sent ? 'Sent! Check your watch' : 'Send a test hello', o = type(15, { weight: 500, color: c });
    const w = widthOf(env.x, words, o) + 64;
    y += 16;
    round(env.x, W / 2 - w / 2, y, w, 48, 24, alpha(c, 0.14));
    touched(env, 'hello', W / 2 - w / 2, y, w, 48, 24);
    icon(env.x, s.sent ? 'check' : 'send', W / 2 - w / 2 + 28, y + 24, 16, c);
    say(env, words, y + 12, o, 300, W / 2 - w / 2 + 44);
  },

  /**
   * HomeScreen.kt. `agents`, `agent` = the one shown, `chat` = [{ me, text, watch, shown }], `typing`, `draft`, `ask` = a request
   * on a card { from, title, to, about, text, done }, `unread` and `recorder` for the icons on top.
   */
  home(env, s) {
    const { x } = env, now = agentOf(s.agent ?? 'claude');
    // HomeTop.kt and AgentPicker.kt: the menu, then the agents. The chosen one says its name, the others are only their logo.
    let y = TOP + 8;
    const cy = y + 32;
    icon(x, 'menu', 38, cy, 22, Ink); hit(env, 'menu', 38, cy);
    if (s.update || s.unread) { disc(x, 53, cy - 9, 6, Bg); disc(x, 53, cy - 9, 4, Brand); }
    hit(env, 'inbox', 38, cy);
    const list = s.agents ?? ['claude', 'chatgpt', 'grok', 'openclaw'];
    // the row scrolls until the chosen one is all there (`rowAt` 0..1 lets it get there)
    const before = list.indexOf(s.agent ?? 'claude'), nameW = widthOf(x, now.name, strong(16, { spacing: 0 })) + 92;
    let al = 66 - Math.max(0, 66 + Math.max(0, before) * 56 + nameW + 8 - W) * (s.rowAt ?? 1);
    clipped(x, (p) => p.rect(62, y, W - 62, 64), () => {
      list.forEach((id) => {
        const a = agentOf(id), on = id === (s.agent ?? 'claude');
        if (!on) {
          // one that has scrolled half away is left out, so no sliver of it stands beside the menu
          if (al >= 62) layer(x, 0.6, 1, al + 26, cy, () => badge(x, a, al + 26, cy, 48, 'idle', env.t, env.logos));
          hit(env, id, al + 26, cy);
          al += 56;
          return;
        }
        const o = strong(16, { line: 20, spacing: 0 }), nw = widthOf(x, a.name, o), w = 4 + 48 + 8 + nw + 4 + 12 + 16, line = s.line;
        round(x, al, cy - 28, w, 56, 28, Card);
        badge(x, a, al + 28, cy, 48, s.typing ? 'thinking' : 'idle', env.t, env.logos);
        text(x, a.name, al + 60, cy - (line ? 19 : 10), nw + 2, o);
        if (line) text(x, line, al + 60, cy + 2, 136, type(13, { line: 17, color: Muted, spacing: 0.1, lines: 1 }));
        x.save(); x.strokeStyle = Ink; x.lineWidth = 1.6; x.lineCap = 'round'; x.lineJoin = 'round';
        const ax = al + 60 + nw + 10, ay = cy - (line ? 9 : 0);
        x.beginPath(); x.moveTo(ax - 3.5, ay - 2); x.lineTo(ax, ay + 2); x.lineTo(ax + 3.5, ay - 2); x.stroke(); x.restore();
        hit(env, id, al + w / 2, cy);
        al += w + 4;
      });
      ring(x, al + 26, cy, 19.25, 1.5, Hairline);
      icon(x, 'plus', al + 26, cy, 18, Muted); hit(env, 'add', al + 26, cy);
    });
    y += 72;
    // InputBar: `files` = this agent takes them; `add` 0..1 = Camera, Photos, Files; `picture(ctx, w, h)` = a picked one, `tile` 0..1
    const tray = 92 * (s.add ?? 0), pick = s.picture ? 84 * (s.tile ?? 1) : 0, tall = 56 + tray + pick, foot = END - 12 - tall, line = END - 12 - 56, at = s.files ? 54 : 20;
    round(x, L, foot, IN, tall, 28, Card);
    clipped(x, (p) => p.roundRect(L, foot, IN, tall, 28), () => {
      if (pick > 1) layer(x, s.tile ?? 1, 1, 0, 0, () => {
        clipped(x, (p) => p.roundRect(L + 16, foot + 16, 68, 68, 14), () => { x.translate(L + 16 - 14, foot + 16); s.picture(x, 96, 68); });
        disc(x, L + 78, foot + 22, 12, Card); disc(x, L + 78, foot + 22, 10, Muted); icon(x, 'close', L + 78, foot + 22, 11, Bg);
      });
      if (tray > 1) layer(x, s.add, 1, 0, 0, () => [['camera', 'Camera'], ['picture', 'Photos'], ['file', 'Files']].forEach(([n, name], i) => {
        const w = (IN - 24 - 16) / 3, l = L + 12 + i * (w + 8), t = foot + pick + 12;
        round(x, l, t, w, 80, 18, Hairline);
        touched(env, name, l, t, w, 80, 18);
        icon(x, n, l + w / 2, t + 26, 24, Ink);
        text(x, name, l, t + 44, w, type(14, { weight: 500, align: 'center' }));
      }));
    });
    if (s.files) { const open = (s.add ?? 0) > 0.5; icon(x, open ? 'close' : 'plus', L + 28, line + 28, open ? 16 : 22, open ? Muted : Ink); hit(env, 'add', L + 28, line + 28); }
    const ready = s.draft || s.picture;
    say(env, s.draft || `Message ${now.name}`, line + 17, type(16, { line: 22, color: s.draft ? Ink : Muted, lines: 1 }), IN - 60 - at, L + at);
    disc(x, R - 28, line + 28, 22, ready ? now.accent : Hairline);
    icon(x, ready ? 'send' : 'mic', R - 28, line + 28, 22, ready ? Bg : Ink);
    hit(env, 'talk', R - 28, line + 28);
    // the chat, from the bottom up
    clipped(x, (p) => p.rect(0, y, W, foot - 8 - y), () => {
      let b = foot - 20;
      if (s.ask) b = approvalCard(env, b, s.ask) - 10;
      if (s.typing) { round(x, L, b - 40, 74, 40, [20, 20, 20, 6], Card); for (let i = 0; i < 3; i++) disc(x, L + 23 + i * 14, b - 20, 4, alpha(now.accent, 0.35 + 0.5 * Math.max(0, Math.sin(env.t * 6 - i)))); b -= 50; }
      for (const m of [...(s.chat ?? [])].reverse()) {
        const max = Math.min(IN, m.me ? 300 : 340) - 32, k = m.shown ?? 1, only = { title: m.title, text: m.text, table: m.table, rows: m.rows, screen: m.screen };
        const o = type(16, { line: 22 }), tw = m.table || m.screen ? max : Math.min(max, Math.max(...(m.text ?? '').split('\n').map((l) => widthOf(x, l, o))) + 1);
        const th = rich(env, only, 0, 0, max, now.accent, false), h = th + 22 + (m.me ? 0 : 28), w = Math.max(tw, m.me ? 0 : 120) + 32;
        const tag = m.watch ? 20 : 0, pic = m.picture ? 270 / 1.5 + 4 : 0, doc = m.file ? 65 + 4 : 0;
        if (tag) { layer(x, k, 1, 0, 0, () => { const q = type(12, { line: 16, color: Muted }), qw = widthOf(x, 'From watch', q); text(x, 'From watch', R - 4 - qw, b - 16, 100, q); icon(x, 'watch', R - 14 - qw, b - 8, 12, Muted); }); }
        const t = b - tag - doc - h, l = m.me ? R - w : L;
        layer(x, k, lerp(0.92, 1, k), m.me ? R : L, t + h, () => {
          round(x, l, t, w, h, m.me ? [20, 20, 6, 20] : [20, 20, 20, 6], m.me ? '#2A3342' : Card);
          rich(env, only, l + 16, t + 11, max, now.accent);
          if (!m.me) {
            icon(x, 'play', l + 22, t + h - 21, 12, now.accent); text(x, 'Play', l + 34, t + h - 33, 80, type(14, { weight: 500, color: now.accent }));
            text(x, 'Report', l + 82, t + h - 33, 80, type(14, { color: Muted }));
          }
          if (pic) clipped(x, (p) => p.roundRect(R - 270, t - pic, 270, 180, 16), () => { x.translate(R - 270, t - pic); m.picture(x, 270, 180); });
          if (doc) {
            const name = type(15, { line: 20, weight: 500 }), fw = widthOf(x, m.file.name, name) + 66, ft = t + h + 4;
            round(x, L, ft, fw, 61, 16, Card);
            touched(env, 'file', L, ft, fw, 61, 16);
            icon(x, 'file', L + 27, ft + 30.5, 24, Brand);
            text(x, m.file.name, L + 52, ft + 12, 220, name);
            text(x, m.file.size, L + 52, ft + 32, 220, type(13, { line: 17, color: Muted }));
          }
        });
        b = lerp(b, t - pic - 10, k);
      }
    });
  },
  /** FileViews.kt, Viewer: a text file opened in the app. `name`, `title`, `text`, `list` = [[bold, rest], …], `table` */
  document(env, s) {
    const { x } = env;
    icon(x, 'close', L + 16, TOP + 34, 22, Ink); hit(env, 'close', L + 16, TOP + 34);
    say(env, s.name, TOP + 20.5, strong(22, { line: 27, lines: 1 }), IN - 100, L + 44);
    icon(x, 'share', R - 24, TOP + 34, 22, Ink);
    rich(env, s, L, TOP + 80, IN, Brand);
  },
  /** InboxScreen.kt. `days` = [{ day, mail: [{ agent, text, time, read, ask, shown }] }], `shown` 0..1 lets a row slide in */
  inbox(env, s) {
    let y = topBar(env, 'Inbox');
    (s.days ?? []).filter((d) => d.mail.length).forEach((d, i) => {
      say(env, d.day, y + 12, type(14, { weight: 500, color: Muted }), 200, L + 4);
      if (!i && d.mail.some((m) => !m.read)) { say(env, 'Mark all read', y + 12, type(15, { weight: 500, color: Brand, align: 'right', spacing: 0.1 }), IN - 12); hit(env, 'readAll', R - 50, y + 24); }
      y += 48;
      const rows = d.mail.map((m, n) => {
        const a = agentOf(m.agent), o = type(14, { line: 20, color: m.read ? Muted : Ink, lines: 2 }), k = m.shown ?? 1;
        const full = 28 + Math.max(44, 23 + heightOf(env.x, m.text, o, IN - 88) + (m.ask ? 40 : 0));
        return {
          h: full * k, name: `mail${n}`,
          draw: (t) => layer(env.x, k, 1, 0, 0, () => {
            badge(env.x, a, L + 38, t + 36, 44, 'idle', env.t, env.logos);
            text(env.x, a.name, L + 72, t + 14, 150, type(16, { line: 21, weight: m.read ? 400 : 700 }));
            text(env.x, m.time, L + 72, t + 14, IN - 88 - (m.read ? 0 : 18), type(13, { line: 21, color: m.read ? Muted : Brand, align: 'right' }));
            if (!m.read) disc(env.x, R - 21, t + 24.5, 5, Brand);
            text(env.x, m.text, L + 72, t + 37, IN - 88, o);
            if (m.ask) pill(env, 'Needs your answer', L + 72, t + full - 46, Warn);
          }),
        };
      });
      y = group(env, y, rows.filter((r) => r.h > 0.5)) + 8;
    });
  },
  /** UpdateScreen.kt. `parts` = [{ icon, name, detail, note, state: good | update | busy }], `button` or `loading` 0..1 */
  updates(env, s) {
    const y = topBar(env, 'Updates') + 12;
    group(env, y, (s.parts ?? []).map((p, i) => ({
      h: p.note ? 86 : 72, name: `part${i}`,
      draw(t) {
        const h = p.note ? 86 : 72, top = t + (h - (p.note ? 62 : 42)) / 2;
        round(env.x, L + 18, t + h / 2 - 20, 40, 40, 12, Hairline);
        icon(env.x, p.icon, L + 38, t + h / 2, 20, Ink);
        text(env.x, p.name, L + 72, top, 200, type(17, { line: 22, weight: 500 }));
        text(env.x, p.detail, L + 72, top + 22, 220, type(14, { line: 20, color: Muted }));
        if (p.note) text(env.x, p.note, L + 72, top + 42, 220, type(14, { line: 20, color: Brand }));
        if (p.state === 'good') icon(env.x, 'check', R - 25, t + h / 2, 18, Good); else disc(env.x, R - 20, t + h / 2, 4, Brand);
      },
    })));
    if (s.loading != null) {
      const b = END - 12 - 6;
      round(env.x, L, b, IN, 6, 3, Hairline);
      if (s.loading > 0.01) round(env.x, L, b, IN * clamp(s.loading), 6, 3, Brand);
      middle(env, `Downloading… ${Math.round(s.loading * 100)}%`, b - 34, type(15));
    } else if (s.button) bottom(env, s.button, null, { enabled: !/…$/.test(s.button) });
  },
  /** RecorderScreens.kt, RecorderScreen. `list` = [{ title, detail, shown }] */
  recorder(env, s) {
    const y = topBar(env, 'Recorder', { right: [{ icon: 'more' }] }) + 12;
    group(env, y, (s.list ?? []).map((r, i) => ({
      h: 72 * (r.shown ?? 1), name: `row${i}`,
      draw: (t) => layer(env.x, r.shown ?? 1, 1, 0, 0, () => {
        text(env.x, r.title, L + 16, t + 15, 270, type(17, { line: 22, weight: 500, lines: 1 }));
        text(env.x, r.detail, L + 16, t + 37, 270, type(14, { line: 20, color: Muted, lines: 1 }));
        icon(env.x, 'next', R - 25, t + 36, 18, Muted);
      }),
    })), 16);
    const b = END - 12 - 118;
    ring(env.x, W / 2, b + 44, 38.5, 3, Ink);
    disc(env.x, W / 2, b + 44, 32, Red);
    middle(env, 'Record', b + 90, type(16, { line: 22, weight: 600 }));
    hit(env, 'record', W / 2, b + 44);
  },
  /** RecorderScreens.kt, RecordingPage. `title`, `detail`, `people`, `stars`, `lines` = [{ who, at, time, text, star, shown }], `scroll`, `length`, `at` */
  recording(env, s) {
    const { x } = env;
    const y0 = topBar(env, s.title, { rename: true, right: [{ icon: 'share' }, { icon: 'more' }] });
    const foot = END - 8 - 48;
    round(x, L, foot, IN, 48, 24, Card);
    icon(x, 'play', L + 30, foot + 24, 22, Ink);
    const far = IN - 176, on = far * clamp((s.at ?? 0) / s.length);
    round(x, L + 64, foot + 22, far, 4, 2, Hairline);
    if (on > 1) round(x, L + 64, foot + 22, on, 4, 2, Brand);
    disc(x, L + 64 + on, foot + 24, 7, Brand);
    say(env, `${clock(s.at ?? 0)} / ${clock(s.length)}`, foot + 12, type(13, { color: Muted, align: 'right' }), IN - 18);
    clipped(x, (p) => p.rect(0, y0, W, foot - 8 - y0), () => {
      x.save();
      env.dy = -(s.scroll ?? 0);
      x.translate(0, env.dy);
      let y = y0;
      say(env, s.detail, y, type(15, { color: Muted }));
      y += 40;
      let l = L;
      for (const name of s.people ?? []) {
        const o = type(16, { weight: 500 }), w = widthOf(x, name, o) + 66;
        round(x, l, y, w, 48, 24, Card);
        disc(x, l + 24, y + 24, 18, alpha(Brand, 0.16));
        text(x, name[0], l + 6, y + 12, 36, type(17, { weight: 600, color: Brand, align: 'center' }));
        text(x, name, l + 50, y + 12, 200, o);
        l += w + 8;
      }
      y += 58;
      const sw = s.stars ? 74 : 0, aw = IN - (sw ? sw + 8 : 0);
      round(x, L, y, aw, 48, 24, alpha(Brand, 0.14));
      touched(env, 'ask', L, y, aw, 48, 24);
      const o = type(16, { weight: 500, color: Brand }), tw = widthOf(x, 'Ask an agent', o) + 26;
      icon(x, 'send', L + (aw - tw) / 2 + 9, y + 24, 18, Brand);
      text(x, 'Ask an agent', L + (aw - tw) / 2 + 26, y + 12, 200, o);
      if (sw) { round(x, R - sw, y, sw, 48, 24, Card); touched(env, 'stars', R - sw, y, sw, 48, 24); icon(x, 'star', R - sw / 2 - 9, y + 24, 15, Gold); text(x, String(s.stars), R - sw / 2 + 5, y + 12, 40, type(16, { weight: 500, color: Gold })); }
      y += 60;
      say(env, 'Tap a name or hold a line to change it.', y, type(14, { color: Muted }));
      y += 36;
      for (const r of s.lines ?? []) {
        const pad = r.star ? 14 : 0, q = type(17, { line: 25 }), h = 44 + heightOf(x, r.text, q, IN - 2 * pad), k = r.shown ?? 1;
        layer(x, k, 1, 0, 0, () => {
          if (r.star) { round(x, L, y, IN, h, 14, alpha(Gold, 0.08)); round(x, L, y + 10, 3, h - 20, 1.5, Gold); }
          const name = type(15, { line: 22, weight: 600, color: Brand });
          text(x, r.who, L + pad, y + 10, 150, name);
          const nl = L + pad + widthOf(x, r.who, name) + 10, small = type(13, { line: 22, color: Muted }), stamp = `${clock(r.at)} · ${r.time}`;
          text(x, stamp, nl, y + 10, 200, small);
          if (r.star) icon(x, 'star', nl + widthOf(x, stamp, small) + 15, y + 21, 13, Gold);
          text(x, r.text, L + pad, y + 34, IN - 2 * pad, q);
        });
        y += h + 4;
      }
      env.dy = 0;
      x.restore();
    });
  },
};

/** Kokoro has no logo: its name, the Japanese word for heart. */
const heart = (env) => (cx, cy) => { env.x.fillStyle = Ink; env.x.textAlign = 'center'; env.x.textBaseline = 'middle'; env.x.letterSpacing = '0px'; env.x.font = '700 20px "Noto Sans CJK JP", "Noto Sans JP", "WenQuanYi Zen Hei", sans-serif'; env.x.fillText('心', cx, cy); env.x.textAlign = 'left'; };

/** RichText.kt: a heading, words and a table, as { title, text, table: [[cell, …], …], list }. Returns its height; draws when `on`. */
function rich(env, m, l, t, max, accent, on = true) {
  const { x } = env;
  let y = t;
  const words = (s, o, gap) => { if (y > t) y += gap; if (on) text(x, s, l, y, max, o); y += heightOf(x, s, o, max); };
  if (m.title) words(m.title, type(19, { line: 26, weight: 600 }), 14);
  if (m.text) words(m.text, type(16, { line: 22 }), 8);
  for (const [name, rest] of m.list ?? []) {
    y += y > t ? 8 : 0;
    if (on) { text(x, '•', l, y, 20, type(16, { line: 22, color: Muted })); const o = type(16, { line: 22, weight: 600 }), w = text(x, name, l + 20, y, max, o) && widthOf(x, name, o); text(x, rest, l + 20 + w, y, max, type(16, { line: 22 })); }
    y += 22;
  }
  if (m.table) {
    if (y > t) y += 8;
    const wide = m.table[0].map((_, c) => Math.min(190, Math.max(44, Math.max(...m.table.map((r) => r[c].length)) * 8 + 20)));
    m.table.forEach((row, i) => {
      const k = m.rows == null ? 1 : clamp(m.rows - i);
      if (i) { if (on) { x.fillStyle = alpha(Hairline, k); x.fillRect(l, y, Math.min(max, wide.reduce((a, b) => a + b)), 1); } y += 1; }
      let cl = l;
      row.forEach((cell, c) => { if (on) layer(x, k, 1, 0, 0, () => text(x, cell, cl, y + 7, wide[c] - 12, type(14, { line: 19.25, weight: i ? 400 : 600, color: i ? Ink : Muted }))); cl += wide[c]; });
      y += 33.25;
    });
  }
  if (m.screen) y = screenView(env, m.screen, l, y + (y > t ? 12 : 0), max, accent, on);
  return y - t;
}

/**
 * ScreenViews.kt, ScreenView: the page an agent built, in its message. `parts` and `buttons`; `shown` 0..1 lets it appear part by part.
 * A part is `{ title }`, `{ label, value, slide }` with `slide` 0..1, `{ label, pick: [...], on }`, `{ tick, on }` or `{ label, percent }`.
 * Returns where it ends.
 */
function screenView(env, sc, l, t, w, accent, on) {
  const { x } = env, parts = sc.parts ?? [];
  let y = t;
  const head = (p, value) => {
    if (on) { text(x, p.label, l, y, w - 90, type(16, { line: 21, lines: 1 })); if (value != null) text(x, value, l, y - 1, w, type(18, { line: 23, weight: 700, align: 'right', spacing: 0, color: accent })); }
    y += 23;
  };
  parts.forEach((p, i) => {
    if (i) y += 10;
    const k = clamp((sc.shown ?? 1) * (parts.length + 1) - i), from = y;
    if (on) { x.save(); x.globalAlpha *= k; }
    if (p.title) { if (on) text(x, p.title, l, y, w, type(19, { line: 26, weight: 600 })); y += 26; }
    else if (p.pick) {
      head(p);
      y += 8;
      let pl = l;
      p.pick.forEach((s, n) => {
        const o = type(15, { weight: 500, spacing: 0.1, color: n === p.on ? Bg : Ink }), pw = widthOf(x, s, o) + 36;
        if (on) { round(x, pl, y, pw, 48, 24, n === p.on ? accent : Hairline); touched(env, `pick${n}`, pl, y, pw, 48, 24); text(x, s, pl, y + 12, pw, { ...o, align: 'center' }); }
        pl += pw + 8;
      });
      y += 48;
    } else if (p.tick) {
      const v = +p.on || 0;
      if (on) {
        touched(env, `tick${i}`, l, y, w, 48, 12);
        disc(x, l + 12, y + 24, 12, Hairline);
        if (v > 0) { disc(x, l + 12, y + 24, 12 * v, accent); layer(x, v, 1, 0, 0, () => icon(x, 'check', l + 12, y + 24, 14, Bg)); }
        const o = type(16, { line: 21, color: v > 0.5 ? Muted : Ink, lines: 1 });
        text(x, p.tick, l + 36, y + 13.5, w - 36, o);
        if (v > 0) { x.fillStyle = Muted; x.fillRect(l + 36, y + 24.5, widthOf(x, p.tick, o) * v, 1.3); }
      }
      y += 48;
    } else if (p.percent != null) {
      head(p, `${Math.round(p.percent)}%`);
      if (on) { round(x, l, y + 6, w, 8, 4, Hairline); if (p.percent > 0) round(x, l, y + 6, Math.max(8, (w * p.percent) / 100), 8, 4, accent); }
      y += 14;
    } else {
      head(p, p.value);
      if (on) {
        // Material 3 Slider between the two signs
        const a = l + 48, b = l + w - 48, at = lerp(a + 2, b - 2, clamp(p.slide ?? 0.5)), cy = y + 24;
        text(x, '−', l, cy - 14, 48, type(24, { line: 28, align: 'center', spacing: 0 }));
        text(x, '+', l + w - 48, cy - 14, 48, type(24, { line: 28, align: 'center', spacing: 0 }));
        touched(env, `less${i}`, l, y, 48, 48, 24); touched(env, `more${i}`, l + w - 48, y, 48, 48, 24);
        if (at - 6 > a) round(x, a, cy - 8, at - 6 - a, 16, [8, 2, 2, 8], accent);
        if (b > at + 6) round(x, at + 6, cy - 8, b - at - 6, 16, [2, 8, 8, 2], Hairline);
        disc(x, b - 6, cy, 2, accent);
        round(x, at - 2, cy - 22, 4, 44, 2, accent);
        hit(env, `slide${i}`, at, cy);
      }
      y += 48;
    }
    if (on) x.restore();
    void from;
  });
  const buttons = sc.buttons ?? ['Send'];
  if (buttons.length) {
    y += 14;
    let bl = l;
    buttons.forEach((s, n) => {
      const o = type(16, { weight: 600, spacing: 0, color: n ? Ink : Bg }), bw = widthOf(x, s, o) + 44;
      if (on) { round(x, bl, y, bw, 48, 24, n ? Hairline : accent); touched(env, n ? `button${n}` : 'send', bl, y, bw, 48, 24); text(x, s, bl, y + 12, bw, { ...o, align: 'center' }); }
      bl += bw + 8;
    });
    y += 48 + 4;
  }
  return y;
}

/** ApprovalScreens.kt, ApprovalCard, with its lower edge at [b]. Returns its upper edge. */
function approvalCard(env, b, q) {
  const { x } = env, l = L + 16, w = IN - 32, o = type(15, { line: 21 }), about = type(14, { line: 19, color: Muted });
  const fits = q.text.length <= 180, gap = fits ? 14 : 48; // fitsOnCard: a longer one is cut, with "Read all"
  const cut = (s, st, n) => {
    const all = wrap(x, s, st, w);
    return all.length > n ? `${all.slice(0, n).join(' ').replace(/[\s.,]+$/, '').slice(0, -2)}…` : s;
  };
  const what = fits ? q.text : cut(q.text, o, 3), which = q.about && (fits ? q.about : cut(q.about, about, 2));
  const h = 32 + 24 + 8 + 23 + (q.to ? 24 : 0) + (which ? 4 + heightOf(x, which, about, w) : 0) + 8 + heightOf(x, what, o, w) + gap + 48;
  let y = b - h;
  round(x, L, y, IN, h, 20, Card, alpha(Warn, 0.5));
  y += 16;
  text(x, `${q.from} needs your OK`, l, y, w, type(14, { weight: 500, color: Warn }));
  text(x, q.left ?? '5 min', l, y, w, type(13, { color: Muted, align: 'right' }));
  y += 32;
  y += text(x, q.title, l, y, w, type(18, { weight: 600, line: 23 }));
  if (q.to) y += text(x, `To: ${q.to}`, l, y, w, type(14));
  if (which) y += 4 + text(x, which, l, y + 4, w, about);
  y += 8;
  y += text(x, what, l, y, w, o);
  if (!fits) { text(x, 'Read all', l, y + 15, w, type(15, { weight: 600, color: Brand })); touched(env, 'read', l, y, 80, 48, 12); }
  y += gap;
  const half = (w - 10) / 2;
  round(x, l, y, half, 48, 24, Hairline); touched(env, 'deny', l, y, half, 48, 24);
  round(x, l + half + 10, y, half, 48, 24, Good); touched(env, 'allow', l + half + 10, y, half, 48, 24);
  text(x, 'Deny', l, y + 12, half, type(16, { weight: 600, align: 'center' }));
  text(x, 'Allow', l + half + 10, y + 12, half, type(16, { weight: 600, align: 'center', color: Bg }));
  return b - h;
}
