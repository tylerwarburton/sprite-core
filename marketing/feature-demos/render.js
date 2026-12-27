// Turns demos into videos: node render.js [talk switch …] [--logos letters|cleared|all] [--tall] [--out folder] [--stills 1,2.5] [--sound] [--effects] [--kit file]
import { spawn, spawnSync } from 'node:child_process';
import { createServer } from 'node:http';
import { existsSync, mkdirSync, readFileSync, readdirSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import { cpus } from 'node:os';
import { dirname, extname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { parseArgs } from 'node:util';
import esbuild from 'esbuild';
import { chromium } from 'playwright';

const here = dirname(fileURLToPath(import.meta.url)), root = resolve(here, '../..');
const { values: o, positionals } = parseArgs({
  allowPositionals: true,
  options: { logos: { type: 'string', default: 'cleared' }, tall: { type: 'boolean' }, out: { type: 'string', default: join(here, 'dist') }, stills: { type: 'string' }, kit: { type: 'string' }, sound: { type: 'boolean' }, effects: { type: 'boolean' }, fps: { type: 'string', default: '30' } },
});
const all = readdirSync(join(here, 'demos')).map((f) => f.replace('.js', ''));
const ids = positionals.length ? positionals : all;
for (const id of ids) if (!all.includes(id)) throw new Error(`No demo called ${id}. There are: ${all.join(', ')}`);
const [width, height] = o.tall ? [1080, 1920] : [1920, 1080], fps = +o.fps;

const { outputFiles: [bundle] } = await esbuild.build({
  entryPoints: [join(here, 'player.js')], bundle: true, write: false, format: 'iife', nodePaths: [join(here, 'node_modules')],
  // one copy of three, also for the kit; --kit tries another set of devices
  alias: { three: join(here, 'node_modules/three') },
  plugins: o.kit ? [{ name: 'kit', setup(b) { b.onResolve({ filter: /kit\/kit\.js$/ }, () => ({ path: resolve(o.kit) })); } }] : [],
});
const TYPES = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.png': 'image/png', '.woff2': 'font/woff2', '.glb': 'model/gltf-binary', '.json': 'application/json' };
const server = createServer((q, r) => {
  const path = decodeURIComponent(new URL(q.url, 'http://x').pathname), base = '/marketing/feature-demos/';
  if (path === `${base}player.bundle.js`) return r.writeHead(200, { 'content-type': TYPES['.js'] }).end(bundle.contents);
  const file = join(root, path);
  if (!file.startsWith(root + '/') || !existsSync(file)) return r.writeHead(404).end();
  r.writeHead(200, { 'content-type': TYPES[extname(file)] ?? 'application/octet-stream' }).end(readFileSync(file));
}).listen(0, '127.0.0.1');
await new Promise((ok) => server.once('listening', ok));
const url = `http://127.0.0.1:${server.address().port}/marketing/feature-demos/index.html`;

async function open(browser, id) {
  const page = await browser.newPage();
  page.on('pageerror', (e) => console.error(id, e.message));
  await page.goto(url);
  const demo = await page.evaluate((a) => window.openDemo(a), { id, width, height, logos: o.logos });
  return { demo, frame: async (t) => Buffer.from((await page.evaluate((s) => window.drawAt(s), t)).split(',')[1], 'base64'), close: () => page.close() };
}
const launch = () => chromium.launch({ executablePath: process.env.CHROMIUM || undefined, args: ['--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist'] });
mkdirSync(o.out, { recursive: true });
const name = (id) => `${id}${o.tall ? '-tall' : ''}-${o.logos}${o.effects ? '-effects' : ''}`;

if (o.stills) {
  const browser = await launch();
  for (const id of ids) {
    const p = await open(browser, id);
    for (const t of o.stills.split(',').map(Number)) if (t < p.demo.duration) writeFileSync(join(o.out, `${name(id)}-${t.toFixed(2).padStart(5, '0')}.jpg`), await p.frame(t));
    await p.close();
  }
  await browser.close();
} else {
  const browsers = await Promise.all(Array.from({ length: o.sound ? 1 : Math.min(4, cpus().length) }, launch));
  for (const id of ids) {
    const pages = await Promise.all(browsers.map((b) => open(b, id))), { demo } = pages[0];
    const count = Math.round(demo.duration * fps), tmp = join(o.out, `.${name(id)}`), file = join(o.out, `${name(id)}.mp4`);
    mkdirSync(tmp, { recursive: true });
    writeFileSync(join(tmp, 'sounds.json'), JSON.stringify({ ...demo, music: o.effects ? 0 : 1 }));
    const sound = spawnSync('python3', [join(here, 'sound.py'), join(tmp, 'sounds.json'), join(tmp, 'sound.wav')], { stdio: 'inherit' });
    if (sound.status) throw new Error('sound.py failed (it needs python3 with numpy)');
    if (o.sound) { // new sound under pictures that are already there
      const fresh = join(tmp, 'new.mp4');
      const { status } = spawnSync('ffmpeg', ['-y', '-loglevel', 'error', '-i', file, '-i', join(tmp, 'sound.wav'), '-map', '0:v', '-map', '1:a', '-c:v', 'copy', '-c:a', 'aac', '-b:a', '192k', '-movflags', '+faststart', fresh], { stdio: 'inherit' });
      if (status) throw new Error(`No new sound for ${file}`);
      renameSync(fresh, file);
      await Promise.all(pages.map((p) => p.close()));
      rmSync(tmp, { recursive: true });
      console.log(file);
      continue;
    }
    const ff = spawn('ffmpeg', ['-y', '-loglevel', 'error', '-f', 'image2pipe', '-c:v', 'mjpeg', '-framerate', String(fps), '-i', '-', '-i', join(tmp, 'sound.wav'),
      '-vf', 'scale=out_color_matrix=bt709:out_range=tv,format=yuv420p', '-c:v', 'libx264', '-preset', 'medium', '-crf', '17', '-colorspace', 'bt709', '-color_primaries', 'bt709', '-color_trc', 'bt709',
      '-c:a', 'aac', '-b:a', '192k', '-shortest', '-movflags', '+faststart', file], { stdio: ['pipe', 'inherit', 'inherit'] });
    const ended = new Promise((ok, no) => ff.on('close', (c) => (c ? no(new Error(`ffmpeg ${c}`)) : ok())));
    const waiting = new Map();
    let next = 0, wrote = 0;
    await Promise.all(pages.map(async (p) => {
      while (next < count) {
        const i = next++;
        waiting.set(i, await p.frame(i / fps));
        while (waiting.has(wrote)) { const f = waiting.get(wrote); waiting.delete(wrote++); if (!ff.stdin.write(f)) await new Promise((ok) => ff.stdin.once('drain', ok)); }
      }
    }));
    ff.stdin.end();
    await ended;
    await Promise.all(pages.map((p) => p.close()));
    rmSync(tmp, { recursive: true });
    console.log(file);
  }
  await Promise.all(browsers.map((b) => b.close()));
}
server.close();
