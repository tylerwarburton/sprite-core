// Easing, text and 2D drawing helpers. Everything is a function of time, so a frame always comes out the same.
/** Upright, for phones: ?shape=tall. */
export const TALL = new URLSearchParams(location.search).get('shape') === 'tall';
/** ?scene=tap: an answer with one tap takes the recorder's place. */
export const TAPS = new URLSearchParams(location.search).get('scene') === 'tap';
export const [W, H] = TALL ? [1080, 1920] : [1920, 1080];
export const FONT = '"Inter Display", Inter, sans-serif';
export const MONO = '"JetBrains Mono", monospace';
export const COL = { ink: '#0D1117', yellow: '#FFCA25', sky: '#5CC3F5', green: '#3FBF7A', white: '#FFFFFF', coral: '#EC7F62' };

export const clamp = (x, a = 0, b = 1) => Math.min(b, Math.max(a, x));
export const lerp = (a, b, k) => a + (b - a) * k;
/** How far `t` is into a move that starts at `at` and takes `d` seconds, 0 to 1. */
export const prog = (t, at, d) => clamp((t - at) / d);
export const inOut = k => (k < 0.5 ? 4 * k * k * k : 1 - Math.pow(-2 * k + 2, 3) / 2);
export const out = k => 1 - Math.pow(1 - k, 3);
export const outQuint = k => 1 - Math.pow(1 - k, 5);
export const into = k => k * k * k;
export const back = (k, s = 1.5) => (k <= 0 ? 0 : 1 + (s + 1) * Math.pow(k - 1, 3) + s * Math.pow(k - 1, 2));
export const spring = k => (k <= 0 ? 0 : k >= 1 ? 1 : 1 - Math.pow(2, -9 * k) * Math.cos(k * 14));
export const rnd = i => { const x = Math.sin(i * 127.1 + 11.7) * 43758.5453; return x - Math.floor(x); };

export function canvas(w, h) {
  const c = document.createElement('canvas');
  c.width = w; c.height = h;
  return c;
}
export const image = src => new Promise((ok, no) => {
  const i = new Image();
  i.onload = () => ok(i);
  i.onerror = () => no(new Error('missing picture: ' + src));
  i.src = src;
});

export function rounded(g, x, y, w, h, r) { g.beginPath(); g.roundRect(x, y, w, h, r); }
export function disc(g, x, y, r, color, alpha = 1) {
  g.globalAlpha = alpha; g.fillStyle = color;
  g.beginPath(); g.arc(x, y, Math.max(0, r), 0, 7); g.fill();
  g.globalAlpha = 1;
}
export function ring(g, x, y, r, alpha, color, width) {
  if (alpha <= 0) return;
  g.globalAlpha = alpha; g.strokeStyle = color; g.lineWidth = width;
  g.beginPath(); g.arc(x, y, Math.max(0, r), 0, 7); g.stroke();
  g.globalAlpha = 1;
}
/** A soft pool of light, for the dark scenes. */
export function glow(g, x, y, r, color, alpha = 1) {
  const q = g.createRadialGradient(x, y, 0, x, y, r);
  q.addColorStop(0, color); q.addColorStop(1, color.slice(0, 7) + '00');
  g.globalAlpha = alpha; g.fillStyle = q; g.fillRect(0, 0, W, H); g.globalAlpha = 1;
}
export function shadow(g, x, y, w, alpha = 0.3) {
  g.save(); g.translate(x, y); g.scale(1, 0.15);
  const q = g.createRadialGradient(0, 0, 0, 0, 0, w);
  q.addColorStop(0, `rgba(0,0,0,${alpha})`); q.addColorStop(0.5, `rgba(0,0,0,${alpha * 0.45})`); q.addColorStop(1, 'rgba(0,0,0,0)');
  g.fillStyle = q; g.fillRect(-w, -w, 2 * w, 2 * w); g.restore();
}

/** One line of words that rise out of their own baseline, one after the other. `leave` = when they go again. */
export function words(g, text, x, y, size, t, at, { color = COL.white, step = 0.07, align = 'left', weight = 750, leave = Infinity, font = FONT, track = -0.028 } = {}) {
  g.save();
  g.font = `${weight} ${size}px ${font}`;
  g.letterSpacing = size * track + 'px';
  g.textBaseline = 'alphabetic'; g.textAlign = 'left'; g.fillStyle = color;
  const list = text.split(' '), space = g.measureText(' ').width;
  const total = list.reduce((a, w) => a + g.measureText(w).width + space, -space);
  let cx = align === 'center' ? x - total / 2 : align === 'right' ? x - total : x;
  list.forEach((w, i) => {
    const m = g.measureText(w).width, k = outQuint(prog(t, at + i * step, 0.6)), gone = into(prog(t, leave + i * 0.025, 0.28));
    if (k > 0 && gone < 1) {
      g.save();
      // The line is a slot the word comes up through.
      g.beginPath(); g.rect(cx - size * 0.3, y - size * 1.02, m + size * 0.6, size * 1.32); g.clip();
      g.globalAlpha = clamp(k * 3) * (1 - gone);
      g.translate(cx, y + (1 - k) * size * 1.15 - gone * size * 1.1);
      g.rotate((1 - k) * 0.09);
      g.fillText(w, 0, 0);
      g.restore();
    }
    cx += m + space;
  });
  g.restore();
  return total;
}

export function burst(g, x, y, t, at, n, colors, { speed = 900, fall = 900, seed = 0, life = 1.7 } = {}) {
  const d = t - at;
  if (d < 0 || d > life) return;
  for (let i = 0; i < n; i++) {
    const a = rnd(i + seed) * 6.283, v = speed * (0.35 + 0.65 * rnd(i + seed + 50)), q = 8 + 14 * rnd(i + seed + 90);
    g.save();
    g.globalAlpha = clamp((life - d) * 2.2);
    g.translate(x + Math.cos(a) * v * d * (1 - 0.25 * d), y + Math.sin(a) * v * d * (1 - 0.25 * d) + fall * d * d * 0.5);
    g.rotate(a + d * 9 * (rnd(i + 7) - 0.5)); g.scale(1, Math.cos(d * 11 + i));
    g.fillStyle = colors[i % colors.length];
    if (i % 3) g.fillRect(-q / 2, -q / 3, q, q * 0.66);
    else { g.beginPath(); g.arc(0, 0, q * 0.42, 0, 7); g.fill(); }
    g.restore();
  }
}

/** Sound bars. `level` runs 0 to 1. */
export function bars(g, x, y, t, n, color, level, { width = 12, gap = 24, height = 120 } = {}) {
  g.fillStyle = color;
  for (let i = 0; i < n; i++) {
    const e = Math.sin(((i + 0.5) / n) * Math.PI), h = width + height * level * e * (0.3 + 0.7 * Math.abs(Math.sin(t * 9 + i * 1.7) * Math.cos(t * 5.3 + i * 0.6)));
    rounded(g, x + i * gap, y - h / 2, width, h, width / 2); g.fill();
  }
}

/** The new scene opens as a growing circle just before `at`. Draws the edge; the scene itself is clipped to it. */
export function opening(t, at, d = 0.42) { return inOut(prog(t, at - d / 2, d)); }
