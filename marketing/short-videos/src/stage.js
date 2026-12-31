// What every short video shares: picture formats, layout, moving type, backgrounds and the closing card.
// Everything is a function of the time t, so a frame always comes out the same.
export const YEL = '#FFCA25', INK = '#0D1117', SKY = '#5CC3F5', GRN = '#2FB56F', COR = '#EC7F62', WHT = '#FFFFFF', RED = '#E5484D';
const FONT = '"Inter Display",Inter,sans-serif';

export const clamp = (x, a = 0, b = 1) => Math.min(b, Math.max(a, x)), mix = (a, b, k) => a + (b - a) * k;
/** 0 to 1 while t runs from `at` for `d` seconds. */
export const part = (t, at, d) => clamp((t - at) / d);
export const ease = k => k < .5 ? 4 * k * k * k : 1 - Math.pow(-2 * k + 2, 3) / 2;
/** 0 to 1 and back: arrives at `from` after `d` seconds on the way, and leaves at `to`. */
export const held = (t, from, to, d = .5, away = d) => ease(part(t, from - d, d)) * (1 - ease(part(t, to, away)));
export const out = k => 1 - Math.pow(1 - k, 3), into = k => k * k * k;
export const back = (k, s = 1.4) => k <= 0 ? 0 : 1 + (s + 1) * Math.pow(k - 1, 3) + s * Math.pow(k - 1, 2);
export const spring = k => k <= 0 ? 0 : k >= 1 ? 1 : Math.pow(2, -9 * k) * Math.sin((k * 8 - .75) * 2 * Math.PI / 3) + 1;
export const rnd = i => { const x = Math.sin(i * 127.1 + 11.7) * 43758.5453; return x - Math.floor(x); };

// Where the device and the words go. `d` is the watch's width in pixels, `p` the phone's height.
// Tall keeps clear of the parts that TikTok, Reels and Shorts cover: the top 220 and the bottom 380 pixels.
export const FORMATS = {
  wide: { W: 1920, H: 1080, cx: 1370, cy: 550, d: 820, p: 980, tx: 120, ty: 540, tw: 760, size: 144, align: 'left', valign: 'middle', sub: 50 },
  square: { W: 1080, H: 1080, cx: 540, cy: 735, d: 570, p: 770, tx: 540, ty: 70, tw: 960, size: 122, align: 'center', valign: 'top', sub: 42 },
  tall: { W: 1080, H: 1920, cx: 540, cy: 1150, d: 890, p: 1180, tx: 540, ty: 215, tw: 960, size: 150, align: 'center', valign: 'top', sub: 52 },
};

export function makeStage(name, icon) {
  const f = { name, ...FORMATS[name] }, { W, H } = f, R = Math.hypot(W, H) / 2;
  const canvas = document.createElement('canvas'); canvas.width = W; canvas.height = H;
  const g = canvas.getContext('2d');
  const S = { ...f, R, g, canvas };

  S.fill = c => { g.fillStyle = c; g.fillRect(0, 0, W, H); };
  S.disc = (x, y, r, c, a = 1) => { if (a <= 0 || r <= 0) return; g.globalAlpha = a; g.fillStyle = c; g.beginPath(); g.arc(x, y, r, 0, 7); g.fill(); g.globalAlpha = 1; };
  S.ring = (x, y, r, a, c, w) => { if (a <= 0 || r <= 0) return; g.globalAlpha = Math.min(1, a); g.strokeStyle = c; g.lineWidth = w; g.beginPath(); g.arc(x, y, r, 0, 7); g.stroke(); g.globalAlpha = 1; };
  S.glow = (x, y, r, c) => { const q = g.createRadialGradient(x, y, 0, x, y, r); q.addColorStop(0, c); q.addColorStop(1, c.slice(0, 7) + '00'); g.fillStyle = q; g.fillRect(0, 0, W, H); };
  S.shadow = (x, y, w, a = .3) => { if (w <= 0) return; g.save(); g.translate(x, y); g.scale(1, .15); const q = g.createRadialGradient(0, 0, 0, 0, 0, w); q.addColorStop(0, `rgba(0,0,0,${a})`); q.addColorStop(1, 'rgba(0,0,0,0)'); g.fillStyle = q; g.fillRect(-w, -w, 2 * w, 2 * w); g.restore(); };
  /** The next background colour floods out from a point. */
  S.flood = (from, to, k, x = S.cx, y = S.cy) => { S.fill(k >= 1 ? to : from); if (k > 0 && k < 1) S.disc(x, y, (R * 1.75) * out(k), to); };

  /** Lines of words that pop in one after the other. A line is [text, at, {col, size, out}]; it shrinks to fit. */
  S.lines = (list, t, { x = S.tx, y = S.ty, w = S.tw, size = S.size, align = S.align, valign = S.valign, lead = 1.04, weight = 800, step = .07 } = {}) => {
    const rows = list.map(([str, at, o = {}]) => { let s = size * (o.size ?? 1); g.font = `${o.weight ?? weight} ${s}px ${FONT}`; g.letterSpacing = -s * .028 + 'px'; const m = g.measureText(str).width; if (m > w) s *= w / m; return { str, at, o, s }; });
    const h = rows.reduce((a, r) => a + r.s * lead, 0); let cy = valign === 'middle' ? y - h / 2 : valign === 'bottom' ? y - h : y;
    for (const r of rows) {
      const { s, o } = r; g.font = `${o.weight ?? weight} ${s}px ${FONT}`; g.letterSpacing = -s * .028 + 'px'; g.textBaseline = 'alphabetic'; g.textAlign = 'left';
      const ws = r.str.split(' '), sp = g.measureText(' ').width, tot = ws.reduce((a, q) => a + g.measureText(q).width + sp, -sp);
      let cx = align === 'center' ? x - tot / 2 : x; const base = cy + s * .84;
      ws.forEach((q, i) => {
        const m = g.measureText(q).width, k = part(t, r.at + i * step, .38), z = part(t, (o.out ?? 1e9) + i * .02, .18);
        if (k > 0 && z < 1) { const e = back(k, 1.6); g.save(); g.globalAlpha = clamp(k * 5) * (1 - z); g.translate(cx + m / 2, base - s * .35 + (1 - out(k)) * s * .55 - into(z) * s * .5); const q2 = mix(.7, 1, e); g.scale(q2, q2); g.fillStyle = o.col ?? WHT; g.fillText(q, -m / 2, s * .35); g.restore(); }
        cx += m + sp;
      });
      cy += s * lead;
    }
    g.letterSpacing = '0px'; return cy;
  };

  S.confetti = (x, y, t, at, n, cols, sp = 900, seed = 0) => {
    const d = t - at; if (d < 0 || d > 1.6) return;
    for (let i = 0; i < n; i++) {
      const a = rnd(i + seed) * 6.283, v = sp * (.3 + .7 * rnd(i + seed + 50)), px = x + Math.cos(a) * v * d * (1 - .28 * d), py = y + Math.sin(a) * v * d * (1 - .28 * d) + 520 * d * d, q = 8 + 15 * rnd(i + seed + 90);
      g.save(); g.globalAlpha = clamp((1.6 - d) * 2.4); g.translate(px, py); g.rotate(a + d * 9 * (rnd(i + 7) - .5)); g.scale(1, Math.cos(d * 11 + i)); g.fillStyle = cols[i % cols.length];
      if (i % 3) g.fillRect(-q / 2, -q / 3, q, q * .66); else { g.beginPath(); g.arc(0, 0, q * .42, 0, 7); g.fill(); } g.restore();
    }
  };
  /** A voice: bars that move. */
  S.wave = (x, y, t, c, amp = 100, n = 19, w = 13, gap = 25) => { g.fillStyle = c; for (let i = 0; i < n; i++) { const e = Math.sin((i + .5) / n * Math.PI), h = w + amp * e * (.3 + .7 * Math.abs(Math.sin(t * 9 + i * 1.7) * Math.cos(t * 5.3 + i * .6))); g.beginPath(); g.roundRect(x + (i - (n - 1) / 2) * gap - w / 2, y - h / 2, w, h, w / 2); g.fill(); } };

  S.icon = (x, y, s, k = 1) => { const e = back(k, 1.7) * s; if (e <= 0) return; g.save(); g.translate(x, y); g.rotate((1 - k) * -.5); g.beginPath(); g.roundRect(-e / 2, -e / 2, e, e, e * .24); g.clip(); g.drawImage(icon, -e / 2, -e / 2, e, e); g.restore(); };

  /** The closing card, the same in every video. It covers everything else. */
  S.end = (t, at, note = 'Android and Wear OS. Early test version.') => {
    if (t < at - .3) return; const k = part(t, at - .3, .4); if (k < 1) S.disc(W / 2, H / 2, R * 1.75 * ease(k), YEL); else S.fill(YEL);
    const u = t - at, s = name === 'wide' ? 200 : name === 'square' ? 190 : 230, y = H / 2 - s * (name === 'tall' ? .95 : .8), o = { x: W / 2, w: W * .86, align: 'center', valign: 'top' };
    S.icon(W / 2, y, s, part(u, 0, .4));
    const b = S.lines([['OpenComs', .1, { col: INK, size: 1.05 }], ['Open source.', .3, { col: INK, size: .46, weight: 700 }]], u, { ...o, y: y + s * .66, lead: 1.12 });
    S.lines([[note, .5, { col: '#0D1117B0', weight: 500 }]], u, { ...o, y: b + 14, size: S.sub * .76, step: .03 });
  };
  return S;
}
