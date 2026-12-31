import { onPhone, onWatch, pressed, track } from '../stage.js';
import { dialed, strokes, ticks } from '../steps.js';

const [OLD, NEW] = ['0.2.4', '0.2.5'];
const tap = 2.3, ready = 4.9, done = 5.8, swap = 6.9, tap2 = 10.1, ready2 = 11.6, done2 = 12.4;
const turns = [[0, 0], [8.1, 1], [8.85, 2]];
const updates = (t) => {
  const p = t > done;
  return {
    screen: 'updates',
    parts: [
      { icon: 'phoneSmall', name: 'Phone', detail: `Version ${p ? NEW : OLD}`, note: p ? null : `${NEW} is ready`, state: p ? 'good' : 'update' },
      { icon: 'watch', name: 'Watch', detail: `Version ${OLD}`, note: `${NEW} is ready`, state: 'update' },
      { icon: 'computer', name: 'Computer', detail: 'Version 0.1.9', state: 'good' },
    ],
    ...(t < tap + 0.2 ? { button: 'Update phone' } : t < ready ? { loading: track([[tap + 0.2, 0], [ready - 0.2, 1]], t) } : p ? {} : { button: 'Installing…' }),
  };
};
const settings = (t) => ({
  type: 'settings', version: t > done2 ? NEW : OLD, busy: t > tap2 + 0.2,
  offer: t > done2 ? null : t < tap2 + 0.2 ? `Update to ${NEW}` : t < ready2 ? `Downloading ${Math.round(100 * track([[tap2 + 0.2, 0], [ready2 - 0.1, 1]], t))}%` : 'Installing…',
});

export default {
  id: 'update', title: 'Update with one tap', duration: 16.2, end: 14, colors: ['#A9D8FF', '#5AAEF5'],
  captions: [[0.2, 2.1, 'Updates take one tap.'], [2.2, 5.7, 'Tap.'], [5.8, 7.4, 'Phone: done.'], [7.6, 9.6, 'Same on the watch.'], [9.7, 12.3, 'Tap.'], [12.4, 14.1, 'All up to date.']],
  sounds: [[tap, 'tap'], [done, 'done'], [swap, 'whoosh'], ...ticks(turns), [tap2, 'tap'], [done2, 'done']],
  make() {
    this.moves = [
      { on: 'phone', t: tap, at: onPhone(updates(0), 'main'), name: 'main' },
      ...strokes(turns, 'watch'),
      { on: 'watch', t: tap2, at: onWatch({ pages: [settings(0)] }, 'update'), name: 'update' },
    ];
  },
  frame(s, t) {
    const k = track([[swap, 0], [swap + 0.9, 1]], t), { page, dial } = dialed(turns, t), press = pressed(this.moves, t);
    s.place(s.phone, { y: -17 * k, z: -4 * k, rx: -0.05, ry: track([[0, -0.7], [1.5, -0.2], [swap, -0.1], [swap + 0.9, 0.6]], t) }, t);
    s.phone.visible = k < 1;
    s.showPhone({ t, ...updates(t), press });
    if (k > 0) {
      s.place(s.watch, { x: 9 * (1 - k), rx: -0.06, ry: track([[swap, -0.8], [swap + 1.2, -0.18], [13, 0.05]], t) }, t);
      s.watch.setDial(dial);
      s.showWatch({ t, pages: [{ agent: 'claude' }, { agent: 'chatgpt' }, settings(t)], page, press });
    }
    s.touch(this.moves, t, s.phone, dial);
    s.look({ distance: track([[0, 42], [1.6, 34], [4.8, 33], [6.2, 25], [swap, 25], [swap + 1, 16], [14, 13.5]], t), y: track([[4.8, 0], [6.2, 2.6], [swap, 2.6], [swap + 0.9, 0]], t) });
  },
};
