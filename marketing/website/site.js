{
// Which agents show their official logo; the others show letters.
// 'cleared': only those whose owner allows it, marked ok below (use this in public). 'all', or 'letters' for none.
const LOGOS = 'cleared';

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
  hermes:  {name:'Hermes Agent', how:'Computer or server', testing:1, letter:'H', color:'#b08d22', bg:'#0d1117', logo:1},
  gemini:  {name:'Gemini', how:'Free Google key', testing:1, letter:'Ge', color:'#4a86e8', bg:'#1e1f20', logo:.62},
  openrouter:{name:'OpenRouter', how:'Many models', testing:1, letter:'OR', color:'#7a72e0', bg:'#fff', logo:.6, line:1, ok:1},
  codex:   {name:'Codex', how:'ChatGPT Plus or Pro', letter:'Cx', color:'#0d0d0d', bg:'#FFFFFF', logo:1.0, line:1},
  elevenlabs:{name:'ElevenLabs', how:'Voices, your own key', letter:'11', color:'#0d1117', bg:'#FFFFFF', logo:1.0, line:1},
};
const $ = s => document.querySelector(s);
const real = a => a.logo && (LOGOS === 'all' || LOGOS === 'cleared' && a.ok);
const badge = id => { const a = A[id];
  return real(a) ? `<span class="badge" style="--bg:${a.bg};--fit:${a.logo}${a.line ? ';box-shadow:inset 0 0 0 1.5px #dfe2e7' : ''}"><img src="logos/${id}.svg" alt=""></span>`
                 : `<span class="badge" style="--bg:${a.color};--fg:#fff${a.letter.length > 2 ? ';font-size:calc(var(--s,48px)*.3)' : ''}">${a.letter}</span>` };
const face = id => { const a = A[id], r = real(a);
  return `<span class="face" style="--bg:${r ? a.bg : a.color};--fg:#fff;--ink2:${r ? a.ink : '#fff'};${r ? `--w:${a.face[0]};--y:${a.face[1] * 100}%` : ''}">${r ? `<img src="logos/${id}.svg" alt="" draggable="false">` : `<b>${a.letter}</b>`}<small>Hold to talk to ${a.name}</small></span>` };

$('#agents').innerHTML = ['claude', 'chatgpt', 'codex', 'grok', 'copilot', 'openclaw', 'hermes', 'gemini', 'openrouter', 'elevenlabs']
  .map(id => `<li>${badge(id)}<span>${A[id].name}<small>${A[id].how}</small>${A[id].testing ? '<em>In testing</em>' : ''}</span></li>`).join('');

// ---- the watch you can try
const dial = $('.dial'), scr = $('#screen'), ring = $('.turn'), order = ['claude', 'chatgpt', 'grok', 'openclaw'];
let at = 0, turned = 0, mode = 'face', timers = [], touched = false;
const later = (f, ms) => timers.push(setTimeout(f, ms));
const stop = () => { timers.forEach(clearTimeout); timers = []; };
const show = (html, m) => { mode = m; scr.innerHTML = html; };
const home = () => { stop(); scr.classList.remove('on'); show(face(order[at]), 'face'); };
const label = () => { scr.setAttribute('aria-label', `Hold to talk to ${A[order[at]].name}`); [...dial.children].forEach((b, i) => b.setAttribute('aria-pressed', i === at)); };
function turn(to) {
  const n = order.length, step = ((to - at) % n + n) % n; if (!step) return home();
  turned += (step > n / 2 ? step - n : step) * 30; at = (at + step) % n;
  ring.style.transform = `rotate(${turned}deg)`; scr.style.setProperty('--ring', A[order[at]].ring); label(); home();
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
dial.innerHTML = order.map(id => `<button aria-label="${A[id].name}">${badge(id)}</button>`).join('');
[...dial.children].forEach((b, i) => b.onclick = () => { touched = true; turn(i); });
scr.style.setProperty('--ring', A.claude.ring); label(); home();

let x0 = 0, swiped = false;
scr.onpointerdown = e => { if (e.button) return; touched = true; x0 = e.clientX; swiped = false; scr.setPointerCapture(e.pointerId); hold(); };
scr.onpointermove = e => { if (mode === 'you' && Math.abs(e.clientX - x0) > 40) { swiped = true; turn(at + (e.clientX < x0 ? 1 : -1)); } };
scr.onpointerup = () => { if (!swiped) release(); };
scr.onpointercancel = home;
scr.oncontextmenu = e => e.preventDefault();
scr.onkeydown = e => {
  if (e.key === 'ArrowRight' || e.key === 'ArrowLeft') { touched = true; turn(at + (e.key === 'ArrowRight' ? 1 : -1)); }
  if (e.key === ' ' || e.key === 'Enter') { e.preventDefault(); touched = true; if (!e.repeat) hold(); }
};
scr.onkeyup = e => { if (e.key === ' ' || e.key === 'Enter') release(); };
scr.onblur = () => { if (mode === 'you') home(); };
// once by itself, so that people see what it does
if (!matchMedia('(prefers-reduced-motion:reduce)').matches) setTimeout(() => { if (!touched) { hold(); release(); } }, 1800);

// ---- the other screens
const allow = $('#allow');
const asks = () => { allow.innerHTML = `<div class="need"><span>Mail needs your OK</span>Send an email<p>“Hi Sam, are we still on for Saturday at 9?”</p><button class="yes">Allow</button><button>Deny</button></div>`;
  const [yes, no] = allow.querySelectorAll('button'); const end = (t, c) => { allow.innerHTML = `<div class="need ${c} in" role="status">${t}</div>`; setTimeout(asks, 2600); };
  yes.onclick = () => end('Allowed', 'done'); no.onclick = () => end('Denied', 'no'); };
asks();
const msg = ([id, t, m, q]) => `<div class="msg">${badge(id)}<div><b>${A[id].name}<time>${t}</time></b><p>${m}</p>${q ? `<em>${q}</em>` : ''}</div></div>`;
$('#inbox').innerHTML = `<h4><svg viewBox="0 0 24 24" aria-hidden="true"><path d="M15 5l-7 7 7 7"/></svg>Inbox</h4>
  <h5>Today<span>Mark all read</span></h5><div class="new">${[
    ['claude', '9:41 AM', 'The hotel wants an answer today. Should I book it?', 'Needs your answer'],
    ['chatgpt', '9:12 AM', 'I found three. The 2019 is the best deal.']].map(msg).join('')}</div>
  <h5>Yesterday</h5><div>${[
    ['claude', '6:30 PM', 'The report is ready. I checked all 14 pages.'],
    ['openclaw', '4:10 PM', 'The backup finished. No errors.']].map(msg).join('')}</div>`;

const rec = $('#recorder'); let secs = 749, stars = 1, paused = false;
const clock = () => `${Math.floor(secs / 60)}:${String(secs % 60).padStart(2, '0')}`;
rec.innerHTML = `<div class="time"><span><i></i><b>Recording</b></span><strong>${clock()}</strong><button><u>★</u> Highlight · <b>${stars}</b></button><p><button>Pause</button><button class="end">Stop</button></p></div>`;
const [mark, rest, end] = rec.querySelectorAll('button');
const halt = on => { paused = on; rec.querySelector('span b').textContent = on ? 'Paused' : 'Recording'; rest.textContent = on ? 'Resume' : 'Pause'; rec.classList.toggle('off', on); };
mark.onclick = () => mark.querySelector('b').textContent = ++stars;
rest.onclick = () => halt(!paused);
end.onclick = () => { secs = 0; stars = 0; mark.querySelector('b').textContent = 0; rec.querySelector('strong').textContent = clock(); halt(false); };
setInterval(() => { if (!paused) rec.querySelector('strong').textContent = (secs++, clock()); }, 1000);

// ---- short films, loaded only when asked for
const box = $('#demo-box'), film = box.querySelector('video');
document.querySelectorAll('[data-demo]').forEach(b => b.onclick = () => { film.src = `media/${b.dataset.demo}.mp4`; box.showModal(); film.play().catch(() => {}); });
box.onclick = e => { if (e.target !== film) box.close(); };
box.onclose = () => { film.pause(); film.removeAttribute('src'); film.load(); };

$('#path').innerHTML = [
  ['Watch', 'Hold and talk', '<circle cx="12" cy="12" r="6"/><path d="M9 6.8 9.6 2h4.8l.6 4.8M9 17.2l.6 4.8h4.8l.6-4.8"/>'],
  ['Phone', 'Sets everything up', '<rect x="6.5" y="2" width="11" height="20" rx="2.5"/><path d="M11 18.5h2"/>'],
  ['Relay', 'Passes messages on', '<path d="M7 18.5a4.5 4.5 0 0 1-.4-9A6 6 0 0 1 18 10.800a3.9 3.9 0 0 1-.5 7.700z"/>'],
  ['Your computer', 'Runs your agents', '<rect x="4" y="4.5" width="16" height="11" rx="1.5"/><path d="M2 19.500h20"/>'],
  ['Your agents', 'Do the work', '<path d="M12 3v4M12 17v4M3 12h4M17 12h4M6 6l2.5 2.500M15.5 15.5 18 18M18 6l-2.5 2.500M8.5 15.5 6 18"/>'],
].map(([n, d, i]) => `<li><span><svg viewBox="0 0 24 24" aria-hidden="true">${i}</svg></span><b>${n}</b><small>${d}</small></li>`).join('');

// an ornament, not a code that opens anything
const eye = (i, j) => { const f = (a, b) => i >= a && i < a + 7 && j >= b && j < b + 7 ? Math.max(Math.abs(i - a - 3), Math.abs(j - b - 3)) : -1; return Math.max(f(0, 0), f(14, 0), f(0, 14)); };
const near = (i, j) => (i < 8 || i > 12) && (j < 8 || j > 12) && !(i > 12 && j > 12);
let dots = '';
for (let i = 0; i < 21; i++) for (let j = 0; j < 21; j++) { const e = eye(i, j); if (e >= 0 ? e !== 2 : !near(i, j) && Math.sin(i * 91.7 + j * 47.3) * 9973 % 1 > .05) dots += `M${i} ${j}h1.03v1.03h-1.03z`; }
$('#code').innerHTML = `<svg viewBox="0 0 21 21" aria-hidden="true"><path d="${dots}"/></svg>`;

const os = [...document.querySelectorAll('.os button')], cmd = $('#cmd'), copy = $('#copy');
const pick = b => { os.forEach(o => o.setAttribute('aria-pressed', o === b)); cmd.textContent = b.dataset.cmd; };
os.forEach(b => b.onclick = () => pick(b));
if (/Win/.test(navigator.userAgent)) pick(os[1]);
copy.onclick = async () => { try { await navigator.clipboard.writeText(cmd.textContent); copy.textContent = 'Copied'; } catch { getSelection().selectAllChildren(cmd); copy.textContent = 'Selected'; } setTimeout(() => copy.textContent = 'Copy', 1600); };
}
