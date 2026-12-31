// What the video needs from the app's live screens. When the app changes, ../app-screens changes and this stays.
import { agentOf, loadScreens as load } from '../../app-screens/lib.js';
import { drawWatch } from '../../app-screens/watch.js';
import { drawPhone } from '../../app-screens/phone.js';
import { AGENTS, LOGOS, pageOf } from './agents.js';

const look = { logos: LOGOS ? 'all' : 'letters' };
export const loadScreens = () => load({ root: '/' });

const REQUEST = {
  from: agentOf(pageOf('openclaw')).name, title: 'Send an email', to: 'sam@example.com',
  text: "Hi Sam, are we still on for Saturday at 9? I'll bring the coffee if you bring the map.",
};
const pages = AGENTS.map(a => ({ agent: a.page }));
const only = page => ({ pages: [page, { agent: pageOf('chatgpt') }, { agent: pageOf('grok') }], page: 0 });

export const watchScreen = {
  icon(ctx, icon) { ctx.fillStyle = '#12151B'; ctx.fillRect(0, 0, 900, 900); ctx.drawImage(icon, 130, 130, 640, 640); },
  /** Turning from agent a to b, k from 0 to 1. Past the last one it goes round to the first. */
  face(ctx, a, b, k, t = 0) {
    const two = b < a ? { pages: [pages[a], pages[b]], page: k } : { pages, page: a + (b - a) * k };
    drawWatch(ctx, { ...two, t }, look);
  },
  /** Claude's page in each step of a conversation. */
  talk(ctx, page, t) { drawWatch(ctx, { ...only({ agent: pageOf('claude'), ...page }), t }, look); },
  waiting(ctx, from, t) { drawWatch(ctx, { pages: [{ type: 'messages', from: from.map(m => ({ ...m, agent: pageOf(m.agent) })) }, ...pages], page: 0, t }, look); },
  recorder(ctx, pressed, t) { return drawWatch(ctx, { pages: [...pages, { type: 'recorder' }], page: AGENTS.length, press: { record: pressed }, t }, look); },
  recording(ctx, { seconds, marks, pressed, pop, t }) { return drawWatch(ctx, { recording: { seconds, marks, pop }, press: { highlight: pressed }, t }, look); },
  /** A question with answers to tap, then the tapped answer on its way, then what comes back. `step`: 0, 1, 2; `k` = how far into it. */
  question(ctx, { step, k, pressed, t }) {
    const reply = 'The hotel wants an answer today. Should I book it?', agent = pageOf('openclaw');
    const page = step === 0 ? { agent, stage: 'reply', reply, choices: ['Yes', 'No'], later: true } : step === 1 ? { agent, stage: 'you', from: 'reply', k, reply, said: 'Yes' } : { agent, stage: 'reply', from: 'you', k, said: 'Yes', reply: 'Booked. Two nights, from Friday.' };
    return drawWatch(ctx, { pages: [page, ...pages.slice(0, 3)], page: 0, t, press: { yes: pressed } }, look);
  },
  approval(ctx, { pressed, done, t }) {
    return drawWatch(ctx, { pages, page: 3, t, press: { allow: pressed }, ask: { ...REQUEST, shown: 1 - done } }, look);
  },
};

const MAIL = [
  { agent: pageOf('openclaw'), text: 'The hotel wants an answer today. Should I book it?', time: '2:38 PM', ask: true },
  { agent: pageOf('chatgpt'), text: 'I found three. The 2019 is the best deal.', time: '2:21 PM' },
  { agent: pageOf('claude'), text: 'The report is ready. I fixed the two broken charts.', time: '2:04 PM' },
];
export const phoneScreen = {
  /** `shown` = how far each message has come in, the first to arrive first. */
  inbox(ctx, shown, t) {
    const today = MAIL.map((m, i) => ({ ...m, shown: shown[MAIL.length - 1 - i] })).filter(m => m.shown > 0.08);
    drawPhone(ctx, { screen: 'inbox', t, days: [
      ...(today.length ? [{ day: 'Today', mail: today }] : []),
      { day: 'Yesterday', mail: [{ agent: pageOf('grok'), text: 'Here is the summary you asked for, with links.', time: '9:12 PM', read: true }] },
    ] }, look);
  },
  scan(ctx, t, camera, found) { drawPhone(ctx, { screen: 'scanner', t, camera, found }, look); },
  connected(ctx, p, t) { drawPhone(ctx, { screen: 'connected', agent: pageOf('claude'), p, t }, look); },
};
