// node make.js: draws list.json with every agent's logo into out/, and with letters into out/letters/ for places that forbid other companies' logos.
const { chromium } = require('playwright'), fs = require('fs'), path = require('path'), http = require('http');
process.chdir(__dirname);
const root = path.join(__dirname, '../..'), list = JSON.parse(fs.readFileSync('list.json'));
const TYPES = { '.png': 'image/png', '.svg': 'image/svg+xml', '.html': 'text/html' };
const srv = http.createServer((q, r) => fs.readFile(path.join(root, path.normalize('/' + q.url)), (e, b) => { r.writeHead(e ? 404 : 200, { 'content-type': TYPES[path.extname(q.url)] ?? 'text/plain' }); r.end(b); }));
srv.listen(0, async () => {
  const b = await chromium.launch(), pg = await b.newPage({ viewport: { width: 1920, height: 1400 }, deviceScaleFactor: 2 });
  await pg.goto(`http://localhost:${srv.address().port}/marketing/works-with/index.html`);
  for (const letters of [false, true]) for (const shape of ['wide', 'tall']) {
    await pg.evaluate(([l, s, x]) => draw(l, s, x), [list, shape, letters]);
    const dir = letters ? 'out/letters' : 'out';
    fs.mkdirSync(dir, { recursive: true });
    await pg.locator('#p').screenshot({ path: `${dir}/works-with-${shape}${letters ? '-letters' : ''}.png` });
  }
  await b.close();
  srv.close();
});
