// Claude does a chore on the computer and asks before it changes anything.
import { INK, WHT, YEL, beside, out, part, rings, stand, talk, words, page } from '../story.js';
const Q = 'Sort my Downloads folder.', A = 'Done. Your pictures and PDFs have their own folders now.', TAP = 9.5;
const ASK = { from: 'Claude', title: 'Run a command', about: 'Sort Downloads by type', text: 'cd ~/Downloads\nmkdir Pictures PDFs\nmv *.jpg *.png Pictures\nmv *.pdf PDFs' };
export default {
  id: 'claude', dur: 20, end: 18, color: '#D9684A', maker: 'Anthropic',
  look: { model: 'classic', metal: 'silver', band: '#20252D' },
  sounds: [[0, 'whoosh'], [2.4, 'press'], [4.6, 'release'], [6, 'buzz'], [6.35, 'buzz'], [7.4, 'scroll'], [TAP, 'press'], [TAP + .1, 'chord'], [14, 'whoosh'], [16, 'whoosh']],
  voices: [['claude-ask', 2.7], ['claude-reply', 11]],
  draw(t, S, D) {
    const ok = t >= TAP + .08, buzz = (t > 6 && t < 6.25) || (t > 6.35 && t < 6.6) ? 1 : 0;
    if (t < 2.4) S.fill(this.color); else if (!ok) S.flood(this.color, INK, part(t, 2.4, .5)); else if (t < 16) S.flood(INK, '#2FB56F', part(t, TAP + .08, .5)); else S.flood('#2FB56F', this.color, part(t, 16, .5));
    S.glow(S.cx, S.cy, S.d * 1.15, t < 2.4 || ok ? '#FFFFFF30' : '#6B3A2BFF');
    rings(S, t, 2.6, 4.6, '#EC7F62'); rings(S, t, 11, 13.9, WHT);
    if (buzz) for (const s of [0, Math.PI]) for (let i = 0; i < 3; i++) { S.g.strokeStyle = YEL; S.g.lineWidth = 11; S.g.lineCap = 'round'; S.g.beginPath(); S.g.arc(S.cx, S.cy, S.d * (.6 + i * .055), s - .3, s + .3); S.g.stroke(); }
    stand(t, S, D, { hold: [[2.4, 4.6], [TAP, TAP + .15]], phone: [14, 15.95], tilt: -.05, shake: buzz });
    const scroll = out(part(t, 7.4, 1)); D.watch.dial(scroll * 1.5);
    const s = t >= 16 ? page('claude') : talk(t, { agent: 'claude', q: Q, a: A, press: 2.4, ask: 2.7, asked: 4.2, let: 4.6, answer: 10.9 });
    if (t >= 5.95 && t < TAP + .7) Object.assign(s, { ask: { ...ASK, scroll, shown: part(t, 5.95, .25) * (1 - part(t, TAP + .4, .3)) }, press: { allow: part(t, TAP - .06, .08) * (1 - part(t, TAP + .2, .2)) } });
    D.watch.screen(s);
    D.watch.tap(t, [.58, .84], 2.4, 4.6); D.watch.tap(t, 'allow', TAP, TAP + .15);
    D.phone.screen({ screen: 'home', agent: 'claude', t, chat: [{ me: true, text: Q, watch: true, shown: 1 }, { text: A, shown: part(t, 14.6, .3) }] });
    return () => {
      words(S, [['Claude does', -.8, { out: 2.15 }], ['the work.', -.6, { out: 2.15 }]], t);
      words(S, [['Tell it what', 2.5, { out: 5.7 }], ['you need.', 2.7, { out: 5.7, col: '#EC7F62' }]], t);
      words(S, [['It can ask', 6, { out: TAP - .15 }], ['before it acts.', 6.2, { out: TAP - .15, col: YEL }]], t);
      words(S, [['You say yes.', TAP + .1, { out: 13.8 }], ['It gets done.', TAP + .6, { out: 13.8, col: INK }]], t);
      words(S, [["It's on your", 14.1, { out: 15.8 }], ['phone, too.', 14.3, { out: 15.8, col: INK }]], t, beside(S));
      words(S, [['Uses your', 16.1], ['Claude plan.', 16.3, { col: INK }], ['Pro, Max or Team, through Claude Code', 16.6, { size: .36, weight: 600 }]], t);
      if (ok) S.confetti(S.cx, S.cy, t, TAP + .08, 60, [WHT, YEL, INK], S.d * 1.7, 3);
    };
  },
};
