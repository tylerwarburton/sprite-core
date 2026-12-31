import { track } from '../stage.js';
import { talkSounds, talking } from '../steps.js';

const ask = {
  agent: 'claude', down: 2.1, up: 5.5, answer: 7.4,
  said: "What's left on my calendar today?",
  reply: 'Two things left today: a dentist visit at 3, and dinner with Sam at 7.',
};
const moves = [{ t: ask.down, until: ask.up, at: [0.68, 0.76] }];

export default {
  id: 'talk', title: 'Talk to an agent', duration: 14, end: 11.8, colors: ['#FFD95A', '#FFB82E'],
  captions: [[0.2, 2.2, 'Talk to your agent from your wrist.'], [2.3, 3.3, 'Hold.'], [3.4, 5.4, 'Ask.'], [5.55, 7.3, 'Let go.'], [7.45, 11.9, 'There’s your answer.']],
  sounds: talkSounds(ask),
  frame(s, t) {
    s.place(s.watch, { rx: -0.06, ry: track([[0, -0.75], [1.5, -0.28], [7, -0.18], [9, 0.05]], t) }, t);
    s.showWatch({ t, pages: [talking(t, ask), { agent: 'chatgpt' }, { agent: 'grok' }, { agent: 'openclaw' }, { type: 'settings', version: '0.2.5' }], page: 0 });
    s.touch(moves, t, s.watch);
    s.look({ distance: track([[0, 24], [1.8, 18], [5.6, 17], [8.2, 13.5], [12, 13]], t) });
  },
};
