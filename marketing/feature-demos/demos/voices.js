import { onPhone, part, pressed, screens, track } from '../stage.js';
import { dialed, strokes, ticks } from '../steps.js';

const D = 0.25;
const claude = 2.5, kokoro = 4.4, bella = 7.2, michael = 9.3, out = 11.3, leave = 14.2;
const turns = [[0, 0], [17.6, 1], [20, 2]];
const says = [[15.4, 'claude', 'Your notes for tomorrow are ready.'], [18.1, 'grok', 'It stays dry until six tonight.'], [20.5, 'chatgpt', 'Here’s a soup for what’s in your fridge.']];
const far = 330; // how far the page is pulled up to see the voices
const own = [{ id: 'cedar', name: 'Cedar' }, { id: 'marin', name: 'Marin' }, { id: 'coral', name: 'Coral' }];
const local = [{ id: 'heart', name: 'Heart', note: 'Warm' }, { id: 'bella', name: 'Bella', note: 'Lively' }, { id: 'sarah', name: 'Sarah' }, { id: 'kore', name: 'Kore' }, { id: 'aoede', name: 'Aoede' }, { id: 'michael', name: 'Michael' }, { id: 'fenrir', name: 'Fenrir' }, { id: 'puck', name: 'Puck' }];
const main = (voice) => ({ screen: 'voice', voices: [{ agent: 'claude', detail: voice, tag: ['No own voice'] }, { agent: 'chatgpt', detail: 'Marin · ChatGPT', tag: ['Own voice works', true] }, { agent: 'grok', detail: 'Fenrir · Kokoro', tag: ['Needs API key'] }] });
const pick = (t) => {
  const mine = t > kokoro + 0.1;
  return { screen: 'voicePick', agent: 'claude', with: mine ? 'kokoro' : 'chatgpt', voices: mine ? local : own, on: !mine ? 'cedar' : t > michael + 0.1 ? 'michael' : t > bella + 0.1 ? 'bella' : 'heart', scroll: track([[5.4, 0], [6.3, far]], t) };
};
const steps = [[0, main('Cedar · borrowed from ChatGPT')], [claude + D, (d) => pick(claude + D + d)], [out + D, main('Michael · Kokoro')]];

export default {
  id: 'voices', title: 'A voice for each agent', duration: 25.4, end: 23.2, colors: ['#DDF0A6', '#A5CC4B'],
  captions: [
    [0.2, 2.5, 'Give each agent a voice.'], [2.7, 5.3, 'Kokoro is free.', 'It runs on your phone.'], [5.6, 11.1, 'Tap a voice to hear it.'],
    [11.4, 14.1, 'Some bring their own.', 'With an API key, billed separately.'], [14.8, 23.3, 'Now you hear who’s talking.'],
  ],
  sounds: [[claude, 'tap'], [kokoro, 'tap'], [bella, 'tap'], [bella + 0.35, 'high'], [michael, 'tap'], [michael + 0.35, 'low'], [out, 'tap'], [leave, 'whoosh'], ...ticks(turns), ...says.map(([t], i) => [t, ['low', 'middle', 'high'][i]])],
  make() {
    const phone = (t, name, state, beside = 0.15) => ({ t, at: onPhone(state, name, beside), name, on: 'phone' });
    this.moves = [
      phone(claude, 'claude', steps[0][1]), phone(kokoro, 'kokoro', pick(kokoro), 0.05),
      { t: 5.4, until: 6.3, at: [0.62, 0.8], to: [0.62, 0.8 - far / 780], on: 'phone' }, // pulls the page up
      phone(bella, 'bella', pick(bella), 0.05), phone(michael, 'michael', pick(michael), 0.05), phone(out, 'back', pick(out), 0.01), ...strokes(turns, 'watch'),
    ];
  },
  frame(s, t) {
    const away = track([[leave, 0], [leave + 0.8, 1]], t), { page, dial } = dialed(turns, t);
    s.place(s.phone, { y: -34 * away, rx: -0.05, ry: track([[0, -0.75], [1.5, -0.14], [leave, 0.08]], t) }, t);
    s.phone.visible = away < 1;
    s.showPhone({ ...screens(steps, t), press: pressed(this.moves, t) });
    if (away > 0) {
      s.place(s.watch, { y: 16 * (1 - away), rx: -0.06, ry: track([[leave, -0.8], [leave + 1.2, -0.15], [23, 0.08]], t) }, t);
      s.watch.setDial(dial);
      s.showWatch({ t, page, pages: says.map(([at, agent, reply]) => (t < at ? { agent } : { agent, stage: 'reply', from: 'logo', k: part(t, at, 0.35), reply })) });
    }
    s.touch(this.moves, t, s.phone, dial);
    s.look({ low: 1 - away, distance: track([[0, 43], [1.6, 32], [leave, 29], [leave + 0.8, 15], [23, 14]], t) });
  },
};
