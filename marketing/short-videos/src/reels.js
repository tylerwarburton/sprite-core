// The quick reels. Each shows one thing the app does today. Everything said in them is made up.
import { INK, SKY, WHT, YEL, clamp, ease, held, mix, out, part } from './stage.js';
import { AGENTS, NAMES, SLIDES } from './screens.js';
import { heard, paged, reel, swiped } from './reel.js';

const TRY = 'Experimental. Early test version.', GREEN = '#1F9D5C', BLUE = '#2F6FDE', PLUM = '#7A3FC0', ROSE = '#C9343B', NIGHT = '#141B2B', ORANGE = '#D9684A', TEAL = '#0B7F8A';
const pages = AGENTS.map(agent => ({ agent })), page = a => AGENTS.indexOf(a);
/** Pages with one of them in the middle of something. */
const one = (a, state) => ({ pages: pages.map(p => p.agent === a ? { ...p, ...state } : p), page: page(a) });
const REPORT = 'The report is ready. I fixed the two broken charts.', SMALL = [.05, .05];
const appear = (t, at, d = .35) => out(part(t, at, d));

/** Hold, ask, let go, hear it: one question to one agent. */
const question = (id, agent, ask, answer, hook, color = SLIDES[agent]) => {
  const long = Math.max(1, ask.length / 24), go = 2 + long, says = go + .8, dur = Math.ceil(says + 1 + answer.length / 22) + 1.5;
  return reel({
    id, dur, slides: [[0, color], [says, NIGHT]],
    words: [[.1, 1.2, ...hook], [1.3, go, 'Hold. Ask.'], [go + .05, says - .05, 'Let go.'], [says + .1, dur, [NAMES[agent], WHT], ['answers out loud.', YEL]]],
    sounds: [[go, 'release'], [says, 'chord'], [says + .1, 'voice', dur - 1.5 - says - .4]],
    shots: [{
      from: 0, on: { claude: 'talk', chatgpt: 'allow', grok: 'record', codex: 'talk', openclaw: 'record' }[agent], sway: .2,
      taps: [{ at: 1.3, until: go, spot: [.62, .76] }],
      screen: (A, t) => {
        const level = .35 + .65 * Math.abs(Math.sin(t * 9) * Math.cos(t * 5.3));
        return t < 1.3 ? A.watch(one(agent)) : t < 1.8 ? A.listening(agent, level) : t < go ? A.you(agent, ask, heard(t, ask, 1.7, go - .2), level, part(t, 1.8, .35)) : t < says ? A.thinking(agent, ask, t) : A.reply(agent, answer, ask, part(t, says, .35));
      },
    }],
  });
};

const MORE = [4.2, 5, 5.8, 6.6, 7.4], UP = { from: [.6, .72], to: [.52, .3] };

export const REELS = [
  question('egg', 'chatgpt', 'How long do I boil an egg?', 'Six minutes for a soft yolk, ten for a hard one.', ['Hands full?', 'Ask your wrist.']),
  question('moon', 'grok', 'How far away is the moon?', 'About 384,000 kilometers. That is 30 Earths in a row.', ['Kids ask.', 'Your watch knows.'], '#4A4FA8'),
  question('tests', 'codex', 'Did the tests pass?', 'All 48 passed. The slowest one took nine seconds.', ['Away from your desk?', 'Codex isn\'t.']),
  question('backup', 'openclaw', 'Did the backup run last night?', 'Yes, at 2 AM. No errors, and there is plenty of space left.', ['Check your server.', 'From the couch.']),

  reel({
    id: 'messages', dur: 9.5, slides: [[0, PLUM], [4.1, GREEN]],
    words: [[.1, 1.9, 'You were away.'], [2, 3.95, 'Three agents', 'left you something.'], [4.2, 9, 'Tap one.', 'Hear it.']],
    sounds: [[.35, 'pop'], [.6, 'pop'], [.85, 'pop'], [4.2, 'chord'], [4.3, 'voice', 3]],
    shots: [{
      from: 0, on: 'talk', taps: [{ at: 3.9, spot: 'claude', beside: [.07, .08] }],
      screen: (A, t, press) => t < 4.05
        ? A.watch({ pages: [{ type: 'messages', from: [{ agent: 'claude', count: 2, shown: appear(t, .3) }, { agent: 'chatgpt', count: 1, shown: appear(t, .55) }, { agent: 'openclaw', count: 1, shown: appear(t, .8) }] }, ...pages], page: 0, press: { claude: press('claude') } })
        : A.watch(one('claude', { stage: 'reply', from: 'logo', k: part(t, 4.05, .35), reply: REPORT })),
    }],
  }),

  reel({
    id: 'waits', dur: 10, slides: [[0, ORANGE], [1.6, SLIDES.chatgpt], [5.2, NIGHT]],
    words: [[.1, 1.5, 'Claude is', 'still thinking?'], [1.7, 3.2, 'Move on.'], [3.3, 5.1, ['It won\'t', WHT], 'interrupt you.'], [5.3, 9, 'It waits.', ['Tap when you like.', YEL]]],
    sounds: [[3.2, 'bell'], [5.3, 'chord'], [5.4, 'voice', 2.8]],
    shots: [{
      from: 0, on: 'dial', clicks: [1.6], taps: [{ at: 5, spot: 'replied', beside: [.12, .05] }],
      screen: (A, t, press) => t < 5.15
        ? A.watch({ pages: [{ agent: 'claude', stage: 'you', said: 'Check the report for me.' }, ...pages.slice(1)], page: paged(t, [1.6]), t, replied: t > 3.1 ? { agent: 'claude', shown: appear(t, 3.15) } : null, press: { replied: press('replied') } })
        : A.watch(one('claude', { stage: 'reply', from: 'you', k: part(t, 5.15, .35), said: 'Check the report for me.', reply: REPORT })),
    }],
  }),

  reel({
    id: 'open-on-phone', dur: 9.5, slides: [[0, BLUE], [3, TEAL]],
    words: [[.1, 1.7, 'Too long', 'for a watch?'], [1.8, 2.95, 'Tap.'], [3.3, 9, 'Read it all', 'on your phone.']],
    sounds: [[3.4, 'tone']],
    shots: [{
      from: 0, on: 'allow', taps: [{ at: 2.4, spot: 'phone', beside: SMALL }],
      screen: (A, t, press) => A.watch({ ...one('claude', { stage: 'reply', reply: 'I planned three days in Rome. Day one is the old town, on foot.', more: true }), press: { phone: press('phone') } }),
    }, {
      from: 3, on: 'phone', at: 'end',
      screen: (A, t) => A.phone({ screen: 'home', agent: 'claude', t, chat: [
        { me: true, text: 'Plan three days in Rome.', watch: true },
        { text: 'I planned three days in Rome.\n\nDay one: the old town, on foot. Start at the Pantheon before nine, it is quiet then.\n\nDay two: the Colosseum and the Forum. Book the first entry.\n\nDay three: Trastevere, a long lunch, and the view from the Janiculum hill.', shown: appear(t, 3.35, .45) }] }),
    }],
  }),

  reel({
    id: 'from-watch', dur: 10, slides: [[0, SLIDES.chatgpt], [4.2, BLUE]],
    words: [[.1, 1.1, 'Ask on your watch.'], [1.2, 4.1, 'Walk home.', ['Think about it.', INK]], [4.5, 6.7, 'It\'s all there', 'on your phone.'], [6.8, 9, 'Keep talking.']],
    sounds: [[3, 'release'], [3.5, 'chord'], [6.6, 'pop'], [7.5, 'tone']],
    shots: [{
      from: 0, on: 'talk', taps: [{ at: 1.1, until: 3, spot: [.62, .76] }],
      screen: (A, t) => { const Q = 'A gift for a friend who cooks?'; return t < 1.1 ? A.watch(one('chatgpt')) : t < 1.5 ? A.listening('chatgpt', .6) : t < 3 ? A.you('chatgpt', Q, heard(t, Q, 1.4, 2.8), .7, part(t, 1.5, .35)) : t < 3.5 ? A.thinking('chatgpt', Q, t) : A.reply('chatgpt', 'A good pepper mill. It gets used every day.', Q, part(t, 3.5, .35)); },
    }, {
      from: 4.2, on: 'phone', at: 'end',
      screen: (A, t) => A.phone({ screen: 'home', agent: 'chatgpt', t, typing: t > 7 && t < 7.5, chat: [
        { me: true, text: 'A gift for a friend who cooks?', watch: true }, { text: 'A good pepper mill. It gets used every day.' },
        ...(t > 6.55 ? [{ me: true, text: 'Under 40 dollars?', shown: appear(t, 6.6) }] : []), ...(t > 7.5 ? [{ text: 'Yes. Wood or steel mills start at about 25.', shown: appear(t, 7.5) }] : [])] }),
    }],
  }),

  reel({
    id: 'volume', dur: 7.5, slides: [[0, ROSE], [3.4, GREEN]],
    words: [[.1, 1.5, 'Too loud?'], [1.6, 3.3, 'Slide down', 'the left edge.'], [3.5, 7, 'Better.']],
    sounds: [[3.3, 'tone']],
    shots: [{
      from: 0, on: 'talk', sway: -.1,
      screen: (A, t) => A.watch({ ...one('claude', { stage: 'reply', reply: REPORT }), volume: t > 1.5 && t < 4.4 ? mix(.95, .3, ease(part(t, 1.9, 1.2))) : null }),
      hand: (d, t) => { const near = held(t, 1.5, 3.3, .6, .5); if (near > 0) { const v = mix(.3, .72, ease(part(t, 1.9, 1.2))); d.touch(.5 - Math.sqrt(Math.max(0, .2 - (v - .5) ** 2)), v, (1 - near) * 9 + .9 * (1 - held(t, 1.8, 3.2, .2)), { side: -.15 }); } },
    }],
  }),

  reel({
    id: 'swipe', dur: 8.5, slides: [[0, SLIDES.claude], [2, SLIDES.chatgpt], [3, SLIDES.grok], [4, SLIDES.codex], [5, SLIDES.openclaw]],
    words: [[.1, 1.8, 'No dial?', 'Just swipe.'], [2.05, 2.95, ['ChatGPT', WHT, 1.3]], [3.05, 3.95, ['Grok', WHT, 1.3]], [4.05, 4.95, ['Codex', WHT, 1.3]], [5.05, 5.9, ['OpenClaw', WHT, 1.3]], [6, 8, 'All one', 'swipe away.']],
    shots: [{ from: 0, on: 'talk', swipes: [1.85, 2.85, 3.85, 4.85], screen: (A, t) => A.watch({ pages, page: clamp(swiped(t, [1.85, 2.85, 3.85, 4.85]), 0, 4) }) }],
  }),

  reel({
    id: 'deny', dur: 8.5, slides: [[0, NIGHT], [4, ROSE]],
    words: [[.1, 1.9, 'An agent wants', ['to delete files.', YEL]], [2, 3.95, 'Not today?'], [4.1, 8, 'Tap Deny.', 'Nothing happens.']],
    sounds: [[.2, 'buzz'], [.55, 'buzz'], [4.1, 'tone']],
    shots: [{
      from: 0, on: 'allow', taps: [{ at: 3.9, spot: 'deny', beside: [.1, .03] }],
      screen: (A, t, press) => A.watch({ ...one('claude'), press: { deny: press('deny') }, ask: { from: 'Claude', title: 'Run a command', about: 'Delete old photos', text: 'rm -r photos/2019', shown: 1 - part(t, 4.35, .3) } }),
    }],
  }),

  reel({
    id: 'phone-allow', dur: 8.5, slides: [[0, NIGHT], [3.8, GREEN]], sparks: 3.8,
    words: [[.1, 1.9, 'Your agent', ['asks first.', YEL]], [2, 3.7, 'Read it.', ['Every word.', YEL]], [3.95, 8, 'Tap Allow.', 'It gets sent.']],
    sounds: [[.4, 'buzz'], [3.85, 'chord']],
    shots: [{
      from: 0, on: 'phone', at: 'end', taps: [{ at: 3.7, spot: 'allow', beside: [.12, .012] }],
      screen: (A, t, press) => A.phone({ screen: 'home', agent: 'claude', t, press: { allow: press('allow') }, chat: [{ me: true, text: 'Ask Sam about Saturday.' }, ...(t > 4.3 ? [{ text: 'Sent. I will tell you when Sam answers.', shown: appear(t, 4.35) }] : [])],
        ask: t < 4 ? { from: 'Claude', title: 'Send an email', to: 'sam@example.com', about: "Saturday's drive", text: "Hi Sam, are we still on for Saturday at 9? I'll bring the coffee if you bring the map." } : null }),
    }],
  }),

  reel({
    id: 'trust', dur: 9.5, slides: [[0, TEAL], [2.7, BLUE], [4.9, ORANGE]],
    words: [[.1, 2.55, 'How much may', 'your agent do?'], [2.8, 4.75, 'Ask me', 'every time.'], [5, 6.8, 'Or only when', 'it matters.'], [6.9, 9, 'You choose.', 'Change it any time.']],
    shots: [{
      from: 0, on: 'phone', at: 'top', size: 2000, taps: [{ at: 2.6, spot: 'ask', beside: [.2, .02] }, { at: 4.8, spot: 'auto', beside: [.2, .02] }],
      screen: (A, t, press) => A.phone({ screen: 'mode', agent: 'claude', t, mode: t < 2.65 ? 'auto' : t < 4.85 ? 'ask' : 'auto', press: { ask: press('ask'), auto: press('auto') } }),
    }],
  }),

  reel({
    id: 'one-app', dur: 8.5, slides: [[0, SLIDES.claude], [2, SLIDES.chatgpt], [3.3, SLIDES.grok], [4.6, SLIDES.openclaw]],
    words: [[.1, 1.9, 'Four AI apps?'], [2.1, 3.2, ['ChatGPT', WHT, 1.2]], [3.4, 4.5, ['Grok', WHT, 1.2]], [4.7, 5.7, ['OpenClaw', WHT, 1.2]], [5.8, 8, 'One is enough.']],
    shots: [{
      from: 0, on: 'phone', at: 'top', size: 1620, taps: [[2, 'chatgpt'], [3.3, 'grok'], [4.6, 'openclaw']].map(([at, spot]) => ({ at, spot, beside: [.03, .02] })),
      screen: (A, t, press) => {
        const a = t < 2.05 ? 'claude' : t < 3.35 ? 'chatgpt' : t < 4.65 ? 'grok' : 'openclaw', SAID = {
          claude: ['Make my notes shorter.', 'Done. Two pages are now half a page.\n\nI kept the dates, the names and the three open questions. The rest was said twice.'],
          chatgpt: ['Ideas for a rainy Sunday?', 'Three easy ones:\n\n1. Bake bread. It needs time, not skill.\n2. Watch a film nobody picked yet.\n3. Sort one drawer. Only one.'],
          grok: ['Explain black holes simply.', 'So much weight in so little space that not even light gets out.\n\nWe can\'t see one. We see what falls in, because it glows.'],
          openclaw: ['Is my server fine?', 'Yes. It has been up for 41 days.\n\nThe disk is 62% full, and last night\'s backup went through without errors.'],
        }[a];
        return A.phone({ screen: 'home', agent: a, t, chat: [{ me: true, text: SAID[0] }, { text: SAID[1] }], press: Object.fromEntries(AGENTS.map(n => [n, press(n)])) });
      },
    }],
  }),

  reel({
    id: 'who-said', dur: 10, note: TRY, slides: [[0, ROSE], [5, NIGHT]],
    words: [[.1, 2, 'What did', 'we agree on?'], [2.1, 4.9, 'It\'s written down.', 'With names.'], [5.1, 9, 'Your marks', ['are in there too.', YEL]]],
    sounds: [[1, 'pop'], [2.2, 'pop'], [3.4, 'pop'], [5.1, 'bell']],
    shots: [{
      from: 0, on: 'phone', at: 'top', size: 2040,
      screen: (A, t) => A.phone({ screen: 'recording', title: 'Garden plan', detail: 'Today · 24 min', people: ['You', 'Sam'], stars: 1, length: 1452, at: 0, scroll: 190 * ease(part(t, 1.6, 1.2)), lines: [
        { who: 'Sam', at: 12, time: '2:03 PM', text: 'Let’s put the tomatoes by the south wall. They get sun all day.', shown: appear(t, .9) },
        { who: 'You', at: 21, time: '2:03 PM', text: 'Good. I’ll pick up the wood for the beds on Friday.', star: t > 5, shown: appear(t, 2.1) },
        { who: 'Sam', at: 30, time: '2:04 PM', text: 'Then I’ll bring the soil on Saturday morning.', shown: appear(t, 3.3) },
        { who: 'You', at: 38, time: '2:04 PM', text: 'And coffee.', shown: appear(t, 4) }] }),
    }],
  }),

  reel({
    id: 'safe-stop', dur: 9, note: TRY, slides: [[0, '#A9252B'], [2.6, BLUE], [4.9, GREEN]],
    words: [[.1, 1.4, 'It\'s recording.'], [1.5, 2.55, 'Oops.'], [2.75, 4.8, 'It asks', 'once more.'], [5, 8, 'Nothing lost.']],
    sounds: [[5, 'tone']],
    shots: [{
      from: 0, on: 'record', taps: [{ at: 2.4, spot: 'stop', beside: [.05, .04] }, { at: 4.7, spot: 'cancel' }],
      screen: (A, t, press) => A.watch({ recording: { seconds: 2538 + t, marks: 2, stopping: t > 2.55 && t < 4.85 }, press: { stop: press('stop'), cancel: press('cancel') } }),
    }],
  }),

  reel({
    id: 'update', dur: 8.5, slides: [[0, BLUE], [4.6, GREEN]], sparks: 4.6,
    words: [[.1, 1.6, 'A new version?'], [1.7, 2.6, 'One tap.'], [2.7, 4.5, 'That\'s it.', 'Really.'], [4.75, 8, 'Up to date.']],
    sounds: [[4.6, 'chord']],
    shots: [{
      from: 0, on: 'phone', at: 'top', size: 1230, taps: [{ at: 2.2, spot: 'main', beside: [.2, .012] }],
      screen: (A, t, press) => { const done = t > 4.6; return A.phone({ screen: 'updates', t, press: { main: press('main') }, parts: [
        { icon: 'phoneSmall', name: 'Phone', detail: `Version ${done ? '0.2.5' : '0.2.4'}`, note: done ? null : '0.2.5 is ready', state: done ? 'good' : 'update' }, { icon: 'watch', name: 'Watch', detail: 'Version 0.2.5', state: 'good' }, { icon: 'computer', name: 'Computer', detail: 'Version 0.1.9', state: 'good' }],
        ...(t < 2.35 ? { button: 'Update phone' } : t < 4.1 ? { loading: ease(part(t, 2.4, 1.6)) } : done ? {} : { button: 'Installing…' }) }); },
    }],
  }),

  reel({
    id: 'speed-round', dur: 14, note: 'Android and Wear OS. Recording is experimental.', slides: [[0, PLUM], [1.5, ORANGE], [3.5, SLIDES.chatgpt], [5.5, BLUE], [8, '#9B7400'], [10.3, '#A9252B']],
    words: [[.05, 1.4, ['5 things', WHT, 1.25], 'your watch can do.'], [1.6, 3.4, '1. Ask Claude.'], [3.6, 5.4, '2. Then ChatGPT.'], [5.6, 7.9, '3. Say yes or no.'], [8.1, 10.2, '4. Hear who', 'wrote you.'], [10.4, 12.5, '5. Record', 'a meeting.']],
    sounds: [[2.9, 'release'], [6, 'buzz'], [8.3, 'pop'], [8.5, 'pop'], [8.7, 'pop'], [11.4, 'tone']],
    shots: [
      { from: 0, on: 'dial', clicks: [3.6], taps: [{ at: 1.9, until: 2.8, spot: [.62, .76] }], screen: (A, t) => { const Q = 'Any rain today?'; return t >= 1.9 && t < 2.8 ? A.you('claude', Q, heard(t, Q, 2, 2.6), .7, part(t, 1.9, .3)) : t >= 2.8 && t < 3.5 ? A.reply('claude', 'Not before six.', Q, part(t, 2.8, .3)) : A.watch({ pages, page: paged(t, [3.6]) }); } },
      { from: 5.5, on: 'allow', taps: [{ at: 7.1, spot: 'allow', beside: [.1, .03] }], screen: (A, t, press) => A.approval(press('allow'), 1 - part(t, 7.4, .25)) },
      { from: 8, on: 'talk', screen: (A, t) => A.watch({ pages: [{ type: 'messages', from: [['claude', 2], ['chatgpt', 1], ['openclaw', 1]].map(([agent, count], i) => ({ agent, count, shown: appear(t, 8.25 + i * .2) })) }], page: 0 }) },
      { from: 10.3, on: 'record', taps: [{ at: 11.4, spot: [.58, .44], name: 'record' }], screen: (A, t, press) => t < 11.5 ? A.record(press('record')) : A.recording(t - 11.5, 0, 0, 0) },
    ],
  }),

  reel({
    id: 'more', dur: 10, slides: [[0, SLIDES.claude], [3, TEAL]],
    words: [[.1, 1.5, 'Short answer', 'on the watch.'], [1.6, 3, 'Want it all?', 'Tap More.'], [3.2, 8.5, 'The rest is there.', 'Just turn the dial.']],
    sounds: [[3, 'tone']],
    shots: [{
      from: 0, on: 'dial', clicks: MORE, taps: [{ at: 2.75, spot: 'more', beside: SMALL }],
      screen: (A, t, press) => t < 2.95 ? A.watch({ ...one('claude', { stage: 'reply', reply: 'Pancakes for two: flour, milk, two eggs. Rest it, then fry.', more: true }), press: { more: press('more') } })
        : A.viewer({ agent: 'claude', scroll: paged(t, MORE) / MORE.length, items: [{ title: 'Pancakes for two' }, { item: '125 g flour' }, { item: '250 ml milk' }, { item: '2 eggs' }, { item: 'A pinch of salt' }, { words: 'Whisk it smooth and let it rest for 20 minutes.' }, { words: 'Fry in butter, one minute on each side.' }] }),
    }],
  }),

  reel({
    id: 'cards', dur: 9.5, slides: [[0, '#4A4FA8'], [2.6, SLIDES.claude], [5.2, BLUE]],
    words: [[.1, 2.5, 'A wall of text', 'on a watch?'], [2.7, 5.1, 'No. A table', 'you can read.'], [5.3, 8, 'And a link', 'you can tap.']],
    shots: [{
      from: 0, on: 'allow', taps: [{ at: 2.4, spot: 'more', beside: SMALL }, { at: 6.7, spot: 'link', beside: [.2, .03] }],
      swipes: [4.9], way: { from: [.72, .74], to: [.66, .34] },
      screen: (A, t, press) => t < 2.6 ? A.watch({ ...one('claude', { stage: 'reply', reply: 'Sales are up. Wednesday was the best day.', more: true }), press: { more: press('more') } })
        : A.viewer({ agent: 'claude', press: { link: press('link') }, scroll: swiped(t, [4.9], { from: [.72, .74], to: [.66, .34] }), items: [{ words: 'Sales are up.' }, { about: 'Sales', bars: [['Monday', '$420', .42], ['Tuesday', '$630', .63], ['Wednesday', '$1,002', 1]] }, { link: 'How we counted', site: 'example.com' }] }),
    }],
  }),

  reel({
    id: 'model', dur: 9.5, slides: [[0, GREEN], [3.1, PLUM], [6, BLUE]],
    words: [[.1, 1.4, 'Quick question?'], [1.5, 3, 'Small model.'], [3.2, 4.4, 'Real work?'], [4.5, 5.9, 'The big one.'], [6.1, 8, 'You choose.', 'For each agent.']],
    shots: [{
      from: 0, on: 'phone', at: 'top', taps: [{ at: 1.7, spot: 'haiku', beside: [.24, .012] }, { at: 4.7, spot: 'opus', beside: [.24, .012] }],
      screen: (A, t, press) => A.models({ agent: 'claude', on: t < 1.75 ? 'sonnet' : t < 4.75 ? 'haiku' : 'opus', press: { haiku: press('haiku'), opus: press('opus') }, list: [{ id: 'opus', name: 'Opus', about: 'Most capable for complex work' }, { id: 'sonnet', name: 'Sonnet', about: 'Best for everyday tasks', best: true }, { id: 'haiku', name: 'Haiku', about: 'Fastest for quick answers' }] }),
    }],
  }),

  reel({
    id: 'side-buttons', dur: 11, slides: [[0, TEAL], [3.4, ORANGE], [7.3, NIGHT]],
    words: [[.1, 1.6, 'The button', 'on the side?'], [1.7, 3.2, 'Make it talk.'], [3.7, 5.5, 'Press. Ask.'], [6, 7.2, 'Press. Sent.'], [7.4, 9.5, 'No screen', ['to touch.', YEL]]],
    sounds: [[6.6, 'release'], [7.4, 'chord'], [7.5, 'voice', 1.8]],
    shots: [{
      from: 0, on: 'phone', at: 'top', taps: [{ at: 2.3, spot: 'talk', beside: [.2, .012] }],
      screen: (A, t, press) => A.button({ title: 'Bottom button', at: 28, all: [-28, 28], on: t < 2.35 ? 'normal' : 'talk', press: { talk: press('talk') } }),
    }, {
      from: 3.4, on: 'talk', sway: -.25, buttons: [{ at: 4.4, i: 1 }, { at: 6.5, i: 1 }],
      screen: (A, t) => { const Q = 'When does the store close?', level = .35 + .65 * Math.abs(Math.sin(t * 9) * Math.cos(t * 5.3)); return t < 4.4 ? A.watch(one('claude')) : t < 4.8 ? A.watch(one('claude', { listening: true, level, byButton: true })) : t < 6.55 ? A.watch(one('claude', { listening: true, level, byButton: true, stage: 'you', from: 'logo', k: part(t, 4.8, .35), said: Q, saidShown: heard(t, Q, 4.8, 6.2) })) : t < 7.4 ? A.thinking('claude', Q, t) : A.reply('claude', 'At nine. You have two hours.', Q, part(t, 7.4, .35)); },
    }],
  }),

  reel({
    id: 'cover-screen', dur: 10, note: 'Android. Early test version.', slides: [[0, PLUM], [2.2, SLIDES.claude], [3.8, SLIDES.chatgpt], [5.3, NIGHT]],
    words: [[.1, 2.1, 'Phone closed?', 'Still in touch.'], [2.3, 3.7, 'Swipe.'], [3.9, 5.1, 'Swipe again.'], [5.4, 8.5, 'Tap one.', ['Hold to answer.', YEL]]],
    sounds: [[.6, 'bell'], [7.7, 'release']],
    shots: [{
      from: 0, on: 'cover', sway: .34, swipes: [2.3, 3.8], way: UP, taps: [{ at: 5.3, spot: 'card', beside: [.12, .08] }, { at: 6.4, until: 7.7, spot: 'talk', beside: [.1, .0] }],
      screen: (A, t) => t < 5.45 ? A.cover({ t, page: swiped(t, [2.3, 3.8], UP), cards: [{ inbox: [['claude', 2, REPORT], ['chatgpt', 1, 'I found three. The 2019 is the best deal.'], ['openclaw', 1, 'Backups ran fine this week.']] }, { agent: 'claude', isNew: true, reply: REPORT }, { agent: 'chatgpt', isNew: true, reply: 'I found three. The 2019 is the best deal. Want me to write to the seller?' }, { agent: 'openclaw', reply: 'Backups ran fine this week.' }, { agent: 'grok', reply: 'About 384,000 kilometers.' }] })
        : (Q => A.coverTalk({ agent: 'chatgpt', t, listening: t > 6.4 && t < 7.7, level: .4 + .6 * Math.abs(Math.sin(t * 9)), words: t < 6.5 ? 'I found three. The 2019 is the best deal. Want me to write to the seller?' : Q.slice(0, Math.max(3, heard(t, Q, 6.5, 7.5))) }))('Yes. Ask if it is still for sale.'),
    }],
  }),

  // Screens to tap, turn and tick (pull request 280). Each agent's "Interactive screens" switch is off at first; questions with two answers, Later and Stop need no switch.
  (() => {
    const clicks = [3.5, 4, 4.5, 5], ASK = 'Dinner on Friday. How many?', n = t => 2 + clicks.filter(c => t >= c).length;
    return reel({
      id: 'turn-to-set', dur: 10.5, slides: [[0, SLIDES.claude], [2.75, NIGHT], [7.4, GREEN]],
      words: [[.1, 2.6, 'It asks', 'how many.'], [2.9, 5.9, 'Turn the dial.'], [6, 7.3, 'Tap Set.'], [7.6, 10, 'Booked.', 'No typing.']],
      sounds: [[7.6, 'chord'], [7.7, 'voice', 1.6]],
      shots: [{
        from: 0, on: 'dial', clicks, taps: [{ at: 2.5, spot: 'open', beside: SMALL }, { at: 6.6, spot: 'set', beside: SMALL }],
        screen: (A, t, press) => {
          const lastClick = clicks.filter(c => t >= c).pop(), turn = { label: 'Guests', value: n(t), under: 'people', n: 12, lit: n(t), bump: lastClick ? 1 - part(t, lastClick, .25) : 0 };
          if (t < 6.85) return A.watch({ ...one('claude', { stage: 'reply', reply: ASK, open: 'Guests', screen: t > 2.6 ? { turn, shown: out(part(t, 2.62, .24)) * (1 - part(t, 6.75, .1)) } : null }), press: { open: press('open'), set: press('set') } });
          return t < 7.5 ? A.watch({ ...one('claude', { stage: 'you', said: 'Guests: 6' }), t }) : A.reply('claude', 'Booked. A table for six, Friday at 7.', 'Guests: 6', part(t, 7.5, .35));
        },
      }],
    });
  })(),

  (() => {
    const ticks = [3.3, 4.3, 5.3], LIST = ['Milk', 'Bread', 'Coffee beans'];
    return reel({
      id: 'tick-off', dur: 9.5, slides: [[0, SLIDES.chatgpt], [2.8, PLUM], [6.2, NIGHT]],
      words: [[.1, 2.7, 'Your list.', 'On your wrist.'], [2.9, 6.1, 'Tap. Tap. Tap.'], [6.4, 9, 'Hands stay', 'on the cart.']],
      shots: [{
        from: 0, on: 'allow', taps: [{ at: 2.3, spot: 'open', beside: SMALL }, ...ticks.map((at, i) => ({ at, spot: 'tick' + i, beside: [.2, .04] }))],
        screen: (A, t, press) => A.watch({
          ...one('chatgpt', { stage: 'reply', reply: 'Three things for the weekend.', open: 'Shopping', screen: t > 2.4 ? { title: 'Shopping', parts: LIST.map((tick, i) => ({ tick, on: out(part(t, ticks[i] + .05, .25)) })), buttons: [], shown: out(part(t, 2.42, .24)) } : null }),
          press: { open: press('open'), ...Object.fromEntries(LIST.map((_, i) => ['tick' + i, press('tick' + i)])) },
        }),
      }],
    });
  })(),

  (() => {
    const SAID = 'Rename all 300 holiday photos.', steps = [2.6, 3.8, 5];
    return reel({
      id: 'stop-it', dur: 10, slides: [[0, SLIDES.codex], [2.4, NIGHT], [6.5, ROSE]],
      words: [[.1, 2.3, 'A long job?'], [2.6, 5.4, 'Watch it go.', 'Step by step.'], [5.5, 6.4, 'Wrong folder?'], [6.7, 9.5, 'Tap Stop.', 'It stops.']],
      sounds: [[6.8, 'tone']],
      shots: [{
        from: 0, on: 'talk', taps: [{ at: 6.4, spot: 'stop', beside: SMALL }],
        screen: (A, t, press) => t < 6.6
          ? A.watch({ ...one('codex', { stage: 'you', said: SAID, job: t > 1.2 ? { done: steps.reduce((a, c) => a + ease(part(t, c, .5)), 0), total: 5 } : null }), t, press: { stop: press('stop') } })
          : A.reply('codex', 'Stopped.', SAID, part(t, 6.6, .35)),
      }],
    });
  })(),

  (() => {
    const Q = 'Deploy the new version now?';
    return reel({
      id: 'later', dur: 11, slides: [[0, ORANGE], [3, TEAL], [6.2, ORANGE], [8.3, GREEN]],
      words: [[.1, 1.5, 'Claude asks.'], [1.6, 2.9, 'Bad moment?'], [3.2, 6, 'Tap Later.', 'It waits.'], [6.4, 8.2, 'It asks again.'], [8.5, 10.5, 'One tap.', 'Done.']],
      sounds: [[.3, 'bell'], [6.3, 'bell'], [8.5, 'chord']],
      shots: [{
        from: 0, on: 'record', taps: [{ at: 2.9, spot: 'later', beside: SMALL }, { at: 8.2, spot: 'yes', beside: SMALL }],
        screen: (A, t, press) => {
          const ask = k => A.watch({ ...one('claude', { stage: 'reply', from: 'logo', k, reply: Q, choices: ['Yes', 'No'], later: true }), press: { later: press('later'), yes: press('yes') } });
          return t < 3.1 ? ask(part(t, .25, .35)) : t < 6.2 ? A.watch(one('claude', { stage: 'logo', from: 'reply', k: part(t, 3.1, .35), reply: Q })) : t < 8.4 ? ask(part(t, 6.2, .35)) : t < 9 ? A.watch({ ...one('claude', { stage: 'you', said: 'Yes' }), t }) : A.reply('claude', 'Deploying now. I\'ll tell you when it\'s live.', 'Yes', part(t, 9, .35));
        },
      }],
    });
  })(),

  (() => {
    const clicks = [5.1, 5.5, 5.9], hour = t => 18 + clicks.filter(c => t >= c).length * .5, at = t => { const h = hour(t); return [`${Math.floor(h) - 12}:${h % 1 ? '30' : '00'}`, Math.floor(h) - 11]; };
    return reel({
      id: 'ai-built-screen', dur: 12.5, slides: [[0, BLUE], [2.2, NIGHT], [8.9, GREEN]],
      words: [[.1, 2.1, 'Your AI', 'builds the screen.'], [2.4, 4.3, 'You just tap.'], [4.4, 6.9, 'Or turn.'], [7, 8.8, 'Send it back.'], [9.1, 12, 'Booked.', 'You said nothing.']],
      sounds: [[9.1, 'chord'], [9.2, 'voice', 1.8]],
      shots: [{
        from: 0, on: 'allow', clicks, taps: [{ at: 2.1, spot: 'open', beside: SMALL }, { at: 4.4, spot: 'value1', beside: [.2, .04] }, { at: 6.7, spot: 'set', beside: SMALL }, { at: 8.3, spot: 'send', beside: SMALL }],
        screen: (A, t, press) => {
          if (t > 8.55) return t < 9.1 ? A.watch({ ...one('claude', { stage: 'you', said: 'Guests: 4\nAt: 7:30 PM\nBook it' }), t }) : A.reply('claude', 'Booked. Four people, 7:30, inside.', '', part(t, 9.1, .35));
          const [value, lit] = at(t), lastClick = clicks.filter(c => t >= c).pop(), turning = t > 4.55 && t < 6.9;
          const form = { title: 'Dinner', parts: [{ label: 'Guests', value: '4 people' }, { label: 'At', value: `${value} PM` }, { label: 'Table', value: 'Inside' }], buttons: ['Book it'], scroll: ease(part(t, 7.2, .7)), shown: out(part(t, 2.22, .24)) };
          const screen = t < 2.2 ? null : turning ? { turn: { label: 'At', value, under: 'PM', n: 12, lit, bump: lastClick ? 1 - part(t, lastClick, .25) : 0 } } : form;
          return A.watch({ ...one('claude', { stage: 'reply', reply: 'Shall I book it?', open: 'Dinner', screen }), press: Object.fromEntries(['open', 'value1', 'set', 'send'].map(n => [n, press(n)])) });
        },
      }],
    });
  })(),

  reel({
    id: 'slide-on-phone', dur: 10, slides: [[0, SLIDES.claude], [2.4, NIGHT], [7.2, GREEN]],
    words: [[.1, 2.3, 'Same screen.', 'On your phone.'], [2.6, 5.2, 'Slide.'], [5.3, 7.1, 'Pick.'], [7.4, 9.5, 'Book it.']],
    sounds: [[7.5, 'chord']],
    shots: [{
      from: 0, on: 'phone', at: 'end', taps: [{ at: 3, until: 4.6, spot: 'slide1' }, { at: 5.7, spot: 'pick1', beside: SMALL }, { at: 7.2, spot: 'send', beside: SMALL }],
      screen: (A, t, press) => {
        const g = Math.round(mix(4, 6, ease(part(t, 3.2, 1.2)))), slide = mix(.27, .45, ease(part(t, 3.2, 1.2)));
        const card = { parts: [{ title: 'Dinner' }, { label: 'Guests', value: `${g} people`, slide }, { label: 'At', value: '7:00 PM', slide: .79 }, { label: 'Table', pick: ['Inside', 'Outside'], on: t > 5.8 ? 1 : 0 }], buttons: ['Book it', 'Not now'] };
        const sent = t > 7.35;
        return A.phone({ screen: 'home', agent: 'claude', t, typing: sent && t < 8.2, chat: [{ me: true, text: 'Dinner on Friday?' }, { text: 'Shall I book it?', screen: card }, ...(sent ? [{ me: true, text: `Guests: 6 people\nAt: 7:00 PM\nTable: Outside\nBook it`, shown: out(part(t, 7.35, .3)) }] : []), ...(t > 8.2 ? [{ text: 'Booked. Six people, Friday at 7, outside.', shown: out(part(t, 8.2, .35)) }] : [])], press: { pick1: press('pick1'), send: press('send') } });
      },
    }],
  }),
];
