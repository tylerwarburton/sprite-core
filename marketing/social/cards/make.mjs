// Draws the cards in cards.json. Run: node marketing/social/cards/make.mjs <folder to put them in> [--logos all|cleared|letters]
// Needs Playwright, the Inter fonts, and `npm install` once in marketing/app-screens, which draws the app on the devices.
// Logos: all (the default) shows every agent's own logo. Most owners have to say yes before such a card is posted.
import { createReadStream, mkdirSync, readFileSync } from "node:fs";
import { createServer } from "node:http";
import { createRequire } from "node:module";
import { extname, join, normalize } from "node:path";
import { fileURLToPath } from "node:url";
import { parseArgs } from "node:util";
const { chromium } = createRequire(import.meta.url)("playwright");

const here = fileURLToPath(new URL(".", import.meta.url));
const repo = fileURLToPath(new URL("../../../", import.meta.url));
const { values: { logos }, positionals: [out] } = parseArgs({ allowPositionals: true, options: { logos: { type: "string", default: "all" } } });
if (!out) { console.error("Which folder should the cards go in?"); process.exit(1); }

const text = (s) => s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replaceAll("\n", "<br>");
const screen = (kind, state, w, h) => `<canvas data-kind="${kind}" data-state="${encodeURIComponent(JSON.stringify(state))}" width="${w}" height="${h}"></canvas>`;
const watch = (state, size, x, y) =>
  `<div class="watch" style="width:${size}px;height:${size}px;left:${x - size / 2}px;top:${y - size / 2}px">${screen("watch", state, 900, 900)}</div>`;
const phone = (state, width, x, y) => `<div class="phone" style="width:${width}px;left:${x}px;top:${y}px">${screen("phone", state, 1080, 2340)}</div>`;

const AGENTS = ["claude", "chatgpt", "grok", "openclaw"];
const face = (agent) => ({ pages: AGENTS.map((a) => ({ agent: a })), page: AGENTS.indexOf(agent) });
const one = (agent, state, t = 0) => ({ pages: [{ agent, stage: "reply", reply: "", ...state }], page: 0, t });
const FORM = [{ label: "Guests", value: "6 people" }, { label: "At", value: "7:00 PM" }, { label: "Table", value: "Outside" }];
const mail = { from: "Mail", title: "Send an email", to: "sam@example.com", about: "Email about Saturday's drive",
  text: "Hi Sam, are we still on for Saturday at 9? I'll bring the coffee if you bring the map." };
const inbox = [
  { day: "Today", mail: [
    { agent: "claude", text: "The hotel wants an answer today. Should I book it?", time: "9:41 PM", ask: true },
    { agent: "chatgpt", text: "I found three. The 2019 is the best deal.", time: "9:12 PM" }] },
  { day: "Yesterday", mail: [
    { agent: "openclaw", text: "Backups ran fine this week.", time: "6:30 PM", read: true },
    { agent: "grok", text: "The report is ready. I checked all 14 pages.", time: "8:05 AM", read: true }] }];

const ART = {
  faces: () => watch(face("claude"), 480, 540, 680) + watch(face("chatgpt"), 310, 200, 1095) + watch(face("grok"), 310, 540, 1095) + watch(face("openclaw"), 310, 880, 1095),
  answer: () => watch({ pages: [{ agent: "claude", stage: "reply", reply: "Two things left today: a dentist visit at 3, and dinner with Sam at 7.", phone: true }] }, 840, 540, 890),
  dial: () => watch(face("claude"), 250, 145, 880) + watch(face("chatgpt"), 250, 935, 880) + watch(face("grok"), 520, 540, 880),
  allow: () => watch({ ask: mail }, 490, 290, 800) + watch({ ask: { ...mail, scroll: 1 } }, 490, 790, 960),
  inbox: () => phone({ screen: "inbox", days: inbox }, 640, 220, 420),
  // Screens to tap, turn and tick (ScreenPage.kt). An agent only builds one when its "Interactive screens" switch is on.
  turn: () => watch(one("claude", { screen: { turn: { label: "At", value: "7:00", under: "PM", n: 12, lit: 8 } } }), 290, 190, 1130) + watch(one("claude", { screen: { title: "Dinner", parts: FORM, buttons: ["Book it"] } }), 290, 890, 1130)
    + watch(one("claude", { screen: { turn: { label: "Guests", value: 6, under: "people", n: 12, lit: 6 } } }), 640, 540, 790),
  tick: () => watch(one("chatgpt", { screen: { title: "Shopping", parts: [{ tick: "Milk", on: 1 }, { tick: "Bread", on: 1 }, { tick: "Coffee beans" }], buttons: [], scroll: 0 } }), 840, 540, 890),
  stop: () => watch(one("codex", { stage: "wait", job: { done: 3, total: 5 } }, 1.3), 840, 540, 890),
  later: () => watch(one("claude", { stage: "reply", reply: "Deploy the new version now?", choices: ["Yes", "No"], later: true }), 840, 540, 890),
  built: () => phone({ screen: "home", agent: "claude", agents: ["claude", "chatgpt"], chat: [{ me: true, text: "Dinner on Friday?" }, { text: "Shall I book it?", screen: { parts: [{ title: "Dinner" }, { label: "Guests", value: "6 people", slide: 0.45 }, { label: "At", value: "7:00 PM", slide: 0.79 }, { label: "Table", pick: ["Inside", "Outside"], on: 1 }], buttons: ["Book it", "Not now"] } }] }, 520, 70, 400)
    + watch(one("claude", { screen: { title: "Dinner", parts: FORM, buttons: ["Book it"] } }), 420, 800, 1010),
  colors: () => [["claude", 290, 690], ["chatgpt", 790, 690], ["grok", 290, 1090], ["openclaw", 790, 1090]].map(([a, x, y]) => watch(one(a, { screen: { turn: { label: "Guests", value: 4, under: "people", n: 12, lit: 4 } } }), 380, x, y)).join(""),
  setup: () => `<div class="term"><b>&gt;</b> npx opencoms</div>` + phone({ screen: "scan", agent: "claude" }, 440, 320, 700),
};

const page = (c) => `<!doctype html><meta charset="utf-8"><link rel="stylesheet" href="/marketing/app-screens/fonts.css"><style>
*{box-sizing:border-box;margin:0}
body{width:1080px;height:1350px;position:relative;overflow:hidden;color:#0d1117;font-family:"Inter Display",Inter,sans-serif;
  background:${c.color}}
h1{font-size:108px;line-height:1.04;font-weight:800;letter-spacing:-.022em}
.top{position:absolute;left:80px;right:80px;top:84px}
.sub{font-size:38px;line-height:1.35;color:#0d1117d9;margin-top:24px;font-family:Inter,sans-serif}
.brand{display:flex;align-items:center;gap:20px;font-size:42px;font-weight:600;margin-bottom:36px}
.brand img{width:68px;border-radius:16px}
.watch{position:absolute;border-radius:50%;overflow:hidden;background:#000;padding:14px;border:7px solid #232a35;box-shadow:0 36px 70px #0006}
.watch canvas{width:100%;height:100%;border-radius:50%;display:block}
.phone{position:absolute;border-radius:58px;overflow:hidden;border:9px solid #232a35;background:#0d1117;box-shadow:0 36px 70px #0006}
.phone canvas{width:100%;display:block}
.term{position:absolute;left:80px;right:80px;top:540px;padding:30px 40px;border-radius:24px;background:#05080c;color:#fff;
  font:500 46px "JetBrains Mono","DejaVu Sans Mono",monospace}
.term b{color:#ffca25}
.kicker{color:#0d1117cc}
.small{position:absolute;left:0;right:0;bottom:0;padding:18px 0;white-space:nowrap;text-align:center;font:500 20px Inter,sans-serif;background:${c.color}}
.story{position:absolute;inset:84px 80px 190px;display:flex;flex-direction:column;justify-content:center}
.kicker{font-size:40px;font-weight:600;margin-bottom:22px}
.story .was{color:#0d11178c}
.second{margin-top:96px}
.big{font-size:250px;font-weight:700;line-height:1;letter-spacing:-.04em}
.big.was{font-size:170px;text-decoration:line-through;text-decoration-thickness:10px}
.foot{position:absolute;left:80px;bottom:80px;display:flex;align-items:center;gap:18px;font-size:36px;font-weight:600}
.foot img{width:58px;border-radius:14px}
</style>${c.art
  ? `${ART[c.art]()}<div class="top">${c.brand ? `<div class="brand"><img src="${icon}">OpenComs</div>` : ""}<h1>${text(c.title)}</h1>${c.sub ? `<p class="sub">${text(c.sub)}</p>` : ""}</div>${c.logos && logos !== "letters" ? `<div class="small">Product names and logos belong to their owners. OpenComs is not affiliated with or endorsed by them.</div>` : ""}`
  : `<div class="story"><div class="kicker">${text(c.kicker)}</div>${c.big
      ? `<div class="big was">${c.big[0]}</div><div class="big answer" style="margin-top:36px">${c.big[1]}</div><p class="sub" style="margin-top:60px">${text(c.sub)}</p>`
      : `<h1 class="was">${text(c.title)}</h1><div class="second">${c.kicker2 ? `<div class="kicker">${text(c.kicker2)}</div>` : ""}<h1 ${c.kicker2 ? "" : 'class="answer"'}>${text(c.answer)}</h1></div>`}</div>
     <div class="foot"><img src="${icon}">OpenComs</div>`}`;

const icon = "/marketing/social/cards/icon.png";
const TYPES = { ".js": "text/javascript", ".css": "text/css", ".png": "image/png", ".woff2": "font/woff2" };
const server = createServer((req, res) => {
  const path = normalize(decodeURIComponent(new URL(req.url, "http://x").pathname));
  if (path === "/") return res.setHeader("Content-Type", "text/html").end("");
  res.setHeader("Content-Type", TYPES[extname(path)] ?? "application/octet-stream");
  createReadStream(join(repo, path)).on("error", () => { res.statusCode = 404; res.end(); }).pipe(res);
});
await new Promise((ready) => server.listen(0, "127.0.0.1", ready));

mkdirSync(out, { recursive: true });
const browser = await chromium.launch();
const tab = await browser.newPage({ viewport: { width: 1080, height: 1350 } });
await tab.goto(`http://127.0.0.1:${server.address().port}/`);
for (const c of JSON.parse(readFileSync(`${here}cards.json`, "utf8"))) {
  await tab.setContent(page(c), { waitUntil: "load" });
  await tab.evaluate(async (logos) => {
    const [{ loadScreens }, { drawWatch }, { drawPhone }] = await Promise.all(["lib", "watch", "phone"].map((f) => import(`/marketing/app-screens/${f}.js`)));
    await loadScreens({ root: "/" });
    for (const canvas of document.querySelectorAll("canvas"))
      (canvas.dataset.kind === "watch" ? drawWatch : drawPhone)(canvas.getContext("2d"), JSON.parse(decodeURIComponent(canvas.dataset.state)), { logos });
    await document.fonts.ready;
  }, logos);
  await tab.screenshot({ path: join(out, `${c.name}.jpg`), type: "jpeg", quality: 92 });
}
await browser.close();
server.close();
