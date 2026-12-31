import { onWatch, pressed, track } from '../stage.js';
import { appear } from '../steps.js';

const from = [{ agent: 'claude', count: 1 }, { agent: 'grok', count: 2 }, { agent: 'openclaw', count: 1 }];
const come = [0.9, 2.2, 2.8], tap = 5.6;

export default {
  id: 'messages', title: 'Messages your agents left', duration: 14, end: 11.8, colors: ['#FFC6E3', '#F587BE'],
  captions: [[0.2, 1.8, 'Your agents reach you, too.'], [1.9, 5.3, 'See who left something.'], [5.5, 6.8, 'Tap one.'], [6.9, 11.9, 'It tells you.', 'Hold to answer.']],
  sounds: [...come.map((t) => [t, 'message']), [tap, 'tap'], [tap + 0.9, 'answer']],
  make() { this.moves = [{ t: tap, at: onWatch({ pages: [{ type: 'messages', from }] }, 'claude', 0.03), name: 'claude' }]; },
  frame(s, t) {
    s.place(s.watch, { rx: -0.06, ry: track([[0, 0.7], [1.6, 0.2], [6, -0.05], [9, -0.15]], t) }, t);
    const said = tap + 0.9, there = from.map((m, i) => ({ ...m, shown: appear(t, come[i]) })).filter((m) => m.shown > 0);
    const page = track([[tap + 0.2, 0], [tap + 0.5, 1]], t);
    s.showWatch({
      t, page, press: pressed(this.moves, t), count: page === 1 ? 3 : null,
      pages: [{ type: 'messages', from: there }, t < said ? { agent: 'claude' } : { agent: 'claude', stage: 'reply', from: 'logo', k: (t - said) / 0.35, reply: 'Your trip notes are ready. I left a packing list, too.' }, { agent: 'grok' }, { agent: 'openclaw' }],
    });
    s.touch(this.moves, t, s.watch);
    s.look({ distance: track([[0, 23], [1.8, 16], [6, 15], [9, 13.5]], t) });
  },
};
