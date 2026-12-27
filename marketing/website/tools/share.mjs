// Makes img/share.jpg, the picture shown with a link to the site. Needs Playwright with Chromium.
import { createRequire } from 'node:module';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

const site = fileURLToPath(new URL('..', import.meta.url));
const { chromium } = createRequire(join(process.cwd(), 'x.js'))('playwright');
const browser = await chromium.launch();
const card = await browser.newPage({ viewport: { width: 1200, height: 630 }, reducedMotion: 'reduce' });
await card.goto(new URL('../index.html', import.meta.url).href);
await card.addStyleTag({ content: '.hero .wrap{min-height:630px!important}nav span,.dial,.say .row,#hint{display:none!important}.say p{margin-bottom:0}' });
await card.waitForTimeout(500);
await card.screenshot({ path: join(site, 'img/share.jpg'), type: 'jpeg', quality: 88 });
await browser.close();
