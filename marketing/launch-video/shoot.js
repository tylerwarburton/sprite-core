// Takes frames of the video in a browser without a window.
//   node shoot.js still <folder> 3.5 12 [--cast=letters] [--shape=tall]          single pictures
//   node shoot.js frames <folder> <i> <n> <fps> [--cast=letters] [--shape=tall]  every n-th frame from i, so n of these can run side by side
import { createRequire } from 'node:module';
import { mkdirSync, readFile, writeFileSync } from 'node:fs';
import http from 'node:http';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const { chromium } = createRequire(import.meta.url)('playwright');
const here = path.dirname(fileURLToPath(import.meta.url)), root = path.resolve(here, '../..');
const args = process.argv.slice(2), cast = args.find(a => a.startsWith('--cast='))?.slice(7) ?? 'logos', shape = args.find(a => a.startsWith('--shape='))?.slice(8) ?? 'wide', scene = args.find(a => a.startsWith('--scene='))?.slice(8) ?? '';
const [mode, folder, ...rest] = args.filter(a => !a.startsWith('--'));
const TYPES = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.png': 'image/png', '.woff2': 'font/woff2', '.json': 'application/json', '.glb': 'model/gltf-binary' };

const server = http.createServer((q, r) => {
  const file = path.join(root, decodeURIComponent(new URL(q.url, 'http://x').pathname));
  if (!file.startsWith(root)) { r.writeHead(403); r.end(); return; }
  readFile(file, (e, body) => {
    if (e) { r.writeHead(404); r.end(); return; }
    r.writeHead(200, { 'content-type': TYPES[path.extname(file)] ?? 'application/octet-stream' });
    r.end(body);
  });
});
server.listen(0, async () => {
  let failed = false;
  const browser = await chromium.launch({ args: ['--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader'] });
  try {
    const page = await browser.newPage();
    page.on('pageerror', e => { failed = true; console.error(e.message); });
    page.on('console', m => m.type() === 'error' && console.error(m.text().slice(0, 300)));
    await page.goto(`http://localhost:${server.address().port}/marketing/launch-video/index.html?cast=${cast}&shape=${shape}&scene=${scene}`);
    await page.evaluate(() => film.init());
    mkdirSync(folder, { recursive: true });
    const shot = async (t, name) => {
      const data = await page.evaluate(at => film.frame(at).toDataURL('image/jpeg', 0.95), t);
      writeFileSync(path.join(folder, name), Buffer.from(data.split(',')[1], 'base64'));
    };
    if (mode === 'still') for (const t of rest) await shot(+t, `${(+t).toFixed(2).padStart(5, '0')}.jpg`);
    else {
      const [i, n, fps] = rest.map(Number), length = await page.evaluate(() => film.LENGTH);
      for (let k = i; k < length * fps; k += n) await shot(k / fps, `${String(k).padStart(5, '0')}.jpg`);
    }
  } catch (e) { failed = true; console.error(e.message); }
  await browser.close();
  server.close();
  process.exitCode = failed ? 1 : 0;
});
