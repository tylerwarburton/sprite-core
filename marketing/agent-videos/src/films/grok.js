// Two questions in a row, under the stars. The numbers are right: 384,000 km, and 160 days at 100 km/h.
import { INK, WHT, YEL, beside, clamp, page, part, rings, stand, talk, words } from '../story.js';
import { rnd } from '../../../short-videos/src/stage.js';
const Q1 = 'How far away is the Moon?', A1 = 'About 384,000 kilometers.', Q2 = 'How long would it take to drive there?', A2 = 'At highway speed, about five months, without a break.';
const NIGHT = '#0A0E1F', ICE = '#A9C6FF';
function sky(S, t) {
  S.fill(NIGHT); S.glow(S.cx, S.cy, S.d * 1.3, '#2B3D7CFF');
  const { g, W, H } = S;
  for (let i = 0; i < 130; i++) { const z = .3 + rnd(i + 9), x = ((rnd(i) * W * 1.1 - t * 14 * z) % (W * 1.1) + W * 1.1) % (W * 1.1); S.disc(x, rnd(i + 400) * H, z * 2.4, WHT, .25 + .55 * Math.abs(Math.sin(t * (.6 + z) + i))); }
  const r = S.name === 'wide' ? 120 : 105, x = S.name === 'wide' ? W * .43 : W * .86, y = S.name === 'tall' ? H * .37 : H * .15; // the Moon
  if (S.name === 'square') return;
  S.disc(x, y, r, '#E6E8EE'); for (const [a, b, q] of [[-.35, -.3, .22], [.3, .1, .28], [-.2, .42, .17], [.12, -.52, .12], [-.62, .12, .1]]) S.disc(x + a * r, y + b * r, q * r, '#C9CDD8'); g.globalAlpha = 1;
}
export default {
  id: 'grok', dur: 20, end: 18, color: '#4A5568', maker: 'xAI',
  look: { model: 'pebble', metal: 'black', band: '#3E5BA9' },
  sounds: [[0, 'whoosh'], [2.4, 'press'], [4.3, 'release'], [5, 'chord'], [8, 'press'], [10.4, 'release'], [11.1, 'chord'], [14, 'whoosh'], [16, 'whoosh']],
  voices: [['grok-ask1', 2.7], ['grok-reply1', 5.1], ['grok-ask2', 8.3], ['grok-reply2', 11.2]],
  draw(t, S, D) {
    if (t < 16.6) sky(S, t); if (t >= 16) { const k = part(t, 16, .5); if (k >= 1) S.fill(this.color); else S.disc(S.cx, S.cy, S.R * 1.75 * k, this.color); }
    rings(S, t, 2.6, 4.3, ICE); rings(S, t, 5.1, 7.5, WHT); rings(S, t, 8.2, 10.4, ICE); rings(S, t, 11.2, 13.8, WHT);
    stand(t, S, D, { hold: [[2.4, 4.3], [8, 10.4]], phone: [14, 15.95], tilt: -.1 });
    D.watch.screen(t >= 16 ? page('grok') : t < 7.6 ? talk(t, { agent: 'grok', q: Q1, a: A1, press: 2.4, ask: 2.7, asked: 4.1, let: 4.3, answer: 5 }) : talk(t, { agent: 'grok', q: Q2, a: A2, press: 8, ask: 8.3, asked: 10.15, let: 10.4, answer: 11.1, after: A1 }));
    D.watch.tap(t, [.58, .84], 2.4, 4.3); D.watch.tap(t, [.58, .84], 8, 10.4);
    D.phone.screen({ screen: 'home', agent: 'grok', t, chat: [{ me: true, text: Q1, watch: true }, { text: A1 }, { me: true, text: Q2, watch: true, shown: part(t, 14.4, .25) }, { text: A2, shown: clamp(part(t, 14.7, .25)) }] });
    return () => {
      words(S, [['Got a question', -.8, { out: 2.15 }], ['for Grok?', -.6, { out: 2.15, col: ICE }]], t);
      words(S, [['Hold. Ask.', 2.5, { out: 4.8 }], ['Let go.', 4.3, { out: 4.8, col: ICE }]], t);
      words(S, [['It answers', 5.1, { out: 7.8 }], ['out loud.', 5.3, { out: 7.8, col: ICE }]], t);
      words(S, [['Then ask', 8.1, { out: 13.8 }], ['the next one.', 8.3, { out: 13.8, col: ICE }]], t);
      words(S, [['The chat is on', 14.1, { out: 15.8 }], ['your phone, too.', 14.3, { out: 15.8, col: ICE }]], t, beside(S));
      words(S, [['Uses your', 16.1], ['Grok plan.', 16.3, { col: YEL }], ['X, SuperGrok or Cursor', 16.6, { size: .36, weight: 600 }]], t);
    };
  },
};
