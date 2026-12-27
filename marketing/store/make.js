// node make.js [picture] [--letters]: reads layers/ (from devices.py) and screens/, writes out/logos/, or out/letters/ with letters instead of company logos.
const { chromium } = require('playwright'), fs = require('fs'), path = require('path'), http = require('http'), { execFileSync } = require('child_process');
process.chdir(__dirname);
const args = process.argv.slice(2), letters = args.includes('--letters'), only = args.find(a => a !== '--letters'), set = letters ? 'letters' : 'logos';
const cfg = JSON.parse(fs.readFileSync('pictures.json')), root = path.join(__dirname, '../..'), out = `out/${set}`;
const TYPES = { '.js': 'text/javascript', '.png': 'image/png', '.html': 'text/html' };
const flat = (from, to) => execFileSync('ffmpeg', ['-v', 'error', '-y', '-i', from, '-pix_fmt', 'rgb24', to]); // the stores refuse see-through pictures
const srv = http.createServer((q, r) => fs.readFile(path.join(root, path.normalize('/' + q.url.split('?')[0])), (e, b) => {
  r.writeHead(e ? 404 : 200, { 'content-type': TYPES[path.extname(q.url.split('?')[0])] ?? 'application/octet-stream' });
  r.end(b);
}));
srv.listen(0, async () => {
  const b = await chromium.launch(), pg = await b.newPage({ viewport: { width: 2000, height: 3000 } });
  pg.on('pageerror', e => console.log('ERR', e.message));
  await pg.goto(`http://localhost:${srv.address().port}/marketing/store/index.html`);
  for (const d of ['phone', 'watch', 'wide']) fs.mkdirSync(`${out}/${d}`, { recursive: true });
  const save = async f => { await pg.locator('#p').screenshot({ path: '/tmp/_s.png' }); flat('/tmp/_s.png', f); };
  for (const o of cfg.phone) if (!o.extra && (!only || only === o.name)) { await pg.evaluate(([o, s]) => phone(o, s), [o, set]); await save(`${out}/phone/${o.name}.png`); }
  for (const o of cfg.phone) if (!only || only === o.name) { await pg.evaluate(([o, s]) => wide(o, s, 1800, 1200), [o, set]); await save(`${out}/wide/${o.name}.png`); }
  if (!only) for (const [n, w, h] of [['post-wide', 1920, 1080], ['post-square', 1440, 1440]]) { await pg.evaluate(([o, s, w, h]) => wide(o, s, w, h), [cfg.phone[0], set, w, h]); await save(`${out}/wide/${n}.png`); }
  if (!only || only === 'feature') { await pg.evaluate(l => feature(l), letters); await save(`${out}/feature-graphic.png`); }
  if (!only) cfg.watch.forEach((n, i) => flat(`screens/${letters ? n.replace('store-', 'letters-') : n}.png`, `${out}/watch/${i + 1}-${n.replace('store-watch-', '')}.png`));
  if (!only) { await pg.evaluate(([c, s]) => overview(c, s), [{ ...cfg, phone: cfg.phone.filter(o => !o.extra) }, set]); await save(`${out}/overview.png`); }
  await b.close();
  srv.close();
});
