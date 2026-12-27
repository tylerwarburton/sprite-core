import { makeStage } from '../../short-videos/src/stage.js';
import { makeDevices } from './devices.js';
import { small } from './story.js';
import claude from './films/claude.js';
import chatgpt from './films/chatgpt.js';
import codex from './films/codex.js';
import grok from './films/grok.js';
import openclaw from './films/openclaw.js';
import { HELD } from './films/held.js';
import { agentOf, hasLogo } from '../../app-screens/lib.js';

const FILMS = { claude, chatgpt, grok, openclaw, codex, ...Object.fromEntries(HELD.map(f => [f.id, f])) };
const picture = src => new Promise((ok, no) => { const i = new Image(); i.onload = () => ok(i); i.onerror = () => no(new Error(src)); i.src = src; });

let S, D, film;
window.video = {
  films: () => Object.values(FILMS).map(({ id, dur, end, sounds, voices, held }) => ({ id, dur, end, sounds, voices, held })),
  async init({ id, format, logos }) {
    film = FILMS[id];
    if (logos === 'all' && !hasLogo(agentOf(id), logos)) throw new Error(`${id} has no logo in characters/logos yet, and a letter may not stand in for it.`);
    await Promise.all([500, 600, 700, 800].map(w => document.fonts.load(`${w} 90px "Inter Display"`)));
    S = makeStage(format, await picture('icon.png'));
    D = await makeDevices(S, { logos, look: film.look });
  },
  frame(t) {
    D.hide(); S.g.globalAlpha = 1;
    if (t < film.end + .15) { const front = film.draw(t, S, D); D.render(); S.g.drawImage(D.canvas, 0, 0, S.W, S.H); front(); }
    S.end(t, film.end);
    // Nobody should think that the agent's maker is behind this.
    if (t > film.end) small(S, t, film.end + .5, film.maker ? `Independent project, not made by ${film.maker}. Waiting times shortened.` : 'Independent project. Waiting times shortened.', '#0D1117B0');
    return S.canvas;
  },
};
