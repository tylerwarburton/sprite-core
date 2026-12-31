// For students: a quiz between two classes. The watch asks out loud, and one tap answers.
import { COR, GRN, INK, RED, SKY, WHT, YEL, back, during, ease, mix, out, part, spring } from '../stage.js';
import { planet, stroke } from '../props.js';
const TALK = [
  { hold: 4.5, from: 4.8, len: 1.36, ask: 'Quiz me on the planets.', let: 6.3, at: 7, reply: 'Which planet has the shortest day?', choices: ['Jupiter', 'Mars'] },
  { hold: 9.9, tap: true, ask: 'Jupiter', at: 11.3, reply: 'Right! About ten hours. Next one?' },
];
const PLANETS = [['#E8A33D', [[-60, 22, '#F6CF8B'], [-10, 26, '#C9772F'], [40, 18, '#F6CF8B']], .15, 1.25], ['#4F9DE0', [[-50, 30, '#7CC07A'], [20, 26, '#7CC07A']], .5, .72], ['#D8603F', [[-20, 20, '#B94A2D']], -.2, .56]];
export default {
  id: 'quiz', slug: 'for-students', dur: 18, end: 15,
  look: { model: 'pebble', metal: 'silver', band: '#5CC3F5' },
  line: ['Study out loud,', 'between two classes.'],
  voices: [[0, 4.8], [1, 7.05], [3, 11.35]],
  sounds: [[0, 'whoosh'], [1, 'scribble'], [2.5, 'whoosh'], [4.5, 'press'], [6.3, 'release'], [6.95, 'tone'], [9.9, 'press'], [11.25, 'chord'], [11.4, 'scribble']],
  draw(t, S, D) {
    const { W, H, g } = S, right = t > 11.3, wash = ease(part(t, 11.3, .5));
    S.fill('#FBF7EC'); for (let y = 60; y < H; y += 60) S.box(0, y, W, 3, 0, '#BFD9EE'); S.box(S.wide ? 70 : 60, 0, 4, H, 0, '#F2A5A0');
    if (right) S.disc(S.cx, S.cy, S.R * 1.75 * wash, GRN);
    const hold = t > 4.5 && t < 6.3, tap = t > 9.9 && t < 10.05, says = (t > 7 && t < 8.8) || (t > 11.3 && t < 13.3);
    if (hold || says) for (let i = 0; i < 4; i++) { const u = (t * (hold ? 1.1 : .8) + i / 4) % 1; S.ring(S.cx, S.cy, S.d * (.5 + u * .55), (1 - u) * .7, hold ? COR : right ? YEL : '#2C7FBF', 11); }
    const w = D.watch(), inn = back(part(t, 2.4, .6), 1.1);
    // The planets go round the watch while it asks, always behind it, so the question can be read.
    PLANETS.forEach(([c, b, a, z], i) => { const k = during(t, 7 + i * .15, 11.1, .4), an = t * (.9 - i * .15) + i * 2.2; S.at(S.cx + Math.cos(an) * S.d * (S.tall ? .56 : .6), S.cy + Math.sin(an) * S.d * .2 - S.d * .28, k * z * (S.d / 830) * (1 + .15 * Math.sin(an)), planet(c, b, a)); });
    w.place(S.cx, mix(H + S.d, S.cy, inn), S.d * (hold || tap ? .97 : right ? mix(.95, 1, spring(part(t, 11.3, .7))) : 1), .08 + Math.sin(t * 1.7) * .03, -.3 + ease(part(t, 2.6, 4)) * .4 + Math.sin(t * 1.2) * .05, 0);
    w.screen(A => A.talk(t, 'chatgpt', TALK)); w.tap([.6, .8], during(t, 3.7, 6.35), hold); if (t < 10.02) w.tap('jupiter', during(t, 9.3, 10, .3), tap);
    return () => {
      if (t < 2.7) { // a page of notes with a date on it
        const a = 1 - part(t, 2.4, .25), k = S.wide ? 1.15 : S.tall ? 1.15 : .85, x = S.wide ? 1350 : W / 2, y = S.wide ? 560 : S.tall ? 1080 : 690;
        S.at(x, y, k * back(part(t, .1, .4)), q => { S.box(-300, -290, 612, 620, 24, '#00000018'); S.box(-306, -300, 612, 620, 24, WHT); S.box(-306, -300, 612, 130, [24, 24, 0, 0], RED); S.say('FRIDAY', 0, -232, 78, { col: WHT, weight: 800 }); S.say('Test', 0, 0, 190, { weight: 800 }); S.say('planets, chapter 6', 0, 150, 52, { weight: 500, col: '#5B6572' }); stroke('M-215 -10 C-230 -130 210 -150 225 -10 C235 125 -205 130 -222 0 C-226 -40 -190 -80 -140 -98', RED, 15, part(t, 1, .8))(q); }, -.05, a);
      }
      if (right) { const k = part(t, 11.4, .5), m = S.wide ? [470, 800, 1.1] : S.tall ? [800, 640, 1] : [930, 330, .65]; S.at(m[0], m[1], m[2], stroke('M-110 10 L-30 95 L130 -105', YEL, 36, k)); S.confetti(S.cx, S.cy, t, 11.3, 70, [WHT, YEL, INK, SKY], S.d * 1.7, 9); }
      S.lines([['Test on Friday?', .2, { col: INK, out: 2.3 }]], t);
      S.lines([['Let your watch', 2.6, { col: INK, out: 6.6 }], ['quiz you.', 2.8, { col: '#2C7FBF', out: 6.6 }]], t);
      S.lines([['On the bus.', 7.1, { col: INK, out: 11.1 }], ['One tap answers.', 8.6, { col: COR, out: 11.1 }]], t);
      S.lines([['Right!', 11.35, { size: 1.5, out: 13.4 }]], t);
      S.lines([['Next one?', 13.5, { size: 1.2 }]], t);
    };
  },
};
