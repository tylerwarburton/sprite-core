// Agents that have not answered from a real account or install yet. One plain story for all of them, ready to make.
// They are left out of "all". When one has really answered: set works in works-with/list.json, add its logo if there is none, and take it out of HELD.
import { INK, WHT, YEL, beside, page, part, rings, stand, talk, words } from '../story.js';
const Q = 'Give me a name for a brown puppy.', A = 'How about Biscuit? Short, warm, and easy to call across a park.';

const story = ({ id, color, hook, plan, maker, look }) => ({
  id, color, maker, look, held: true, dur: 16, end: 14,
  sounds: [[0, 'whoosh'], [2.4, 'press'], [4.9, 'release'], [5.8, 'chord'], [10, 'whoosh'], [12, 'whoosh']],
  voices: [['held-ask', 2.75], ['held-reply', 5.9]],
  draw(t, S, D) {
    if (t < 5.8) S.flood(color, INK, part(t, 2.4, .5)); else if (t < 12) S.flood(INK, '#5CC3F5', part(t, 5.8, .5)); else S.flood('#5CC3F5', color, part(t, 12, .5));
    S.glow(S.cx, S.cy, S.d * 1.15, t < 2.4 || t > 5.8 ? '#FFFFFF30' : '#3A4660FF');
    rings(S, t, 2.6, 4.9, YEL); rings(S, t, 5.9, 9.8, WHT);
    stand(t, S, D, { hold: [[2.4, 4.9]], phone: [10, 11.95] });
    D.watch.screen(t >= 12 ? page(id) : talk(t, { agent: id, q: Q, a: A, press: 2.4, ask: 2.75, asked: 4.5, let: 4.9, answer: 5.75 }));
    D.watch.tap(t, [.58, .84], 2.4, 4.9);
    D.phone.screen({ screen: 'home', agent: id, agents: ['claude', 'chatgpt', 'grok', id], t, chat: [{ me: true, text: Q, watch: true }, { text: A, shown: part(t, 10.5, .3) }] });
    return () => {
      words(S, [[hook[0], -.8, { out: 2.15 }], [hook[1], -.6, { out: 2.15 }]], t);
      words(S, [['Hold. Ask.', 2.5, { out: 5.5 }], ['Let go.', 4.9, { out: 5.5, col: YEL }]], t);
      words(S, [['It answers', 5.9, { out: 9.8, col: INK }], ['out loud.', 6.1, { out: 9.8 }]], t);
      words(S, [['The chat is on', 10.1, { out: 11.8, col: INK }], ['your phone, too.', 10.3, { out: 11.8 }]], t, beside(S));
      words(S, [[plan[0], 12.1], [plan[1], 12.3, { col: YEL }], [plan[2], 12.6, { size: .36, weight: 600 }]], t);
    };
  },
});

export const HELD = [
  { id: 'opencode', color: '#3B4252', hook: ['OpenCode,', 'on your wrist.'], plan: ['Uses your', 'OpenCode setup.', 'On your computer'], look: { model: 'classic', metal: 'black', band: '#20252D' } },
  { id: 'kimi', color: '#2557D6', hook: ['Kimi Code,', 'on your wrist.'], plan: ['Uses your', 'Kimi plan.', 'Kimi membership'], maker: 'Moonshot AI', look: { model: 'slim', metal: 'silver', band: '#20252D' } },
  { id: 'hermes', color: '#8A6D12', hook: ['Hermes Agent,', 'on your wrist.'], plan: ['Your agent.', 'Your machine.', 'On your computer or your server'], maker: 'Nous Research', look: { model: 'pebble', metal: 'gold', band: '#20252D' } },
  { id: 'ollama', color: '#4A5568', hook: ['Your own model,', 'on your wrist.'], plan: ['Ollama runs it', 'at home.', 'On your computer'], maker: 'Ollama', look: { model: 'slim', metal: 'silver', band: '#E4E7EC' } },
  { id: 'lmstudio', color: '#5B4BC4', hook: ['Your own model,', 'on your wrist.'], plan: ['LM Studio runs it', 'at home.', 'On your computer'], maker: 'LM Studio', look: { model: 'classic', metal: 'silver', band: '#5B4BC4' } },
].map(story);
