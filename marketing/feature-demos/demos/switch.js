import { track } from '../stage.js';
import { dialed, strokes, ticks } from '../steps.js';

const turns = [[0, 0], [2.6, 1], [3.7, 2], [4.8, 3], [7.4, 2], [8.15, 1], [8.9, 0]];
const names = ['Claude', 'ChatGPT', 'Grok', 'OpenClaw'];
const moves = strokes(turns);

export default {
  id: 'switch', title: 'Switch agents with the dial', duration: 13, end: 10.8, colors: ['#8FE3D0', '#3CBFA6'],
  captions: [[0.2, 2.5, 'All your agents on one watch.'], [2.6, 3.65, names[1]], [3.7, 4.75, names[2]], [4.8, 7.2, names[3]], [7.4, 10.9, 'Turn. Talk.']],
  sounds: ticks(turns),
  frame(s, t) {
    const { page, dial } = dialed(turns, t);
    s.place(s.watch, { rx: -0.08, ry: track([[0, 0.7], [1.6, 0.2], [5.5, -0.15], [9, -0.25]], t) }, t);
    s.watch.setDial(dial);
    s.showWatch({ t, pages: [{ agent: 'claude' }, { agent: 'chatgpt' }, { agent: 'grok' }, { agent: 'openclaw' }, { type: 'settings', version: '0.2.5' }], page });
    s.touch(moves, t, s.watch, dial);
    s.look({ distance: track([[0, 23], [2, 17], [9, 16], [11, 15]], t) });
  },
};
