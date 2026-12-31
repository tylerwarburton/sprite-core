// The videos page. list.js (made by tools/ads.py) holds the list; #name in the address shows one video by itself.
const ads = window.ADS ?? [], el = id => document.getElementById(id);
const make = (tag, props = {}, ...kids) => { const n = Object.assign(document.createElement(tag), props); n.append(...kids); return n; };
const groups = [...new Set(ads.map(a => a.group))];
if (ads.length) el('groups').replaceChildren(...groups.flatMap(g => {
  const mine = ads.filter(a => a.group === g), wide = mine.every(a => a.wide);
  return [make('h2', { textContent: g }), make('div', { className: wide ? 'grid wide' : 'grid' }, ...mine.map(a => make('a', { className: 'card', href: '#' + a.id },
    make('img', { src: `media/${a.id}.webp`, alt: '', loading: 'lazy', width: a.wide ? 640 : 360, height: a.wide ? 360 : 640 }),
    make('b', { textContent: a.title }), make('small', { textContent: a.secs + ' seconds' }))))];
}));
function show() {
  const ad = ads.find(a => a.id === decodeURIComponent(location.hash.slice(1))), film = el('film');
  el('all').hidden = !!ad; el('one').hidden = !ad;
  if (!ad) { film.pause(); film.removeAttribute('src'); film.load(); document.title = 'OpenComs videos'; return; }
  el('one').className = ad.wide ? 'wide' : '';
  film.poster = `media/${ad.id}.webp`; film.src = `media/${ad.id}.mp4`;
  el('title').textContent = ad.title; el('line').textContent = ad.line; document.title = ad.title + ' · OpenComs';
  scrollTo(0, 0);
}
addEventListener('hashchange', show); show();
el('copy').addEventListener('click', async e => {
  try { await navigator.clipboard.writeText(location.href); e.target.textContent = 'Copied'; } catch { e.target.textContent = location.href; }
  setTimeout(() => { e.target.textContent = 'Copy link'; }, 2000);
});
