// Draws the cards in cards.json. Run: node marketing/social/cards/make.mjs <folder with app screens>
// Needs Playwright and the Inter fonts. The app screens are the 450 px watch and 822 px phone shots in the letters
// version (no company logos). Take new ones when the app's look changes, keep the names, and run this again.
import { readFileSync } from "node:fs";
import { createRequire } from "node:module";
import { fileURLToPath } from "node:url";
const { chromium } = createRequire(import.meta.url)("playwright");

const here = fileURLToPath(new URL(".", import.meta.url));
const screens = process.argv[2];
if (!screens) { console.error("Which folder holds the app screens?"); process.exit(1); }

const png = (path) => `data:image/png;base64,${readFileSync(path).toString("base64")}`;
const shot = (name) => png(`${screens}/${name}.png`);
const text = (s) => s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replaceAll("\n", "<br>");
const watch = (name, size, x, y, dim = "") =>
  `<div class="watch ${dim}" style="width:${size}px;height:${size}px;left:${x - size / 2}px;top:${y - size / 2}px"><img src="${shot(name)}"></div>`;
const phone = (name, width, x, y) =>
  `<div class="phone" style="width:${width}px;left:${x}px;top:${y}px"><img src="${shot(name)}"></div>`;

const ART = {
  faces: () => watch("watch-6-next-ai", 400, 190, 930, "back") + watch("watch-face-openclaw", 400, 890, 930, "back") + watch("watch-1-logo", 580, 540, 890),
  answer: () => watch("watch-4-reply", 720, 540, 890),
  dial: () => watch("watch-1-logo", 400, 90, 900, "back") + watch("watch-6-next-ai", 400, 990, 900, "back") + watch("watch-face-grok", 620, 540, 890),
  allow: () => watch("watch-approval1-top", 490, 290, 800) + watch("watch-approval2-end", 490, 790, 960),
  inbox: () => phone("33-inbox", 600, 240, 420),
  setup: () => `<div class="term"><b>&gt;</b> npx opencoms</div>` + phone("6-scan", 440, 320, 690),
};

const page = (c) => `<!doctype html><meta charset="utf-8"><style>
*{box-sizing:border-box;margin:0}
body{width:1080px;height:1350px;position:relative;overflow:hidden;color:#fff;font-family:"Inter Display",Inter,sans-serif;
  background:radial-gradient(900px 700px at 50% 68%,#1c2a40,#0d1117 75%)}
h1{font-size:92px;line-height:1.06;font-weight:700;letter-spacing:-.022em}
.top{position:absolute;left:80px;right:80px;top:84px}
.sub{font-size:38px;line-height:1.35;color:#a9b4c4;margin-top:24px;font-family:Inter,sans-serif}
.brand{display:flex;align-items:center;gap:20px;font-size:42px;font-weight:600;margin-bottom:36px}
.brand img{width:68px;border-radius:16px}
.watch{position:absolute;border-radius:50%;overflow:hidden;background:#000;padding:14px;border:7px solid #46505f;box-shadow:0 40px 90px #000a}
.watch img{width:100%;height:100%;border-radius:50%;display:block}
.back{opacity:.55}
.phone{position:absolute;border-radius:58px;overflow:hidden;border:9px solid #46505f;background:#0d1117;box-shadow:0 40px 90px #000a}
.phone img{width:100%;display:block}
.term{position:absolute;left:80px;right:80px;top:530px;padding:30px 40px;border-radius:24px;background:#05080c;border:2px solid #2c3645;
  font:500 46px "JetBrains Mono","DejaVu Sans Mono",monospace}
.term b,.kicker,.answer{color:#ffca25}
.story{position:absolute;inset:84px 80px 190px;display:flex;flex-direction:column;justify-content:center}
.kicker{font-size:40px;font-weight:600;margin-bottom:22px}
.story .was{color:#8b97a8}
.second{margin-top:96px}
.big{font-size:250px;font-weight:700;line-height:1;letter-spacing:-.04em}
.big.was{font-size:170px;text-decoration:line-through;text-decoration-thickness:10px}
.foot{position:absolute;left:80px;bottom:80px;display:flex;align-items:center;gap:18px;font-size:36px;font-weight:600}
.foot img{width:58px;border-radius:14px}
</style>${c.art
  ? `${ART[c.art]()}<div class="top">${c.brand ? `<div class="brand"><img src="${icon}">OpenComs</div>` : ""}<h1>${text(c.title)}</h1>${c.sub ? `<p class="sub">${text(c.sub)}</p>` : ""}</div>`
  : `<div class="story"><div class="kicker">${text(c.kicker)}</div>${c.big
      ? `<div class="big was">${c.big[0]}</div><div class="big answer" style="margin-top:36px">${c.big[1]}</div><p class="sub" style="margin-top:60px">${text(c.sub)}</p>`
      : `<h1 class="was">${text(c.title)}</h1><div class="second">${c.kicker2 ? `<div class="kicker">${text(c.kicker2)}</div>` : ""}<h1 ${c.kicker2 ? "" : 'class="answer"'}>${text(c.answer)}</h1></div>`}</div>
     <div class="foot"><img src="${icon}">OpenComs</div>`}`;

const icon = png(`${here}icon.png`);
const browser = await chromium.launch();
const tab = await browser.newPage({ viewport: { width: 1080, height: 1350 } });
for (const c of JSON.parse(readFileSync(`${here}cards.json`, "utf8"))) {
  await tab.setContent(page(c), { waitUntil: "load" });
  await tab.evaluate(() => document.fonts.ready);
  await tab.screenshot({ path: `${here}${c.name}.jpg`, type: "jpeg", quality: 92 });
}
await browser.close();
