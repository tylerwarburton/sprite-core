// The moments of the app these videos show, on top of the shared drawings in marketing/app-screens.
import { loadScreens as load, MONO } from '../../app-screens/lib.js';
import { drawPhone } from '../../app-screens/phone.js';
import { drawWatch } from '../../app-screens/watch.js';
import { WHT, clamp, part } from './stage.js';

export const AGENTS = ['claude', 'chatgpt', 'grok', 'openclaw'];
/** The color behind the watch while the dial is on an agent. The same as in the launch video. */
export const BACK = { claude: '#D8714F', chatgpt: '#0F9B78', grok: '#4A5568', openclaw: '#DB3F4C' };
export const NAME = { claude: 'Claude', chatgpt: 'ChatGPT', grok: 'Grok', openclaw: 'OpenClaw' };
let show = { logos: 'all' };
export const loadScreens = ({ logos }) => { show = { logos: logos ? 'all' : 'letters' }; return load({ root: '/' }); };
export const logoSetting = () => show.logos;

/** Whole words appear while they are spoken, the way speech is heard. */
const heard = (text, k) => { const n = Math.round(clamp(k) * text.length); return n >= text.length ? n : text.lastIndexOf(' ', n) + 1; };

/**
 * A talk with one agent. turns: [{ hold, from, ask, let, at, reply, len }]
 * hold: the finger goes down. ask is heard from `from` for `len` seconds. let: the finger goes up. at: the answer is there.
 * `choices` on a turn: its answer comes with answers to tap. The next turn then has `tap: true`: at `hold` a finger taps the one that says `ask`.
 */
export function talkPage(t, agent, turns) {
  const i = turns.findLastIndex(x => t >= x.hold), q = turns[i], before = i > 0 ? { stage: 'reply', reply: turns[i - 1].reply, was: 'reply' } : { was: 'logo' };
  if (!q) return { agent };
  if (q.tap && t < q.hold + .12) { const p = turns[i - 1]; return { agent, stage: 'reply', said: p.ask, reply: p.reply, choices: p.choices }; }
  if (q.tap) return t < q.at ? { agent, stage: 'you', said: q.ask, from: 'reply', reply: before.reply, k: part(t, q.hold + .12, .35) } : { agent, stage: 'reply', from: 'you', said: q.ask, k: part(t, q.at, .35), reply: q.reply };
  const level = .3 + .7 * Math.abs(Math.sin(t * 9) * Math.cos(t * 5.3)), listening = t < q.let;
  if (t < q.from + .15) return { agent, ...(i > 0 ? { stage: 'wait', from: 'reply', reply: before.reply, k: part(t, q.hold, .35) } : {}), listening, level };
  const you = { agent, stage: 'you', said: q.ask, from: i > 0 ? 'wait' : 'logo', k: part(t, q.from + .15, .35) };
  if (t < q.at) return { ...you, ...(listening ? { listening, level, saidShown: heard(q.ask, (t - q.from) / q.len) } : {}) };
  return { agent, stage: 'reply', from: 'you', said: q.ask, k: part(t, q.at, .35), reply: q.reply, ...(q.choices && { choices: q.choices }) };
}
/** A button lights up under the finger that taps an answer. */
const tapped = (t, turns) => Object.fromEntries(turns.filter(q => q.tap).map(q => [q.ask.toLowerCase(), part(t, q.hold - .06, .08) * (1 - part(t, q.hold + .1, .1))]));

export const screens = ctx => {
  const watch = s => drawWatch(ctx, s, show), phone = s => drawPhone(ctx, s, show), w = ctx.canvas.width, h = ctx.canvas.height;
  const pages = only => AGENTS.map(agent => only?.agent === agent ? only : { agent });
  return {
    ctx, w, h,
    /** The page the dial is on, 0 to 3, also between two. */
    faces: page => watch({ pages: pages(), page }),
    talk: (t, agent, turns) => watch({ pages: pages(talkPage(t, agent, turns)), page: AGENTS.indexOf(agent), t, press: tapped(t, turns) }),
    messages: (from, t) => watch({ pages: [{ type: 'messages', from: from.filter(m => m.shown > 0) }, ...pages()], page: 0, t }),
    ask: (agent, ask, press, t) => watch({ pages: pages(), page: AGENTS.indexOf(agent), ask: ask.shown > 0 ? ask : null, press: { allow: press }, t }),
    recorder: (recording, press) => watch({ pages: [...pages(), { type: 'recorder' }], page: AGENTS.length, recording, press }),
    phone,
    /** An ordinary watch face, not part of the app: the time, and steps from 0 to 1. */
    clock(t, steps, side) {
      ctx.fillStyle = '#0B0E13'; ctx.fillRect(0, 0, w, h); ctx.save(); ctx.translate(w / 2, h / 2);
      for (let i = 0; i < 60; i++) { ctx.save(); ctx.rotate(i * Math.PI / 30); ctx.fillStyle = i % 5 ? '#4B5563' : WHT; ctx.fillRect(-(i % 5 ? 2 : 5), -h * .46, i % 5 ? 4 : 10, i % 5 ? 18 : 40); ctx.restore(); }
      const hand = (a, l, b, c) => { ctx.save(); ctx.rotate(a * Math.PI * 2); ctx.fillStyle = c; ctx.beginPath(); ctx.roundRect(-b / 2, -l, b, l + 40, b / 2); ctx.fill(); ctx.restore(); };
      ctx.globalAlpha = 1 - side; hand((10 + 9 / 60) / 12, 215, 30, WHT); hand(9 / 60, 320, 22, WHT); hand((36 + t) / 60, 350, 7, '#FFCA25'); ctx.fillStyle = '#FFCA25'; ctx.beginPath(); ctx.arc(0, 0, 20, 0, 7); ctx.fill();
      ctx.globalAlpha = side; ctx.lineCap = 'round'; ctx.lineWidth = 46;
      for (const [k, c] of [[1, '#1F2937'], [steps, '#5CC3F5']]) { ctx.strokeStyle = c; ctx.beginPath(); ctx.arc(0, 0, 300, -Math.PI / 2, -Math.PI / 2 + Math.PI * 2 * Math.max(.001, k)); ctx.stroke(); }
      ctx.fillStyle = WHT; ctx.textAlign = 'center'; ctx.textBaseline = 'middle'; ctx.font = '700 150px "Inter Display",Inter'; ctx.fillText(Math.round(8000 * steps).toLocaleString('en-US'), 0, -10); ctx.font = '500 62px "Inter Display",Inter'; ctx.fillStyle = '#9AA3AF'; ctx.fillText('steps', 0, 95);
      ctx.restore();
    },
    /** A job as a list, on a laptop. rows: [text, state, shown], state: done, wait or busy. A drawing, not a screen of any product. */
    job(title, rows, t) {
      ctx.fillStyle = '#10161F'; ctx.fillRect(0, 0, w, h); bar(ctx);
      ctx.textAlign = 'left'; ctx.textBaseline = 'middle'; ctx.fillStyle = WHT; ctx.font = '700 88px "Inter Display",Inter'; ctx.fillText(title, 110, 205);
      rows.forEach(([text, state, k], i) => {
        if (k <= 0) return; const y = 345 + i * 140; ctx.save(); ctx.globalAlpha = clamp(k); ctx.translate((1 - k) * -40, 0);
        if (state === 'wait') { ctx.fillStyle = `rgba(246,173,85,${.2 + .12 * Math.sin(t * 7)})`; ctx.beginPath(); ctx.roundRect(80, y - 62, w - 160, 124, 28); ctx.fill(); }
        ctx.fillStyle = state === 'done' ? '#2FB56F' : state === 'wait' ? '#F6AD55' : '#5CC3F5'; ctx.beginPath(); ctx.arc(155, y, 34, 0, 7); ctx.fill();
        ctx.strokeStyle = '#10161F'; ctx.lineWidth = 9; ctx.lineCap = ctx.lineJoin = 'round'; ctx.beginPath();
        if (state === 'done') { ctx.moveTo(140, y + 1); ctx.lineTo(151, y + 12); ctx.lineTo(171, y - 11); } else if (state === 'wait') { ctx.moveTo(146, y - 11); ctx.lineTo(146, y + 11); ctx.moveTo(164, y - 11); ctx.lineTo(164, y + 11); } else ctx.arc(155, y, 14, t * 8, t * 8 + 4);
        ctx.stroke(); ctx.fillStyle = state === 'wait' ? '#FFD9A8' : '#D5DAE2'; ctx.font = `${state === 'wait' ? 700 : 500} 70px "Inter Display",Inter`; ctx.fillText(text, 225, y); ctx.restore();
      });
    },
    /** A command line. rows: [text, color, shown 0 to 1 (typed)] */
    terminal(rows, t, size = 66) {
      ctx.fillStyle = '#10161F'; ctx.fillRect(0, 0, w, h); bar(ctx); ctx.font = `400 ${size}px ${MONO}`; ctx.textAlign = 'left'; ctx.textBaseline = 'middle';
      const last = rows.findLastIndex(r => r[2] > 0);
      rows.forEach(([text, color, k], i) => { if (k <= 0) return; const y = 215 + i * size * 1.75, s = text.slice(0, Math.ceil(text.length * clamp(k))); ctx.fillStyle = color; ctx.fillText(s, 90, y); if (i === last && t * 2 % 1 < .6) { ctx.fillStyle = WHT; ctx.fillRect(100 + ctx.measureText(s).width, y - size * .45, size * .5, size * .9); } });
    },
    /** Real source, scrolling by. lines: strings. at: the first line, also in between. */
    code(lines, at) {
      ctx.fillStyle = '#10161F'; ctx.fillRect(0, 0, w, h); ctx.font = `400 34px ${MONO}`; ctx.textAlign = 'left'; ctx.textBaseline = 'middle';
      for (let i = Math.floor(at); i < at + 22; i++) { const s = lines[i]; if (s == null) continue; const y = 130 + (i - at) * 50; ctx.fillStyle = '#4B5563'; ctx.fillText(String(i + 1).padStart(4), 40, y); ctx.fillStyle = /^\s*(\/\/|\/?\*)/.test(s) ? '#7C8AA0' : /^\s*(import|export|const|return|if|for|async)/.test(s) ? '#FFCA25' : '#D5DAE2'; ctx.fillText(s.slice(0, 70), 150, y); }
      ctx.fillStyle = '#10161F'; ctx.fillRect(0, 0, w, 105); bar(ctx);
    },
  };
};
function bar(x) { for (const [i, c] of ['#FF5F57', '#FEBC2E', '#28C840'].entries()) { x.fillStyle = c; x.beginPath(); x.arc(70 + i * 46, 60, 14, 0, 7); x.fill(); } }
