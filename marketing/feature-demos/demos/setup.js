import { easeOut, lerp, onPhone, part, pressed, screens, since, track } from '../stage.js';

const get = 1.9, pick1 = 3.3, pick2 = 3.95, go = 4.8, first = 6.1, plan = 7.5, done = 12.3, scan = 13.5, found = 15.5, linked = 18, next = 19.2, auto = 20.8, hello = 23.3;
const toLaptop = 8.4, toPhone = 11.6;
const list = ['claude', 'chatgpt'];
const picked = (t) => ({ claude: easeOut(part(t, pick1, 0.2)), chatgpt: easeOut(part(t, pick2, 0.2)) });
const D = 0.25; // from a tap to the next screen
const steps = [
  [0, { screen: 'welcome' }],
  [get + D, (d) => ({ screen: 'pick', picked: picked(get + D + d) })],
  [go + D, { screen: 'first', list }],
  [first + D, { screen: 'connect' }],
  [plan + D, { screen: 'command' }],
  [done + D, { screen: 'scan' }],
  [scan + D, (d) => ({ screen: 'scanner', camera: seen(d), found: part(scan + D + d, found, 0.2) })],
  [found + 0.5, { screen: 'linking', scene: 'scan', title: 'Checking your computer…' }],
  [found + 1.5, { screen: 'linking', scene: 'terminal', title: 'Saying hello to Claude…' }],
  [linked, { screen: 'connected' }],
  [next + D, { screen: 'mode', mode: 'auto' }],
  [auto + D, (d) => ({ screen: 'watch', watch: 'Your watch', sent: auto + D + d > hello + 0.15 })],
];

/** Looks like a code but isn't one: a scanner finds nothing in it. */
function ornament(x, l, t, size, ink, paper) {
  const n = 25, c = size / n;
  x.fillStyle = paper; x.fillRect(l - 2 * c, t - 2 * c, size + 4 * c, size + 4 * c);
  x.fillStyle = ink;
  for (let r = 0; r < n; r++) for (let q = 0; q < n; q++) {
    const corner = (r < 8 && q < 8) || (r < 8 && q > 16) || (r > 16 && q < 8);
    if (!corner && (r * 7 + q * 13 + ((r * q) % 5) * 3 + ((r ^ q) % 7)) % 11 < 5) x.fillRect(l + q * c, t + r * c, c * 1.02, c * 1.02);
  }
  for (const [r, q] of [[0, 0], [0, 18], [18, 0]]) { // round corners, not the squares a scanner looks for
    x.beginPath(); x.arc(l + (q + 3.5) * c, t + (r + 3.5) * c, 3 * c, 0, 7); x.lineWidth = c; x.strokeStyle = ink; x.stroke();
    x.beginPath(); x.arc(l + (q + 3.5) * c, t + (r + 3.5) * c, 1.3 * c, 0, 7); x.fill();
  }
}
/** What the phone's camera sees: the computer's screen, coming into the frame. */
const seen = (d) => (x, w, h) => {
  const k = easeOut(part(d, 0.1, 1.2)), s = lerp(0.6, 1, k), cx = w / 2 + (1 - k) * 90, cy = h * 0.44 + (1 - k) * 70;
  x.fillStyle = '#5b6470'; x.fillRect(0, 0, w, h);
  x.fillStyle = '#0B0E13'; x.fillRect(cx - 330 * s, cy - 210 * s, 660 * s, 420 * s);
  ornament(x, cx - 85 * s, cy - 85 * s, 170 * s, '#0B0E13', '#fff');
};
function terminal(x, w, h, t) {
  x.fillStyle = '#1B2430'; x.fillRect(0, 0, w, h);
  x.fillStyle = '#0B0E13'; x.beginPath(); x.roundRect(110, 80, w - 220, h - 160, 26); x.fill();
  ['#FC8181', '#F6AD55', '#68D391'].forEach((c, i) => { x.fillStyle = c; x.beginPath(); x.arc(160 + i * 42, 128, 12, 0, 7); x.fill(); });
  const line = 'npx opencoms', n = Math.floor(line.length * part(t, 9.1, 1.1));
  x.textBaseline = 'alphabetic';
  x.letterSpacing = '0px';
  x.font = '400 64px "Roboto Mono"';
  x.fillStyle = '#7DD3FC'; x.fillText('$', 160, 252);
  x.fillStyle = '#F3F5F8'; x.fillText(line.slice(0, n), 230, 252);
  if (t < 10.5 && (n < line.length ? t > 9.1 || t % 1 < 0.5 : true)) x.fillRect(236 + n * 38.4, 200, 30, 62);
  const k = easeOut(part(t, 10.6, 0.35));
  if (!k) return;
  x.save();
  x.globalAlpha = k;
  ornament(x, 200, 370, 420, '#0B0E13', '#F3F5F8');
  x.font = '400 46px "Roboto Mono"';
  x.fillStyle = '#F3F5F8'; x.fillText('Scan this code with', 730, 540);
  x.fillText('the OpenComs app', 730, 604);
  x.restore();
}

export default {
  id: 'setup', title: 'Set it up', duration: 29, end: 26.8, colors: ['#D9C8FF', '#A98BF5'],
  captions: [
    [0.2, 2.1, 'Set up in a few taps.'], [2.2, 5, 'Pick your agents.'], [5.1, 7.6, 'Start with one.', 'It uses the plan you already have.'], [8.2, 11.6, 'One line on your computer.'],
    [11.9, 15.4, 'Scan the code.'], [15.6, 17.9, 'It checks itself.'], [18, 19.3, 'Connected.'], [19.5, 21, 'You choose what it may do.'], [21.2, 26.9, 'Your watch joins in.', 'Turn, hold, talk.'],
  ],
  sounds: [...[get, pick1, pick2, go, first, plan, done, scan, next, auto, hello].map((t) => [t, 'tap']), [toLaptop - 0.1, 'whoosh'], ...Array.from({ length: 12 }, (_, i) => [9.1 + (i * 1.1) / 12, 'key']), [10.6, 'message'], [toPhone - 0.1, 'whoosh'], [found, 'message'], [linked, 'done'], [hello + 0.5, 'whoosh'], [hello + 0.8, 'buzz'], [hello + 1, 'answer']],
  make() {
    const on = (t, name) => { const s = since(steps, t)[1]; return { t, at: onPhone({ t, ...(typeof s === 'function' ? s(0) : s) }, name), name }; };
    this.moves = [on(get, 'main'), on(pick1, 'claude'), on(pick2, 'chatgpt'), on(go, 'main'), on(first, 'claude'), on(plan, 'plan'), on(done, 'main'), on(scan, 'main'), on(next, 'main'), on(auto, 'main'), on(hello, 'hello')];
  },
  frame(s, t) {
    const k = track([[toLaptop, 0], [toLaptop + 0.8, 1], [toPhone, 1], [toPhone + 0.8, 0]], t), w = track([[21, 0], [22, 1]], t);
    const near = track([[hello + 0.55, 0], [hello + 1.35, 1]], t); // the phone leaves and the watch fills the picture
    s.place(s.phone, { x: -4.3 * w * (s.tall ? 0.75 : 1) , y: -30 * k - 24 * near, rx: -0.05, ry: track([[0, -0.75], [1.5, -0.18], [8, -0.1], [toPhone, 0.7], [toPhone + 1, 0.12], [21, -0.05], [22, 0.16]], t) }, t);
    s.phone.visible = k < 1 && near < 1;
    s.showPhone({ ...screens(steps, t), press: pressed(this.moves, t) });
    if (k > 0) {
      s.place(s.laptop, { x: 60 * (1 - k), y: -8.5, z: s.tall ? -40 : -8, rx: 0.12, ry: track([[toLaptop, -0.8], [toLaptop + 1.2, -0.3], [toPhone, -0.12]], t), still: 1 }, t);
      s.laptop.setScreen((x, a, b) => terminal(x, a, b, t));
    }
    if (w > 0) {
      const buzz = t > hello + 0.8 && t < hello + 1.25 ? Math.sin(t * 150) * 0.03 : 0;
      s.place(s.watch, { x: (s.tall ? 4 : 5.2) * (1 - near) + 14 * (1 - w) + buzz, y: -1.6 * (1 - near), z: 2, rx: -0.05, ry: track([[21, -1], [22.2, -0.22]], t) }, t);
      const said = part(t, hello + 1, 0.35);
      s.showWatch({ t, pages: [said > 0 ? { agent: 'claude', stage: 'reply', from: 'logo', k: said, reply: 'Hello from your phone!' } : { agent: 'claude' }, { agent: 'chatgpt' }, { type: 'settings', version: '0.2.5' }], page: 0 });
    }
    s.touch(this.moves, t, s.phone);
    s.look({ distance: track([[0, 43], [1.6, 34], [2.6, 31], [toLaptop, 31], [toLaptop + 0.9, 74], [toPhone, 66], [toPhone + 0.9, 32], [21, 32], [22.2, 38], [hello + 0.5, 38], [hello + 1.5, 17]], t) });
  },
};
