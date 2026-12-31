{
// Which agents show their official logo; the others show letters.
// 'all' (the live site), 'cleared': only those whose owner allows it, marked ok below, or 'letters' for none.
const LOGOS = 'all';

// logo: size in a badge; face: its size and height on the watch, as in characters/logos/logos.json.
const A = {
  claude:  {name:'Claude', how:'Pro, Max or Team', letter:'C', color:'#d97757', bg:'#f5f4ed', ink:'#a8482a', ring:'#e88468', logo:.58, face:[.76,.44],
            ask:"What's left on my calendar today?", say:'Two things: the dentist at 3, and dinner with Sam at 7.'},
  chatgpt: {name:'ChatGPT', how:'Plus or Pro', letter:'GPT', color:'#10a37f', bg:'#0d0d0d', ink:'#fff', ring:'#f2f2f2', logo:1, face:[1.5,.44],
            ask:'Which earbuds last longest on a flight?', say:'I compared three. The first pair runs 11 hours.'},
  grok:    {name:'Grok', how:'X, SuperGrok or Cursor', letter:'Gr', color:'#8e98a8', bg:'#050505', ink:'#fff', ring:'#c5ccd6', logo:1, face:[.86,.43],
            ask:'What are people saying about the game?', say:'Mostly the last-minute goal. Want the short version?'},
  openclaw:{name:'OpenClaw', how:'Computer or server', letter:'OC', color:'#ef5058', bg:'#1a1a1f', ink:'#ff7a7a', ring:'#ff6b6b', logo:.74, face:[.84,.45],
            ask:'Did the backup finish?', say:'Yes, at 4:10 this morning. No errors.'},
  copilot: {name:'GitHub Copilot', how:'Free, Pro or Pro+', testing:1, letter:'Co', color:'#2f8fd8', bg:'#24292f', logo:.6},
  hermes:  {name:'Hermes Agent', how:'Computer or server', testing:1, letter:'H', color:'#b08d22', bg:'#0d1117', logo:1, ink:'#fff', ring:'#e3c04a', face:[.78,.42],
            ask:'Is the server full?', say:'Half full. I can clear the old logs.'},
  gemini:  {name:'Gemini', how:'Free Google key', testing:1, letter:'Ge', color:'#4a86e8', bg:'#1e1f20', logo:.62, ink:'#d7e2ff', ring:'#8ab4f8', face:[.58,.41],
            ask:'How long do I boil the eggs?', say:'Seven minutes for a soft yolk.'},
  openrouter:{name:'OpenRouter', how:'Many models', testing:1, letter:'OR', color:'#7a72e0', bg:'#fff', logo:.6, line:1, ok:1},
  codex:   {name:'Codex', how:'ChatGPT Plus or Pro', letter:'Cx', color:'#0d0d0d', bg:'#FFFFFF', logo:1.0, line:1, ink:'#0d0d0d', ring:'#5b6068', face:[1.5,.44],
            ask:'Did the tests pass?', say:'All 48. The pull request is ready for you.'},
  opencode:{name:'OpenCode', how:'Go or free models', testing:1, letter:'Oc', color:'#3b3f46', bg:'#000000', logo:0.5, ink:'#fff', ring:'#c5ccd6', face:[.42,.41],
            ask:'Fix the typo on the home page.', say:'Fixed. Do you want to see the change?'},
  kimi:{name:'Kimi Code', how:'Kimi membership', testing:1, letter:'K', color:'#5468ff', bg:'#000000', logo:1.0, ext:'png'},
  ollama:{name:'Ollama', how:'Your own models', testing:1, letter:'Ol', color:'#5b6068', bg:'#FFFFFF', logo:0.68, line:1, ext:'png'},
  lmstudio:{name:'LM Studio', how:'Your own models', testing:1, letter:'LM', color:'#6b5bd6', bg:'#FFFFFF', logo:0.62, line:1, ok:1},
};
const $ = s => document.querySelector(s);
const real = a => a.logo && (LOGOS === 'all' || LOGOS === 'cleared' && a.ok);
const badge = id => { const a = A[id];
  return real(a) ? `<span class="badge" style="--bg:${a.bg};--fit:${a.logo}${a.line ? ';box-shadow:inset 0 0 0 1.5px #dfe2e7' : ''}"><img src="logos/${id}.${a.ext || 'svg'}" alt=""></span>`
                 : `<span class="badge" style="--bg:${a.color};--fg:#fff${a.letter.length > 2 ? ';font-size:calc(var(--s,48px)*.3)' : ''}">${a.letter}</span>` };
const face = id => { const a = A[id], r = real(a);
  return `<span class="face" style="--bg:${r ? a.bg : a.color};--fg:#fff;--ink2:${r ? a.ink : '#fff'};${r ? `--w:${a.face[0]};--y:${a.face[1] * 100}%` : ''}">${r ? `<img src="logos/${id}.${a.ext || 'svg'}" alt="" draggable="false">` : `<b>${a.letter}</b>`}<small>${a.testing ? `${a.name}, in testing` : `Hold to talk to ${a.name}`}</small></span>` };

const row = id => `<li>${badge(id)}${A[id].name}</li>`;
$('#agents').innerHTML = ['claude', 'chatgpt', 'codex', 'grok', 'openclaw'].map(row).join('');
$('#testing').innerHTML = ['copilot', 'gemini', 'opencode', 'kimi', 'openrouter', 'hermes', 'ollama', 'lmstudio'].map(row).join('');

// ---- the watch you can try
const hero = $('.hero'), dial = $('.dial'), scr = $('#screen'), ring = $('.turn'), order = ['claude', 'chatgpt', 'grok', 'openclaw', 'codex', 'gemini', 'opencode', 'hermes'];
let at = 0, turned = 0, mode = 'face', timers = [], tour;
const later = (f, ms) => timers.push(setTimeout(f, ms));
const stop = () => { timers.forEach(clearTimeout); timers = []; };
const show = (html, m) => { mode = m; scr.innerHTML = html; };
const home = () => { stop(); scr.classList.remove('on'); show(face(order[at]), 'face'); };
const label = () => { scr.setAttribute('aria-label', `Hold to talk to ${A[order[at]].name}`); [...dial.children].forEach((b, i) => b.setAttribute('aria-pressed', i === at)); };
function turn(to) {
  const n = order.length, step = ((to - at) % n + n) % n; if (!step) return home();
  turned += (step > n / 2 ? step - n : step) * 30; at = (at + step) % n;
  ring.style.transform = `rotate(${turned}deg)`; scr.style.setProperty('--ring', A[order[at]].ring); hero.dataset.agent = order[at]; label(); home();
}
let down = 0;
function hold() {
  if (mode === 'you') return; stop(); down = Date.now(); scr.classList.add('on'); show(face(order[at]), 'you');
  scr.querySelector('small').textContent = 'Let go to send';
  const words = A[order[at]].ask.split(' ');
  later(() => { scr.innerHTML = `<span class="words you"><p>${words.map(w => `<i>${w} </i>`).join('')}</p><small>Let go to send</small></span>`;
    [...scr.querySelectorAll('i')].forEach((w, i) => later(() => w.classList.add('up'), 60 + i * 130)); }, 450);
}
function release() {
  if (mode !== 'you') return; const a = A[order[at]], need = 700 + a.ask.split(' ').length * 130;
  mode = 'sending'; // a quick tap still hears the whole question
  later(() => { scr.classList.remove('on'); show(`<span class="words busy"><p>${a.ask}</p><small>Thinking…</small></span>`, 'busy');
    later(() => { show(`<span class="words in"><p>${a.say}</p><span class="bars">${[0, .3, .15, .45, .1, .35, .2].map(d => `<i style="animation-delay:-${d}s"></i>`).join('')}</span></span>`, 'answer'); later(home, 6500); }, 1300);
  }, Math.max(0, need - (Date.now() - down)));
}
dial.innerHTML = order.map(id => `<button type="button" aria-label="${A[id].name}">${badge(id)}</button>`).join('');
[...dial.children].forEach((b, i) => b.onclick = () => { rest(); turn(i); });
scr.style.setProperty('--ring', A.claude.ring); label(); home();

let x0 = 0, swiped = false;
scr.onpointerdown = e => { if (e.button) return; rest(); x0 = e.clientX; swiped = false; scr.setPointerCapture(e.pointerId); hold(); };
scr.onpointermove = e => { if (mode === 'you' && Math.abs(e.clientX - x0) > 40) { swiped = true; turn(at + (e.clientX < x0 ? 1 : -1)); } };
scr.onpointerup = () => { if (!swiped) release(); };
scr.onpointercancel = home;
scr.oncontextmenu = e => e.preventDefault();
scr.onkeydown = e => {
  if (e.key === 'ArrowRight' || e.key === 'ArrowLeft') { rest(); turn(at + (e.key === 'ArrowRight' ? 1 : -1)); }
  if (e.key === ' ' || e.key === 'Enter') { e.preventDefault(); rest(); if (!e.repeat) hold(); }
};
scr.onkeyup = e => { if (e.key === ' ' || e.key === 'Enter') release(); };
scr.onblur = () => { if (mode === 'you') home(); };
// The dial goes round by itself, until someone touches it. It waits while it is out of sight.
const spin = $('#spin');
const rest = () => { clearInterval(tour); tour = 0; spin.textContent = 'Turn the dial'; spin.setAttribute('aria-pressed', true); };
const go = () => { clearInterval(tour); spin.textContent = 'Pause the dial'; spin.setAttribute('aria-pressed', false);
  tour = setInterval(() => { if (!document.hidden && scrollY < innerHeight / 2 && mode === 'face') turn(at + 1); }, 2600); };
spin.onclick = () => { if (tour) rest(); else { turn(at + 1); go(); } };
if (matchMedia('(prefers-reduced-motion:reduce)').matches) rest(); else go();

// ---- the other screens
const allow = $('#allow');
const asks = () => { allow.innerHTML = `<div class="need"><span>${badge('openclaw')}OpenClaw</span><b>Send an email</b><p>To: sam@example.com<br>Hi Sam, are we still on for Saturday at 9? I’ll bring the coffee.</p><div><button type="button">Deny</button><button type="button" class="yes">Allow</button></div><small>Later</small></div>`;
  const [no, yes] = allow.querySelectorAll('button'); const end = (t, c) => { allow.innerHTML = `<div class="need ${c} in" role="status">${t}</div>`; setTimeout(asks, 2600); };
  yes.onclick = () => end('Allowed', 'done'); no.onclick = () => end('Denied', 'no'); };
asks();
const msg = ([id, t, m, q]) => `<div class="msg">${badge(id)}<div><b>${A[id].name}<time>${t}</time></b><p>${m}</p>${q ? `<em>${q}</em>` : ''}</div></div>`;
$("#inbox").innerHTML = `<div><h4><svg viewBox="0 0 24 24" aria-hidden="true"><path d="M15 5l-7 7 7 7"/></svg>Inbox</h4>
  <h5>Today<span>Mark all read</span></h5><div class="new">${[
    ['claude', '9:41 AM', 'The hotel wants an answer today. Should I book it?', 'Needs your answer'],
    ['chatgpt', '9:12 AM', 'I found three. The 2019 is the best deal.']].map(msg).join('')}</div>
  <h5>Yesterday</h5><div>${[
    ['claude', '6:30 PM', 'The report is ready. I checked all 14 pages.'],
    ['openclaw', '4:10 PM', 'The backup finished. No errors.']].map(msg).join('')}</div></div>`;

$('#mini-inbox').innerHTML = $('#inbox').innerHTML;
$('#mini').innerHTML = face('claude');
$('#crew').innerHTML = ['claude', 'chatgpt', 'codex', 'grok', 'openclaw'].map(badge).join('');

const rec = $('#recorder'); let secs = 749, stars = 1, paused = false;
const clock = () => `${Math.floor(secs / 60)}:${String(secs % 60).padStart(2, '0')}`;
rec.innerHTML = `<div class="time"><span><i></i><b>Recording</b></span><strong>${clock()}</strong><button type="button"><u>★</u> Highlight <b>${stars}</b></button><p><button type="button">Pause</button><button type="button" class="end">Stop</button></p></div>`;
const [mark, wait, end] = rec.querySelectorAll('button');
const halt = on => { paused = on; rec.querySelector('span b').textContent = on ? 'Paused' : 'Recording'; wait.textContent = on ? 'Resume' : 'Pause'; rec.classList.toggle('off', on); };
mark.onclick = () => mark.querySelector('b').textContent = ++stars;
wait.onclick = () => halt(!paused);
end.onclick = () => { secs = 0; stars = 0; mark.querySelector('b').textContent = 0; rec.querySelector('strong').textContent = clock(); halt(false); };
setInterval(() => { if (!paused) rec.querySelector('strong').textContent = (secs++, clock()); }, 1000);

// the slides cover each other, so a button reached with the keyboard brings its own slide back
const deck = [...document.querySelectorAll('.slide')];
deck.forEach((s, i) => s.addEventListener('focusin', e => { if (e.target.matches(':focus-visible') && getComputedStyle(s).position === 'sticky') scrollTo(0, s.parentElement.offsetTop + deck.slice(0, i).reduce((h, d) => h + d.offsetHeight, 0)); }));

// ---- the films, loaded only when asked for
const box = $('#demo-box'), film = box.querySelector('video'), blocked = $('#blocked');
document.querySelectorAll('[data-demo]').forEach(b => b.onclick = () => { blocked.hidden = true; film.hidden = false; film.src = `media/${b.dataset.demo}.mp4?v=2`; box.showModal(); film.play().catch(() => {}); });
film.onerror = () => { if (film.hasAttribute('src')) { film.hidden = true; blocked.hidden = false; } };
box.onclick = e => { if (e.target !== film) box.close(); };
box.onclose = () => { if (box.open) return; film.pause(); film.removeAttribute('src'); film.load(); }; // comes late: the next film may be open already
const launch = $('.film video'), start = $('#start');
start.onclick = () => { start.hidden = true; launch.play().catch(() => {}); };
launch.onplay = () => { start.hidden = true; };
launch.addEventListener('error', () => { start.hidden = true; const p = blocked.cloneNode(true); p.id = ''; p.hidden = false; launch.replaceWith(p); }, true);

const os = [...document.querySelectorAll('.os button')], cmd = $('#cmd'), copy = $('#copy');
const pick = b => { os.forEach(o => o.setAttribute('aria-pressed', o === b)); cmd.textContent = b.dataset.cmd; };
os.forEach(b => b.onclick = () => pick(b));
if (/Win/.test(navigator.userAgent)) pick(os[1]);
copy.onclick = async () => { try { await navigator.clipboard.writeText(cmd.textContent); copy.textContent = 'Copied'; } catch { getSelection().selectAllChildren(cmd); copy.textContent = 'Selected'; } setTimeout(() => copy.textContent = 'Copy', 1600); };
}
