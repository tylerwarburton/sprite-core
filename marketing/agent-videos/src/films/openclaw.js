// OpenClaw runs at home and writes first. The person answers with one tap on the wrist.
import { INK, WHT, YEL, beside, page, part, rings, stand, words } from '../story.js';
const FIRST = 'The backup is done, but the video folder is too big. Should I split it?', Q = 'Yes', TAP = 8.6, A = "Done. It's in two parts, and both are saved.";
export default {
  id: 'openclaw', dur: 20, end: 18, color: '#C9343B',
  look: { model: 'classic', metal: 'graphite', band: '#7A1F24' },
  sounds: [[0, 'whoosh'], [1.9, 'buzz'], [2.25, 'buzz'], [3.7, 'press'], [3.85, 'pop'], [TAP, 'press'], [10.9, 'chord'], [13.6, 'whoosh'], [16, 'whoosh']],
  voices: [['openclaw-first', 4.1], ['openclaw-reply', 11]],
  draw(t, S, D) {
    if (t < 10.9) S.flood(this.color, INK, part(t, 3.8, .5)); else if (t < 16) S.flood(INK, '#5CC3F5', part(t, 10.9, .5)); else S.flood('#5CC3F5', this.color, part(t, 16, .5));
    S.glow(S.cx, S.cy, S.d * 1.15, t < 3.8 || t > 10.9 ? '#FFFFFF30' : '#6B1F24FF');
    const buzz = (t > 1.9 && t < 2.15) || (t > 2.25 && t < 2.5) ? 1 : 0;
    if (buzz) for (const s of [0, Math.PI]) for (let i = 0; i < 3; i++) { S.g.strokeStyle = WHT; S.g.lineWidth = 11; S.g.lineCap = 'round'; S.g.beginPath(); S.g.arc(S.cx, S.cy, S.d * (.6 + i * .055), s - .3, s + .3); S.g.stroke(); }
    rings(S, t, 4.1, 7.75, '#FF7A7A'); rings(S, t, 11, 13.2, WHT);
    stand(t, S, D, { hold: [[3.7, 3.85], [TAP, TAP + .15]], phone: [13.6, 15.95], tilt: .05, shake: buzz });
    const inbox = { pages: [{ type: 'messages', from: [{ agent: 'openclaw', count: 1, shown: part(t, 1.9, .3) }] }, { agent: 'claude' }, { agent: 'chatgpt' }, { agent: 'grok' }, { agent: 'openclaw' }], page: 0, press: { openclaw: part(t, 3.64, .08) } };
    D.watch.screen(t < 1.9 ? { asleep: { time: '6:12 PM' } } : t < 3.85 ? inbox : t >= 16 ? page('openclaw') : t < TAP + .2 ? page('openclaw', { stage: 'reply', from: 'logo', k: part(t, 3.85, .35), reply: FIRST, choices: ['Yes', 'No'], later: true }, { press: { yes: part(t, TAP - .06, .08) * (1 - part(t, TAP + .1, .1)) } }) : t < 10.9 ? page('openclaw', { stage: 'you', from: 'reply', k: part(t, TAP + .2, .35), said: Q, reply: FIRST }, { t }) : page('openclaw', { stage: 'reply', from: 'you', k: part(t, 10.9, .35), said: Q, reply: A }));
    D.watch.tap(t, 'openclaw', 3.7, 3.85); D.watch.tap(t, 'yes', TAP, TAP + .15);
    D.phone.screen({ screen: 'home', agent: 'openclaw', t, chat: [{ text: FIRST }, { me: true, text: Q, watch: true, shown: part(t, 14, .25) }, { text: A, shown: part(t, 14.35, .25) }] });
    return () => {
      words(S, [['OpenClaw can', -.8, { out: 3.6 }], ['text you first.', -.6, { out: 3.6 }]], t);
      words(S, [['It has a question.', 4, { out: 8.1 }], ['You have a watch.', 5.6, { out: 8.1, col: '#FF7A7A' }]], t);
      words(S, [['One tap.', 8.2, { out: 10.7 }], ['Yes.', TAP + .15, { out: 10.7, col: YEL }]], t);
      words(S, [['Back to', 11, { out: 13.4, col: INK }], ['your day.', 11.2, { out: 13.4, col: WHT }]], t);
      words(S, [['In one app with', 13.7, { out: 15.8, col: INK }], ['your other agents.', 13.9, { out: 15.8 }]], t, beside(S));
      words(S, [['Your agent.', 16.1], ['Your machine.', 16.3, { col: YEL }], ['OpenClaw on your computer or your server', 16.6, { size: .36, weight: 600 }]], t);
    };
  },
};
