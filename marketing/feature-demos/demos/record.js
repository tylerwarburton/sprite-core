import { onWatch, pressed, track } from '../stage.js';
import { appear, dialed, strokes, ticks } from '../steps.js';

const turns = [[0, 0], [1.9, 1], [2.65, 2]];
const start = 4.1, star = 6.3, stop = 8.4, sure = 9.5, sent = 11.2;
const pages = [{ agent: 'claude' }, { agent: 'chatgpt' }, { type: 'recorder' }, { type: 'settings', version: '0.2.5' }];
const saved = {
  screen: 'recording', title: 'Garden plan with Sam', detail: 'Today · 24 min', people: ['You', 'Sam'], stars: 1, length: 1452,
  lines: [
    { who: 'Sam', at: 12, time: '2:03 PM', text: 'Let’s put the tomatoes by the south wall. They get sun all day there.' },
    { who: 'You', at: 21, time: '2:03 PM', star: true, text: 'Good. I’ll pick up the wood for the beds on Friday.' },
    { who: 'Sam', at: 30, time: '2:03 PM', text: 'Then I’ll bring the soil on Saturday morning.' },
  ],
};

export default {
  id: 'record', title: 'Record a conversation', tag: 'Experimental', duration: 18.5, end: 16.3, colors: ['#FFB3A0', '#F4705C'],
  captions: [[0.2, 1.8, 'Keep what was said.'], [1.9, 3.9, 'Turn to Record.'], [4, 6, 'Tap.'], [6.2, 8.2, 'Mark the good part.'], [8.3, 10.6, 'Stop.'], [10.75, 16.4, 'Read it on your phone.', 'Who said what, and your marks.']],
  sounds: [...ticks(turns), [start, 'tap'], [star, 'star'], [stop, 'tap'], [sure, 'tap'], [sent, 'whoosh'], [sent + 0.7, 'done']],
  make() {
    const rec = { seconds: 1, marks: 0 };
    this.moves = [
      ...strokes(turns),
      { t: start, at: onWatch({ pages, page: 2 }, 'record', 0.05), name: 'record' },
      { t: star, at: onWatch({ recording: rec }, 'highlight'), name: 'highlight' },
      { t: stop, at: onWatch({ recording: rec }, 'stop', 0.04), name: 'stop' },
      { t: sure, at: onWatch({ recording: { ...rec, stopping: true } }, 'stopNow'), name: 'stopNow' },
    ];
  },
  frame(s, t) {
    const { page, dial } = dialed(turns, t), away = track([[sent - 0.1, 0], [sent + 0.8, 1]], t);
    s.place(s.watch, { y: -13 * away, z: -4 * away, rx: -0.06, ry: track([[0, 0.6], [1.4, 0.15], [4, -0.1], [9, -0.2]], t) }, t);
    s.watch.visible = away < 1;
    s.watch.setDial(dial);
    // the clock jumps ahead twice, so 24 minutes fit in five seconds
    const seconds = t < 5.6 ? t - start : t < stop - 0.5 ? 743 + t : 1444 + t - stop + 0.5;
    const on = t > start + 0.3 && t < sure + 0.25;
    s.showWatch({
      t, pages: t > sure ? [...pages.slice(0, 2), { type: 'recorder', note: t < 10.6 ? 'Sending to phone…' : 'On your phone' }, pages[3]] : pages, page, press: pressed(this.moves, t),
      recording: on ? { seconds: Math.max(0, seconds), marks: t > star + 0.05 ? 1 : 0, stopping: t > stop + 0.25 } : null,
    });
    if (away > 0) {
      s.place(s.phone, { x: 9 * (1 - away), rx: -0.05, ry: track([[sent, -0.8], [sent + 1.3, -0.2], [16, -0.08]], t) }, t);
      s.showPhone({ t, ...saved, press: {}, lines: saved.lines.map((l, i) => ({ ...l, shown: appear(t, sent + 0.8 + i * 0.35) })) });
    }
    s.touch(this.moves, t, s.watch, dial);
    s.look({ distance: track([[0, 23], [1.6, 17], [4, 15], [sent - 0.1, 15], [sent + 0.9, 38], [sent + 2.4, 25], [16, 23]], t), y: track([[sent + 0.9, 0], [sent + 2.4, 2.2]], t) });
  },
};
