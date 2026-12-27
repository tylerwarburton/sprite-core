// Hands full in the kitchen: a short answer on the watch, all of it on the phone.
import { INK, WHT, YEL, beside, page, part, rings, stand, talk, words } from '../story.js';
const Q = 'What can I cook with eggs, rice and spinach?', A = 'Egg fried rice. Fry the rice, stir in the eggs, and add the spinach last.', TAP = 11.2;
const ALL = 'Egg fried rice.\n\n1. Fry two cups of cold rice in a little oil until it’s hot.\n2. Push it aside and scramble two eggs next to it.\n3. Mix, then add a big handful of spinach.\n4. Finish with soy sauce.\n\nAbout 10 minutes. Leftover rice works best.';
export default {
  id: 'chatgpt', dur: 20, end: 18, color: '#0E8F6E', maker: 'OpenAI',
  look: { model: 'slim', metal: 'graphite', band: '#E4E7EC' },
  sounds: [[0, 'whoosh'], [2.4, 'press'], [5.5, 'release'], [6.3, 'chord'], [TAP, 'press'], [TAP + .4, 'whoosh'], [16, 'whoosh']],
  voices: [['chatgpt-ask', 2.75], ['chatgpt-reply', 6.4]],
  draw(t, S, D) {
    if (t < 6.3) S.flood(this.color, INK, part(t, 2.4, .5)); else if (t < 16) S.flood(INK, '#FFCA25', part(t, 6.3, .5)); else S.flood('#FFCA25', this.color, part(t, 16, .5));
    S.glow(S.cx, S.cy, S.d * 1.15, t < 2.4 || t > 6.3 ? '#FFFFFF38' : '#0B4A3AFF');
    rings(S, t, 2.6, 5.5, '#2BC59B'); rings(S, t, 6.4, 10.7, INK);
    stand(t, S, D, { hold: [[2.4, 5.5], [TAP, TAP + .15]], phone: [TAP + .4, 15.95], tilt: .05 });
    const s = t >= 16 ? page('chatgpt') : talk(t, { agent: 'chatgpt', q: Q, a: A, press: 2.4, ask: 2.75, asked: 5.1, let: 5.5, answer: 6.25, more: true });
    s.press = { phone: part(t, TAP - .06, .08) * (1 - part(t, TAP + .2, .2)) };
    D.watch.screen(s);
    D.watch.tap(t, [.58, .84], 2.4, 5.5); D.watch.tap(t, 'phone', TAP, TAP + .15);
    D.phone.screen({ screen: 'home', agent: 'chatgpt', t, chat: [{ me: true, text: Q, watch: true }, { text: ALL, shown: part(t, TAP + .9, .3) }] });
    return () => {
      words(S, [['Hands full?', -.8, { out: 2.15 }], ['Ask ChatGPT.', -.6, { out: 2.15 }]], t);
      words(S, [['Hold the watch', 2.5, { out: 6 }], ['and ask.', 2.7, { out: 6, col: '#2BC59B' }]], t);
      words(S, [['Hear the', 6.4, { out: TAP - .1, col: INK }], ['short answer.', 6.6, { out: TAP - .1, col: INK }]], t);
      words(S, [['See all of it', TAP + .5, { out: 15.8, col: INK }], ['on your phone.', TAP + .7, { out: 15.8, col: INK }]], t, beside(S));
      words(S, [['Uses your', 16.1], ['ChatGPT plan.', 16.3, { col: YEL }], ['Plus or Pro', 16.6, { size: .36, weight: 600 }]], t);
    };
  },
};
