import { onWatch, pressed, track } from '../stage.js';
import { appear } from '../steps.js';

// A screen the agent put together (ScreenPage.kt). Its "Interactive screens" switch is off at first.
const open = 2.6, line = 4.9, set = 9.2, send = 11, back = 12.2, turns = [6.6, 7.2, 7.8];
const form = (at) => ({ title: 'Dinner', parts: [{ label: 'Guests', value: '4 people' }, { label: 'At', value: `${at} PM` }, { label: 'Table', value: 'Inside' }], buttons: ['Book it'] });
const hour = (t) => { const n = turns.filter((c) => t >= c).length; return [['6:00', 7], ['6:30', 7], ['7:00', 8], ['7:30', 8]][n]; };
const ask = { agent: 'claude', stage: 'reply', reply: 'Shall I book it?', open: 'Dinner' };

export default {
  id: 'screens', title: 'Screens your agent builds', duration: 16.5, end: 14.3, colors: ['#FFB199', '#F07A55'],
  captions: [[0.2, 2.3, 'Your agent builds the screen.'], [2.5, 4.7, 'Open it.'], [4.8, 6.3, 'Tap a line.'], [6.4, 9, 'Turn the dial.'], [9.1, 10.8, 'Set.'], [10.9, 12.1, 'Send it back.'], [12.3, 14.4, 'Booked.']],
  sounds: [[open, 'tap'], [line, 'tap'], ...turns.map((t) => [t, 'tick']), [set, 'tap'], [send, 'tap'], [back + 0.7, 'answer']],
  make() {
    const pages = (screen) => ({ pages: [{ ...ask, screen }] });
    this.moves = [
      { t: open, at: onWatch(pages(), 'open', 0.05), name: 'open' },
      { t: line, at: onWatch(pages(form('6:00')), 'value1', 0.12), name: 'value1' },
      ...turns.map((t, i) => ({ t: t - 0.12, until: t + 0.22, turn: true, base: i * 0.6, by: 0.6 })),
      { t: set, at: onWatch(pages({ turn: { label: 'At', value: '7:30', under: 'PM' } }), 'set', 0.05), name: 'set' },
      { t: send, at: onWatch(pages({ ...form('7:30'), scroll: 1 }), 'send', 0.05), name: 'send' },
    ];
  },
  frame(s, t) {
    const dial = turns.reduce((a, c) => a + 0.6 * appear(t, c - 0.12, 0.34), 0), [value, lit] = hour(t), last = turns.filter((c) => t >= c).pop();
    s.place(s.watch, { rx: -0.06, ry: track([[0, -0.7], [1.6, -0.2], [6, -0.05], [10, 0.12]], t) }, t);
    s.watch.setDial(dial);
    const turning = t > line + 0.15 && t < set + 0.15;
    const screen = t < open + 0.1 ? null : turning ? { turn: { label: 'At', value, under: 'PM', n: 12, lit, bump: last ? 1 - appear(t, last, 0.25) : 0 } } : { ...form(value), scroll: appear(t, set + 0.6, 0.7), shown: appear(t, open + 0.1, 0.24) };
    const page = t < send + 0.2 ? { ...ask, screen }
      : t < back + 0.7 ? { agent: 'claude', stage: 'you', said: 'Guests: 4\nAt: 7:30 PM\nBook it' }
      : { agent: 'claude', stage: 'reply', from: 'you', k: (t - back - 0.7) / 0.35, reply: 'Booked. Four people, 7:30, inside.' };
    s.showWatch({ t, pages: [page, { agent: 'chatgpt' }, { agent: 'grok' }, { agent: 'openclaw' }], page: 0, press: pressed(this.moves, t) });
    s.touch(this.moves, t, s.watch, dial);
    s.look({ distance: track([[0, 23], [1.8, 16], [6, 14], [12, 14], [14, 15]], t) });
  },
};
