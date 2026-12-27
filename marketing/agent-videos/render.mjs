// Makes the agents' videos, or single pictures to look at.
//   node render.mjs still claude tall 1,2.5,4                       pictures in out/stills/
//   node render.mjs video claude,grok wide,tall --track song.mp3    videos in out/, each also with only voices and effects
//   "all" leaves out the held ones (src/films/held.js). Name one to make it.
//   node render.mjs sound all wide,tall --track song.mp3            only new sound under finished videos
// --from: the track's first second (26.125 for "Favorite"). --letters: without other companies' logos. --fps 30 is quicker. --jobs: browsers at once.
import { createRequire } from 'node:module';
import { execFileSync, spawn } from 'node:child_process';
import { createServer } from 'node:http';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { build } from 'esbuild';
const require = createRequire(import.meta.url), { chromium } = require('playwright');

const here = import.meta.dirname, root = path.join(here, '../..'), dist = path.join(here, 'dist'), outDir = path.join(here, 'out');
const args = process.argv.slice(2), opt = (n, d) => { const i = args.indexOf('--' + n); return i < 0 ? d : args.splice(i, 2)[1]; }, flag = n => { const i = args.indexOf('--' + n); return i >= 0 && !!args.splice(i, 1); };
const fps = +opt('fps', 60), jobs = +opt('jobs', 4), logos = flag('letters') ? 'letters' : 'all', track = opt('track'), from = opt('from', '26.125'), [mode = 'video', films = 'all', formats = 'wide,tall', times = '1'] = args;

await build({ entryPoints: [path.join(here, 'src/main.js')], bundle: true, outfile: path.join(dist, 'video.js'), nodePaths: [path.join(here, 'node_modules')], format: 'iife', minify: true, logLevel: 'error' });
const type = { '.html': 'text/html', '.js': 'text/javascript', '.svg': 'image/svg+xml', '.png': 'image/png', '.jpg': 'image/jpeg', '.css': 'text/css', '.woff2': 'font/woff2' };
const server = createServer((q, r) => {
  const p = decodeURIComponent(q.url.split('?')[0]);
  if (p === '/') return r.writeHead(200, { 'content-type': 'text/html' }).end('<!doctype html><meta charset=utf8><link rel=stylesheet href=/marketing/app-screens/fonts.css><body style="margin:0"><script src=video.js></script>');
  const f = p === '/video.js' ? path.join(dist, 'video.js') : p === '/icon.png' ? path.join(here, '../short-videos/icon.png') : path.join(root, path.normalize(p));
  if (!existsSync(f)) return r.writeHead(404).end();
  r.writeHead(200, { 'content-type': type[path.extname(f)] ?? 'application/octet-stream' }).end(readFileSync(f));
});
await new Promise(ok => server.listen(0, '127.0.0.1', ok));
const browsers = [];
async function page() {
  const b = await chromium.launch({ args: ['--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist'] }); browsers.push(b);
  const p = await b.newPage(); p.on('pageerror', e => { console.error(e.message); process.exitCode = 1; }); p.on('console', m => m.type() === 'error' && console.error(m.text().slice(0, 400)));
  await p.goto(`http://127.0.0.1:${server.address().port}/`); return p;
}
const shot = (p, t) => p.evaluate(t => video.frame(t).toDataURL('image/jpeg', .95).split(',')[1], t).then(s => Buffer.from(s, 'base64'));

const first = await page(), all = await first.evaluate(() => video.films()), list = all.filter(f => films === 'all' ? !f.held : films.split(',').includes(f.id));
mkdirSync(path.join(outDir, 'stills'), { recursive: true });
const pages = [first]; while (mode === 'video' && pages.length < jobs) pages.push(await page());
for (const film of list) {
  const cue = path.join(dist, film.id + '.json'), wav = k => path.join(dist, `${film.id}-${k}.wav`);
  if (mode !== 'still') { writeFileSync(cue, JSON.stringify(film)); execFileSync('python3', [path.join(here, 'sound.py'), cue, wav('effects'), ...(track ? [wav('music'), path.resolve(track), from] : [])], { stdio: 'inherit' }); }
  for (const format of formats.split(',')) {
    const name = `${film.held ? 'held-' : ''}ai-${film.id === 'lmstudio' ? 'lm-studio' : film.id}-${film.dur}s-${format}${logos === 'all' ? '' : '-letters'}`, began = Date.now(), silent = path.join(outDir, name + '-silent.mp4');
    if (mode !== 'sound') await Promise.all(pages.map(async p => { await p.reload(); await p.evaluate(o => video.init(o), { id: film.id, format, logos }); }));
    if (mode === 'still') { for (const t of times.split(',')) writeFileSync(path.join(outDir, 'stills', `${name}-${(+t).toFixed(2).padStart(5, '0')}.jpg`), await shot(first, +t)); console.log(name, Date.now() - began, 'ms'); continue; }
    if (mode === 'video') {
      const ff = spawn('ffmpeg', ['-v', 'error', '-y', '-f', 'image2pipe', '-c:v', 'mjpeg', '-framerate', fps, '-i', '-', '-c:v', 'libx264', '-preset', 'medium', '-crf', '18', '-pix_fmt', 'yuv420p',
        '-vf', 'scale=in_range=pc:in_color_matrix=bt601:out_range=tv:out_color_matrix=bt709', '-color_range', 'tv', '-colorspace', 'bt709', '-color_primaries', 'bt709', '-color_trc', 'bt709', silent], { stdio: ['pipe', 'inherit', 'inherit'] });
      const done = new Promise((ok, no) => ff.on('close', c => c ? no(new Error('ffmpeg ' + c)) : ok()));
      // Every page takes the next free frame. Frames go to ffmpeg in order.
      const total = Math.round(film.dur * fps), ready = new Map(); let next = 0, write = 0;
      await Promise.all(pages.map(async p => { while (next < total) { const i = next++; ready.set(i, await shot(p, i / fps)); while (ready.has(write)) { ff.stdin.write(ready.get(write)); ready.delete(write++); } } }));
      ff.stdin.end(); await done;
    }
    for (const [k, end] of [['effects', '-effects'], ...(track ? [['music', '']] : [])])
      execFileSync('ffmpeg', ['-v', 'error', '-y', '-i', silent, '-i', wav(k), '-map', '0:v', '-map', '1:a', '-c:v', 'copy', '-c:a', 'aac', '-b:a', '192k', '-movflags', '+faststart', '-t', film.dur, path.join(outDir, name + end + '.mp4')], { stdio: 'inherit' });
    console.log(name, Math.round((Date.now() - began) / 1000), 's');
  }
}
await Promise.all(browsers.map(b => b.close())); server.close();
