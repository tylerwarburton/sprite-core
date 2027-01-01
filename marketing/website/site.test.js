import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { test } from 'node:test';

const at = p => new URL(p, import.meta.url);
const read = p => readFileSync(at(p), 'utf8');
const html = read('index.html'), css = read('site.css'), js = read('site.js');
const marks = JSON.parse(read('../../characters/logos/logos.json')).marks;
const repo = 'https://github.com/tylerwarburton/sprite-core/';

test('every file the page asks for is here', () => {
  const files = [...html.matchAll(/(?:src|href|poster|content)="((?:img|media|fonts)\/[^"?]+|site\.\w+)(?:\?v=\d+)?"/g), ...css.matchAll(/url\((fonts\/[^)]+)\)/g)].map(m => m[1]);
  files.push(...[...html.matchAll(/data-demo="(\w+)"/g)].map(m => `media/${m[1]}.mp4`));
  assert.ok(files.length > 14);
  for (const f of files) assert.ok(existsSync(at(f)), f);
});

test('shared links show a picture', () => {
  const [, url] = html.match(/property="og:image" content="([^"]+)"/);
  assert.ok(url.startsWith('https://opencoms.app/'));
  assert.ok(existsSync(at(url.replace('https://opencoms.app/', '').split('?')[0])));
});

test('links on the page go somewhere', () => {
  const ids = new Set([...html.matchAll(/ id="([^"]+)"/g)].map(m => m[1]));
  for (const [, id] of html.matchAll(/ href="#([^"]+)"/g)) assert.ok(ids.has(id), id);
  for (const [, path] of html.matchAll(/blob\/claude\/project-thread-wgjjcl\/([^"]+)"/g)) assert.ok(existsSync(at('../../' + path)), path);
  for (const app of ['phone', 'watch']) assert.ok(html.includes(`${repo}releases/download/opencoms-dev/opencoms-${app}.apk`), app); // fixed names, see docs/INSTALL.md
  for (const [, url] of html.matchAll(/ href="(https:[^"]+)"/g)) assert.ok(url.startsWith(repo) || ['https://opencoms.app/', 'https://nodejs.org', 'https://creatorchords.com', 'https://creativecommons.org/licenses/by/4.0/'].includes(url), url);
});

test('the dial can be stopped, and holds still for people who ask for less motion', () => {
  assert.match(html, /<button type="button" id="spin"/);
  assert.match(js, /prefers-reduced-motion:reduce\)'\)\.matches\) rest\(\)/);
  const list = js.match(/order = \[([^\]]+)\]/)[1].match(/\w+/g);
  assert.equal(list.length, 8);
  for (const id of list) {
    const line = js.match(new RegExp(`^  ${id}\\s*:[^]*?\\},$`, 'm'))[0];
    for (const part of ['face:', 'ask:', 'say:', 'ring:']) assert.ok(line.includes(part), `${id} ${part}`);
  }
});

test('the tester form asks for what the test needs, says what happens to it, and promises nothing', () => {
  const form = html.slice(html.indexOf('<form'), html.indexOf('</form>'));
  assert.match(form, /action="https:\/\/docs\.google\.com\/forms\/d\/e\/[\w-]+\/formResponse" method="post"/);
  assert.equal(html.split('<form').length, 2);
  const fields = [...form.matchAll(/<input[^>]*>/g)].map(m => m[0]);
  assert.equal(new Set(fields.map(f => f.match(/name="(entry\.\d+)"/)[1])).size, 6);
  assert.equal(fields.filter(f => / required/.test(f)).length, 5); // all but the AIs
  assert.match(form, /value="I am 18 or older" required/); // the form at Google knows only these words
  assert.match(form, /deleted within 30 days after it.*contact@opencoms\.app.*href="\/privacy\/"/);
  assert.match(html, /If there’s room/);
});

test('a hidden play button stays hidden, or it covers the video', () => assert.match(css, /\[hidden\]\{display:none!important\}/));

test('closing one film never clears the next one', () => assert.match(js, /box\.onclose = \(\) => \{ if \(box\.open\) return;/));

test('nothing private, and nothing we may not claim', () => {
  const words = html + js;
  assert.doesNotMatch(words.replaceAll('contact@opencoms.app', ''), /workers\.dev|[\w.]+@(?!example\.com)[\w-]+\.\w+/i);
  assert.doesNotMatch(words, /OpenComms/i);
  assert.doesNotMatch(words, /\bthe (first|only)\b (app|way|watch)|fully encrypted|any Wear OS watch/i);
  assert.match(html, /early test version/);
  assert.match(html, /not affiliated with or endorsed by/);
  assert.match(html, /Alexander Nakarada.*CC BY 4\.0/);
});

test('logos are the vendor files, unchanged', () => {
  const list = js.slice(js.indexOf('const A = {'), js.indexOf('\n};'));
  const agents = list.split(/\n(?=  \w+\s*:\s*\{)/).slice(1).filter(a => a.includes('logo:')).map(a => a.match(/\w+/)[0]);
  assert.equal(agents.length, 13);
  for (const id of agents) {
    const { file } = marks[id === 'copilot' ? 'github' : id];
    assert.deepEqual(readFileSync(at(`logos/${id}.${file.split('.').pop()}`)), readFileSync(at(`../../characters/logos/${file}`)), id);
  }
});

test('every agent shows its logo, and only cleared ones are marked ok', () => {
  assert.match(js, /const LOGOS = 'all';/);
  assert.equal([...js.matchAll(/ letter:'/g)].length, [...js.matchAll(/ logo:[\d.]/g)].length);
  const ok = [...js.matchAll(/^  (\w+)\s*:\s*\{.*ok:1/gm)].map(m => m[1]);
  assert.ok(ok.length);
  for (const id of ok) assert.equal(marks[id === 'copilot' ? 'github' : id].cleared, true, id);
});

test('the page stays light', () => {
  for (const f of ['dial-body', 'dial-ring', 'slim', 'pebble', 'phone']) assert.ok(statSync(at(`img/${f}.webp`)).size < 150_000, f);
  for (const [f, max] of [['launch', 4], ['approve', 1.5], ['messages', 1.5], ['record', 1.5], ['setup', 1.5]]) assert.ok(statSync(at(`media/${f}.mp4`)).size < max * 1e6, `${f}: make it smaller`);
  assert.match(html, /<video controls playsinline preload="none"/);
});

test('the videos page has its files, its credits, and no videos in the repository', () => {
  const page = read('ads/index.html'), script = read('ads/ads.js');
  for (const [, f] of page.matchAll(/(?:src|href)="((?:\.\.\/)?[\w/.-]+\.(?:css|js|svg))(?:\?v=\d+)?"/g)) assert.ok(existsSync(at('ads/' + f)), f);
  for (const [, f] of read('ads/ads.css').matchAll(/url\(([^)]+)\)/g)) assert.ok(existsSync(at('ads/' + f)), f);
  assert.match(read('ads/ads.css'), /body\.single\{[^}]*overflow:hidden/); assert.match(script, /classList\.toggle\('single', !!ad\)/); // one video never scrolls
  assert.match(page.slice(page.indexOf('id="one"'), page.indexOf('<footer')), /<small>Music: “Favorite” by Alexander Nakarada, <a href="https:\/\/creativecommons\.org\/licenses\/by\/4\.0\/"[^>]*>CC BY 4\.0<\/a> · Not affiliated with or endorsed by/); // the credit stays where the music plays
  assert.match(page, /name="robots" content="noindex"/); // not for search engines while logos wait for their owners
  assert.match(page, /not affiliated with or endorsed by/);
  assert.match(page, /Alexander Nakarada.*CC BY 4\.0/);
  assert.match(page, /Early test version/);
  assert.doesNotMatch(page + script, /innerHTML|OpenComms|\bthe (first|only)\b/i);
  assert.deepEqual(read('ads/.gitignore').trim().split('\n'), ['media/', 'list.json']);
  assert.match(script, /cache: 'no-cache'/); // the list is asked for again each time, so a swapped video shows
  const framed = read('ads/embed.html'); // the page other sites show in a frame: it carries the credit itself
  assert.match(framed, /name="robots" content="noindex"/);
  assert.match(framed, /Alexander Nakarada.*CC BY 4\.0/);
  assert.match(page, /id="save" download/);
  assert.equal(page.slice(page.indexOf('id="one"'), page.indexOf('<footer')).match(/class="btn/g).length, 4); // one video: the video, Download, Copy link, All videos, and the sound button. No more words
  assert.match(script, /muted = true/); // a link to one video starts it, without sound where the browser says no
});
