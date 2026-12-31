// The videos page, and embed.html, which shows one video in a frame on another site. list.json (made by tools/ads.py) holds the list; #name in the address shows one video by itself and starts it.
const el = id => document.getElementById(id), film = el('film'), sound = el('sound'), framed = document.body.classList.contains('embed');
const make = (tag, props = {}, ...kids) => { const n = Object.assign(document.createElement(tag), props); n.append(...kids); return n; };
let ads = [];
const file = (ad, end) => `media/${ad.id}.${end}?v=${ad.v ?? 1}`;
function list() {
  if (!ads.length || framed) return;
  el('groups').replaceChildren(...[...new Set(ads.map(a => a.group))].flatMap(g => {
    const mine = ads.filter(a => a.group === g), wide = mine.every(a => a.wide);
    return [make('h2', { textContent: g }), make('div', { className: wide ? 'grid wide' : 'grid' }, ...mine.map(a => make('a', { className: 'card', href: '#' + a.id },
      make('img', { src: file(a, 'webp'), alt: '', loading: 'lazy', width: a.wide ? 640 : 360, height: a.wide ? 360 : 640 }),
      make('b', { textContent: a.title }), make('small', { textContent: a.secs + ' seconds' }))))];
  }));
}
async function start() { // with sound where the browser allows it, otherwise muted with a button for the sound
  film.muted = false; sound.hidden = true;
  try { await film.play(); } catch {
    film.muted = true;
    try { await film.play(); sound.hidden = false; } catch { film.muted = false; } // not even muted: the play button is there
  }
}
function show() {
  const ad = ads.find(a => a.id === decodeURIComponent(location.hash.slice(1)));
  if (framed) { if (ad) { film.poster = file(ad, 'webp'); film.src = file(ad, 'mp4'); film.title = ad.title; el('more').href = './#' + ad.id; start(); } return; }
  el('all').hidden = !!ad; el('one').hidden = !ad; sound.hidden = true; document.body.classList.toggle('single', !!ad);
  if (!ad) { film.pause(); film.removeAttribute('src'); film.load(); document.title = 'OpenComs videos'; return; }
  el('one').className = ad.wide ? 'wide' : '';
  film.poster = file(ad, 'webp'); film.src = file(ad, 'mp4');
  el('save').href = file(ad, 'mp4'); el('save').download = `opencoms-${ad.id}.mp4`;
  document.title = ad.title + ' · OpenComs';
  scrollTo(0, 0); start();
}
sound.addEventListener('click', () => { film.muted = false; sound.hidden = true; film.play().catch(() => {}); });
film.addEventListener('volumechange', () => { if (!film.muted) sound.hidden = true; });
addEventListener('hashchange', show);
const copies = (id, label, text) => el(id)?.addEventListener('click', async e => {
  try { await navigator.clipboard.writeText(text()); e.target.textContent = 'Copied'; } catch { e.target.textContent = 'Could not copy'; }
  setTimeout(() => { e.target.textContent = label; }, 2000);
});
copies('copy', 'Copy link', () => location.href);
fetch('list.json', { cache: 'no-cache' }).then(r => r.ok ? r.json() : []).catch(() => []).then(l => { ads = l; list(); show(); });
