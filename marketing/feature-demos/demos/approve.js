import { onWatch, pressed, track } from '../stage.js';
import { appear } from '../steps.js';

const mail = { kind: 'openclaw', name: 'Mail' };
const ask = { from: 'Mail', title: 'Send an email', to: 'sam@example.com', text: 'Hi Sam, are we still on for Saturday at 9? I’ll bring the coffee if you bring the map. Let’s meet at the bridge and be back for lunch.' };
const scroll = [[0, 0], [4.3, 0], [5.2, 0.45], [5.9, 0.45], [6.8, 1]];
const allow = 8.5;

export default {
  id: 'approve', title: 'Approve a request', duration: 14, end: 11.8, colors: ['#A5E6A0', '#56C271'],
  captions: [[0.2, 1.9, 'Your agent wants to send an email.'], [2, 4.2, 'Your watch asks you.'], [4.3, 7.6, 'Read it.', 'Turn the dial to see the rest.'], [7.7, 9.5, 'Allow or deny.'], [9.6, 11.9, 'Done.']],
  sounds: [[2, 'buzz'], [4.45, 'tick'], [4.7, 'tick'], [4.95, 'tick'], [6.05, 'tick'], [6.3, 'tick'], [6.55, 'tick'], [allow, 'tap'], [9.6, 'done']],
  make() {
    const at = onWatch({ pages: [{ agent: mail }], ask: { ...ask, scroll: 1 } }, 'allow');
    this.moves = [{ t: 4.3, until: 5.2, turn: true, base: 0, by: 0.675 }, { t: 5.9, until: 6.8, turn: true, base: 0.675, by: 0.825 }, { t: allow, at, name: 'allow' }];
  },
  frame(s, t) {
    const at = track(scroll, t), dial = at * 1.5, buzz = t > 2 && t < 2.5 ? Math.sin(t * 150) * 0.03 : 0;
    s.place(s.watch, { x: buzz, rx: -0.06, ry: track([[0, -0.7], [1.6, -0.25], [4, -0.12], [9, 0.05]], t) }, t);
    s.watch.setDial(dial);
    const shown = appear(t, 2, 0.25) * (1 - appear(t, 9.6, 0.3));
    s.showWatch({ t, pages: [{ agent: mail }], ask: shown > 0 ? { ...ask, scroll: at, shown, note: t > allow + 0.25 ? 'Sending…' : null } : null, press: pressed(this.moves, t) });
    s.touch(this.moves, t, s.watch, dial);
    s.look({ distance: track([[0, 23], [1.8, 18], [3.4, 14.5], [9, 14], [11, 16]], t) });
  },
};
