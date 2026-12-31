// A job for Codex that takes a while. The person walks off, and the answer waits on the watch.
import { INK, WHT, YEL, beside, ease, page, part, rings, stand, talk, words } from '../story.js';
const Q = 'Fix the failing login test.', A = 'Fixed. The test expected the old error text. All 48 tests pass.', PAGES = ['claude', 'chatgpt', 'grok', 'codex'];
export default {
  id: 'codex', dur: 20, end: 18, color: '#3E6FE0', maker: 'OpenAI',
  look: { model: 'pebble', metal: 'silver', band: '#20252D' },
  sounds: [[0, 'whoosh'], [2.4, 'press'], [4.6, 'release'], [6, 'whoosh'], [8.6, 'buzz'], [8.95, 'buzz'], [9.9, 'press'], [10.05, 'chord'], [14, 'whoosh'], [16, 'whoosh']],
  voices: [['codex-ask', 2.7], ['codex-reply', 10.2]],
  draw(t, S, D) {
    const buzz = (t > 8.6 && t < 8.85) || (t > 8.95 && t < 9.2) ? 1 : 0;
    if (t < 6) S.flood(this.color, INK, part(t, 2.4, .5)); else if (t < 10.05) S.flood(INK, '#EC7F62', part(t, 6, .6)); else if (t < 16) S.flood('#EC7F62', '#2FB56F', part(t, 10.05, .5)); else S.flood('#2FB56F', this.color, part(t, 16, .5));
    S.glow(S.cx, S.cy, S.d * 1.15, t < 2.4 || t > 6 ? '#FFFFFF38' : '#27458CFF');
    rings(S, t, 2.6, 4.6, '#8FB1FF'); rings(S, t, 10.2, 13.8, WHT);
    if (buzz) for (const s of [0, Math.PI]) for (let i = 0; i < 3; i++) { S.g.strokeStyle = WHT; S.g.lineWidth = 11; S.g.lineCap = 'round'; S.g.beginPath(); S.g.arc(S.cx, S.cy, S.d * (.6 + i * .055), s - .3, s + .3); S.g.stroke(); }
    stand(t, S, D, { hold: [[2.4, 4.6], [9.9, 10.05]], phone: [14, 15.95], shake: buzz });
    const inbox = { pages: [{ type: 'messages', from: [{ agent: 'codex', count: 1, shown: part(t, 8.6, .3) }] }, ...PAGES.map(agent => ({ agent }))], page: 0, press: { codex: part(t, 9.84, .08) } };
    D.watch.screen(t >= 16 ? page('codex') : t < 4.9 ? talk(t, { agent: 'codex', q: Q, a: A, press: 2.4, ask: 2.7, asked: 4.1, let: 4.6, answer: 99 }) : t < 6 ? page('codex', { stage: 'you', said: Q, job: { done: ease(part(t, 5.3, .5)), total: 4 } }, { t }) : t < 8.6 ? { asleep: { agent: 'codex', note: 'Thinking…', time: `2:${10 + Math.floor(part(t, 6.2, 2.2) * 28)} PM` } } : t < 10.05 ? inbox : page('codex', { stage: 'reply', from: 'logo', k: part(t, 10.05, .35), reply: A }));
    D.watch.tap(t, [.58, .84], 2.4, 4.6); D.watch.tap(t, 'codex', 9.9, 10.05);
    D.phone.screen({ screen: 'home', agent: 'codex', agents: PAGES, t, chat: [{ me: true, text: Q, watch: true }, { text: A, shown: part(t, 14.6, .3) }] });
    return () => {
      words(S, [['Codex fixes it.', -.8, { out: 2.15 }], ['You take a walk.', -.6, { out: 2.15 }]], t);
      words(S, [['Tell it what', 2.5, { out: 5.8 }], ["isn't working.", 2.7, { out: 5.8, col: '#8FB1FF' }]], t);
      words(S, [['It works on it.', 6.1, { out: 8.45 }], ["You don't wait.", 6.3, { out: 8.45, col: INK }]], t);
      words(S, [['Your watch buzzes', 8.65, { out: 13.8 }], ["when it's done.", 8.85, { out: 13.8, col: INK }]], t);
      words(S, [["It's on your", 14.1, { out: 15.8 }], ['phone, too.', 14.3, { out: 15.8, col: INK }]], t, beside(S));
      words(S, [['Uses your', 16.1], ['ChatGPT plan.', 16.3, { col: YEL }], ['Plus or Pro, through Codex on your computer', 16.6, { size: .36, weight: 600 }]], t);
    };
  },
};
