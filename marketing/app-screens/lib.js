// What the watch and phone screens share: fonts, colours, text the way Android lays it out, icons, logos.
export const FONT = '"Roboto Variable", Roboto, sans-serif';
export const MONO = '"Roboto Mono", monospace';

/** Same table as Brands.kt. `mark` is the logo's file; `ink`, `surface` and `cleared` are its `face` and `cleared` in characters/logos/logos.json. */
export const AGENTS = {
  claude: { name: 'Claude', accent: '#E07A5F', mark: 'claude', surface: '#F5F4ED', ink: '#A8482A', letters: 'C' },
  chatgpt: { name: 'ChatGPT', accent: '#10A37F', mark: 'chatgpt', surface: '#0D0D0D', ink: '#FFFFFF', letters: 'GPT' },
  codex: { name: 'Codex', accent: '#10A37F', mark: 'codex', surface: '#FFFFFF', ink: '#0D0D0D', letters: '</>', tag: 'Codex' },
  gemini: { name: 'Gemini', accent: '#4F8EF7', mark: 'gemini', surface: '#1E1F20', ink: '#8AB4F8', letters: 'Ge' },
  grok: { name: 'Grok', accent: '#D0D3D8', mark: 'grok', surface: '#050505', ink: '#FFFFFF', letters: 'Gr' },
  copilot: { name: 'GitHub Copilot', accent: '#3FA9F5', mark: 'github', surface: '#24292F', ink: '#FFFFFF', letters: 'C', tag: 'Copilot' },
  openrouter: { name: 'OpenRouter', accent: '#7C7FF2', mark: 'openrouter', surface: '#FFFFFF', ink: '#6420E0', letters: 'OR', cleared: true },
  openclaw: { name: 'OpenClaw', accent: '#F2545B', mark: 'openclaw', surface: '#1A1A1F', ink: '#FF7A7A', letters: 'OC' },
  hermes: { name: 'Hermes Agent', accent: '#C9A227', mark: 'hermes', surface: '#0D1117', ink: '#FFFFFF', letters: 'H' },
  ollama: { name: 'Ollama', accent: '#B9C2CF', letters: 'Ol' },
  lmstudio: { name: 'LM Studio', accent: '#8B7CF6', letters: 'LM' },
};
export const agentOf = (a) => (typeof a === 'string' ? AGENTS[a] ?? { name: a, accent: '#7DD3FC', letters: a[0].toUpperCase() } : { ...AGENTS[a.kind], ...a });

/** Whether [a] is drawn with its logo. [logos]: 'letters' = never, 'cleared' = where its owner allows it, 'all' = always (drafts only). true and false are 'all' and 'letters'. */
export const hasLogo = (a, logos) => {
  if (typeof logos === 'boolean') logos = logos ? 'all' : 'letters';
  if (!['letters', 'cleared', 'all'].includes(logos)) throw new Error(`logos is 'letters', 'cleared' or 'all', not ${logos}`);
  return !!a.mark && (logos === 'all' || (logos === 'cleared' && !!a.cleared));
};

const pictures = {};
/** Call once before drawing. [root] = where the repository is served, with a slash at the end. */
export async function loadScreens({ root = '/' } = {}) {
  const res = `${root}apps/android/`;
  const get = (key, src) => new Promise((ok, no) => {
    const i = new Image();
    i.onload = () => { pictures[key] = i; ok(); };
    i.onerror = () => no(new Error(`No picture at ${src}`));
    i.src = src;
  });
  const marks = [...new Set(Object.values(AGENTS).map((a) => a.mark).filter(Boolean))];
  await Promise.all([
    ...marks.map((m) => get(`face_${m}`, `${res}ui/src/main/res/drawable-nodpi/face_${m}.png`)),
    ...marks.map((m) => get(`logo_${m}`, `${res}ui/src/main/res/drawable-nodpi/logo_${m}.png`)),
    ...[300, 400, 500, 600, 700].map((w) => document.fonts.load(`${w} 20px "Roboto Variable"`)),
    document.fonts.load('400 20px "Roboto Mono"'),
  ]);
}

// ---------------------------------------------------------------- numbers
export const clamp = (x, a = 0, b = 1) => Math.min(b, Math.max(a, x));
export const lerp = (a, b, k) => a + (b - a) * k;
export const part = (t, from, len) => clamp((t - from) / len);
export const easeOut = (k) => 1 - (1 - k) ** 3;
export const easeInOut = (k) => (k < 0.5 ? 4 * k ** 3 : 1 - (-2 * k + 2) ** 3 / 2);
/** Android's FastOutSlowIn, closely enough. */
export const fast = (k) => easeInOut(clamp(k) ** 0.75);

export const alpha = (hex, a) => {
  const n = parseInt(hex.slice(1, 7), 16);
  return `rgba(${n >> 16},${(n >> 8) & 255},${n & 255},${a})`;
};
export const mix = (a, b, k) => {
  const p = (h) => [1, 3, 5].map((i) => parseInt(h.slice(i, i + 2), 16));
  const [x, y] = [p(a), p(b)];
  return '#' + x.map((v, i) => Math.round(lerp(v, y[i], k)).toString(16).padStart(2, '0')).join('');
};
const light = (hex) => {
  const [r, g, b] = [1, 3, 5].map((i) => (parseInt(hex.slice(i, i + 2), 16) / 255) ** 2.2);
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
};
export const clock = (s) => {
  const [h, m, n] = [Math.floor(s / 3600), Math.floor(s / 60) % 60, String(Math.floor(s % 60)).padStart(2, '0')];
  return h ? `${h}:${String(m).padStart(2, '0')}:${n}` : `${m}:${n}`;
};

// ---------------------------------------------------------------- text
const ASCENT = 0.7917; // where Roboto's baseline is in a line
const fontOf = (o) => `${o.weight ?? 400} ${o.size}px ${o.font ?? FONT}`;
function setFont(x, o) {
  x.font = fontOf(o);
  x.letterSpacing = `${o.spacing ?? 0}px`;
}
export function widthOf(x, s, o) {
  setFont(x, o);
  return x.measureText(s).width - (o.spacing ?? 0);
}
/** Words into lines, like Android: greedy, at spaces. A line break in the text stays. */
export function wrap(x, s, o, max) {
  setFont(x, o);
  const out = [];
  for (const para of String(s).split('\n')) {
    let line = '';
    for (const w of para.split(' ')) {
      const next = line ? `${line} ${w}` : w;
      if (line && x.measureText(next).width - (o.spacing ?? 0) > max) {
        out.push(line);
        line = w;
      } else line = next;
    }
    out.push(line);
  }
  if (o.lines && out.length > o.lines) {
    out.length = o.lines;
    let last = `${out[o.lines - 1]}…`;
    while (x.measureText(last).width > max && last.length > 2) last = `${last.slice(0, -2).trimEnd()}…`;
    out[o.lines - 1] = last;
  }
  return out;
}
export const lineOf = (o) => o.line ?? o.size * 1.172;
export const heightOf = (x, s, o, max = Infinity) => wrap(x, s, o, max).length * lineOf(o);
/**
 * Text whose top is at [top]. [left] is the box it is in, [max] the box's width, `align` its place there.
 * `shown` = only so many characters are there yet; the lines are already where they will end up.
 * Returns the height.
 */
export function text(x, s, left, top, max, o) {
  const lines = wrap(x, s, o, max);
  const lh = lineOf(o);
  x.fillStyle = o.color;
  x.textAlign = 'left';
  x.textBaseline = 'alphabetic';
  let rest = o.shown ?? Infinity;
  lines.forEach((l, i) => {
    const w = x.measureText(l).width - (o.spacing ?? 0);
    const at = o.align === 'center' ? left + (max - w) / 2 : o.align === 'right' ? left + max - w : left;
    if (rest > 0) x.fillText(rest >= l.length ? l : l.slice(0, rest), at, top + i * lh + lh * ASCENT);
    rest -= l.length + 1;
  });
  x.letterSpacing = '0px';
  return lines.length * lh;
}
/** One line with its middle at [cx], [cy]. */
export const label = (x, s, cx, cy, o) => text(x, s, cx - 1000, cy - lineOf(o) / 2, 2000, { ...o, align: 'center' });

// ---------------------------------------------------------------- shapes
export function round(x, l, t, w, h, r, fill, stroke, lineWidth = 1) {
  x.beginPath();
  x.roundRect(l, t, w, h, Array.isArray(r) ? r : Math.min(r, w / 2, h / 2));
  if (fill) { x.fillStyle = fill; x.fill(); }
  if (stroke) { x.strokeStyle = stroke; x.lineWidth = lineWidth; x.stroke(); }
}
export function disc(x, cx, cy, r, fill) {
  x.beginPath();
  x.arc(cx, cy, Math.max(0, r), 0, 7);
  x.fillStyle = fill;
  x.fill();
}
export function ring(x, cx, cy, r, w, color, from = 0, sweep = 360) {
  x.beginPath();
  x.arc(cx, cy, Math.max(0, r), (from * Math.PI) / 180, ((from + sweep) * Math.PI) / 180);
  x.strokeStyle = color;
  x.lineWidth = w;
  x.lineCap = 'round';
  x.stroke();
}
export function clipped(x, path, draw) {
  x.save();
  x.beginPath();
  path(x);
  x.clip();
  draw();
  x.restore();
}
/** A picture with its own transparency and size, around its middle. */
export function layer(x, a, scale, cx, cy, draw) {
  if (a <= 0.003) return;
  x.save();
  x.globalAlpha *= a;
  x.translate(cx, cy);
  x.scale(scale, scale);
  x.translate(-cx, -cy);
  draw();
  x.restore();
}

// ---------------------------------------------------------------- icons, on the app's own 24-unit grid
export function icon(x, name, cx, cy, size, color) {
  const u = size / 24;
  x.save();
  x.translate(cx - size / 2, cy - size / 2);
  x.scale(u, u);
  Object.assign(x, { strokeStyle: color, fillStyle: color, lineWidth: 2, lineCap: 'round', lineJoin: 'round' });
  const poly = (close, ...p) => {
    x.beginPath();
    x.moveTo(p[0], p[1]);
    for (let i = 2; i < p.length; i += 2) x.lineTo(p[i], p[i + 1]);
    if (close) x.closePath();
  };
  const line = (...p) => { poly(false, ...p); x.stroke(); };
  const shut = (...p) => { poly(true, ...p); x.stroke(); };
  const full = (...p) => { poly(true, ...p); x.fill(); };
  const box = (l, t, w, h, r) => { x.beginPath(); x.roundRect(l, t, w, h, r); x.stroke(); };
  const circle = (a, b, r, fill) => { x.beginPath(); x.arc(a, b, r, 0, 7); fill ? x.fill() : x.stroke(); };
  const arc = (a, b, r, from, sweep) => { x.beginPath(); x.arc(a, b, r, (from * Math.PI) / 180, ((from + sweep) * Math.PI) / 180); x.stroke(); };
  ({
    back: () => line(15, 5, 8, 12, 15, 19),
    next: () => line(9, 5, 16, 12, 9, 19),
    check: () => { x.lineWidth = 3; line(5, 12.5, 10, 17.5, 19, 7); },
    plus: () => { line(12, 5, 12, 19); line(5, 12, 19, 12); },
    send: () => { line(12, 20, 12, 4.5); line(5.5, 11, 12, 4.5, 18.5, 11); },
    play: () => full(7, 4.5, 19.5, 12, 7, 19.5),
    pause: () => { full(6.5, 5, 10, 5, 10, 19, 6.5, 19); full(14, 5, 17.5, 5, 17.5, 19, 14, 19); },
    watch: () => { circle(12, 12, 6.5); line(8.6, 5.8, 9.4, 2, 14.6, 2, 15.4, 5.8); line(8.6, 18.2, 9.4, 22, 14.6, 22, 15.4, 18.2); line(12, 9.5, 12, 12, 13.8, 13.2); },
    phone: () => { box(6.5, 2.5, 11, 19, 2.5); line(11, 18, 13, 18); },
    menu: () => [6, 12, 18].forEach((y) => line(3.5, y, 20.5, y)),
    inbox: () => { shut(3.5, 13, 6.5, 5, 17.5, 5, 20.5, 13, 20.5, 19, 3.5, 19); line(3.5, 13, 8.5, 13, 10, 15.5, 14, 15.5, 15.5, 13, 20.5, 13); },
    share: () => { line(12, 14.5, 12, 3); line(7.5, 7.5, 12, 3, 16.5, 7.5); line(5, 12, 5, 20.5, 19, 20.5, 19, 12); },
    mic: () => { box(8.5, 2.5, 7, 12, 3.5); arc(12, 11.5, 7, 0, 180); line(12, 18.5, 12, 21.5); },
    record: () => { circle(12, 12, 9); circle(12, 12, 4.5, true); },
    more: () => [5, 12, 19].forEach((a) => circle(a, 12, 1.8, true)),
    pencil: () => { shut(4, 20, 5, 15.5, 16, 4.5, 19.5, 8, 8.5, 19); line(13.5, 7, 17, 10.5); },
    computer: () => { box(4.5, 4.5, 15, 11, 2); line(2, 19.5, 22, 19.5); },
    copy: () => { box(9, 9, 11, 11, 2.5); line(5, 15, 4, 15, 4, 4, 15, 4, 15, 5); },
    // the watch's own, slightly different ones
    phoneSmall: () => { box(6.5, 2, 11, 20, 2.5); x.lineWidth = 1.8; line(10.5, 18.5, 13.5, 18.5); },
    micSolid: () => {
      x.beginPath(); x.roundRect(7.92, 0, 8.16, 13.92, 4.08); x.fill();
      x.lineWidth = 2.4; x.beginPath(); x.ellipse(12, 10.8, 7.68, 7.44, 0, 0, Math.PI); x.stroke(); line(12, 18.72, 12, 22.56);
    },
    close: () => { line(5.5, 5.5, 18.5, 18.5); line(18.5, 5.5, 5.5, 18.5); },
    camera: () => { shut(3, 7.5, 7.5, 7.5, 9, 4.5, 15, 4.5, 16.5, 7.5, 21, 7.5, 21, 19.5, 3, 19.5); circle(12, 13, 3.5); },
    picture: () => { box(3, 4.5, 18, 15, 2.5); line(4, 17.5, 9, 11.5, 13, 16, 15.5, 13.5, 20, 17.5); circle(15.5, 9, 1.4, true); },
    file: () => { shut(5.5, 3, 14, 3, 18.5, 7.5, 18.5, 21, 5.5, 21); line(9, 12, 15, 12); line(9, 16, 13, 16); },
    again: () => { arc(12, 12, 7.5, -60, 300); line(11.5, 2.5, 15.8, 5.6, 11.8, 9); },
    bars: () => { line(6, 19, 6, 13); line(12, 19, 12, 5); line(18, 19, 18, 9); },
    star: () => { x.beginPath(); for (let i = 0; i < 10; i++) { const a = ((-90 + i * 36) * Math.PI) / 180, r = i % 2 ? 5.4 : 12; x.lineTo(12 + r * Math.cos(a), 12 + r * Math.sin(a)); } x.fill(); },
  })[name]();
  x.restore();
}

// ---------------------------------------------------------------- agents
export const inkOf = (a, logos) => (hasLogo(a, logos) ? a.ink : light(a.accent) > 0.35 ? '#15161A' : '#FFFFFF');

/** NameTag.kt: our own small word below a logo that two agents share. [s] = the letters' size. */
function nameTag(x, a, cx, cy, s) {
  if (!a.tag) return;
  const dark = light(a.surface) > 0.5, o = { size: s, line: s * 1.2, weight: 600, color: dark ? '#F2F4F7' : '#15161A' };
  const w = widthOf(x, a.tag, o) + s, h = s * 1.44;
  round(x, cx - w / 2, cy - h / 2, w, h, h / 2, dark ? '#15161A' : '#F2F4F7', 'rgba(255,255,255,.22)');
  label(x, a.tag, cx, cy, o);
}

/** LogoFace.kt: the logo, or the letters, fills a whole round of [d]. */
export function logoFace(x, a, cx, cy, d, logos) {
  const r = d / 2;
  clipped(x, (p) => p.arc(cx, cy, r, 0, 7), () => {
    const face = hasLogo(a, logos) && pictures[`face_${a.mark}`];
    if (face) {
      x.fillStyle = a.surface;
      x.fillRect(cx - r, cy - r, d, d);
      x.drawImage(face, cx - r, cy - r, d, d);
      if (d >= 150) nameTag(x, a, cx, cy + d * 0.265, d * 0.06);
      return;
    }
    const g = x.createLinearGradient(0, cy - r, 0, cy + r);
    g.addColorStop(0, mix(a.accent, '#ffffff', 0.12));
    g.addColorStop(1, mix(a.accent, '#000000', 0.12));
    x.fillStyle = g;
    x.fillRect(cx - r, cy - r, d, d);
    label(x, a.letters, cx, cy - d * 0.06, { size: d * ([0, 0.56, 0.42][a.letters.length] ?? 0.3), weight: 600, color: inkOf(a, false) });
  });
}

/** AiBadge.kt: the round logo with a ring that shows what the agent is doing. [t] = seconds, for what moves. */
export function badge(x, a, cx, cy, s, state, t, logos) {
  const r = s * 0.38;
  const talk = state === 'talking' ? 0.5 - 0.5 * Math.cos((t / 0.22) * Math.PI) : 0;
  x.save();
  x.translate(cx, cy);
  if (talk) x.scale(1 + 0.035 * talk, 1 + 0.035 * talk);
  if (state === 'listening') {
    for (const k of [0, 0.5]) {
      const p = (t / 1.4 + k) % 1;
      ring(x, 0, 0, r * (1.04 + 0.26 * p), s * 0.022, alpha(a.accent, (1 - p) * 0.55));
    }
  } else if (state === 'idle') {
    const g = x.createRadialGradient(0, 0, 0, 0, 0, r * 1.25);
    g.addColorStop(0, alpha(a.accent, 0.15));
    g.addColorStop(1, alpha(a.accent, 0));
    disc(x, 0, 0, r * 1.25, g);
  }
  const logo = hasLogo(a, logos) && pictures[`logo_${a.mark}`];
  if (logo) clipped(x, (p) => p.arc(0, 0, r, 0, 7), () => x.drawImage(logo, -r, -r, 2 * r, 2 * r));
  else {
    const g = x.createLinearGradient(-r, -r, r, r);
    g.addColorStop(0, mix(a.accent, '#ffffff', 0.18));
    g.addColorStop(1, mix(a.accent, '#000000', 0.28));
    disc(x, 0, 0, r, g);
    label(x, a.letters, 0, 0, { size: s * ([0, 0.32, 0.25][a.letters.length] ?? 0.19), weight: 600, color: light(a.accent) > 0.55 ? '#15161A' : '#FFFFFF' });
  }
  ring(x, 0, 0, r, s * 0.012, 'rgba(255,255,255,.14)');
  if (logo && s >= 36) nameTag(x, a, 0, s * 0.38, clamp(s * 0.17, 8, 18));
  const o = r * 1.13;
  if (state === 'thinking') {
    ring(x, 0, 0, o, s * 0.03, alpha(a.accent, 0.18));
    x.rotate((t / 1.2) * 2 * Math.PI);
    const g = x.createConicGradient(0, 0, 0);
    g.addColorStop(0, alpha(a.accent, 0));
    g.addColorStop(0.84, a.accent);
    g.addColorStop(1, alpha(a.accent, 0));
    ring(x, 0, 0, o, s * 0.035, g, 0, 300);
  } else if (state === 'talking') ring(x, 0, 0, o, s * (0.022 + 0.02 * talk), alpha(a.accent, 0.45 + 0.5 * talk));
  x.restore();
}
