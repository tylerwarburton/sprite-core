import { createRequire } from "node:module";
import { writeFileSync, mkdirSync } from "node:fs";
import { join } from "node:path";
import { pathToFileURL } from "node:url";
import qrcode from "qrcode-terminal";
import { configDir } from "./config.js";
import { openBrowser } from "./accounts/chatgpt-auth.js";

const require = createRequire(import.meta.url);

/** QR modules (true = dark), using the encoder that ships inside qrcode-terminal. */
export function qrMatrix(text: string): boolean[][] {
  const QRCode = require("qrcode-terminal/vendor/QRCode");
  const L = require("qrcode-terminal/vendor/QRCode/QRErrorCorrectLevel").L;
  const q = new QRCode(-1, L);
  q.addData(text);
  q.make();
  return q.modules as boolean[][];
}

/** Standalone SVG of the QR with a 4-module quiet zone. */
export function qrSvg(text: string, scale = 8): string {
  const m = qrMatrix(text);
  const n = m.length;
  const size = (n + 8) * scale;
  let path = "";
  m.forEach((row, y) => row.forEach((dark, x) => dark && (path += `M${(x + 4) * scale} ${(y + 4) * scale}h${scale}v${scale}h-${scale}z`)));
  return `<svg xmlns="http://www.w3.org/2000/svg" width="${size}" height="${size}" viewBox="0 0 ${size} ${size}" shape-rendering="crispEdges"><rect width="100%" height="100%" fill="#fff"/><path d="${path}" fill="#000"/></svg>`;
}

const esc = (s: string) => s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/"/g, "&quot;");

/** Writes ~/.opencoms/pair.html (QR + link) and returns its path. */
export function writePairPage(link: string, o: { help?: boolean } = {}): string {
  mkdirSync(configDir(), { recursive: true, mode: 0o700 });
  const file = join(configDir(), "pair.html");
  writeFileSync(
    file,
    `<!doctype html><meta charset="utf-8"><title>Pair OpenComs</title>
<body style="font-family:system-ui;background:#0b0f14;color:#e6edf3;display:grid;place-items:center;min-height:100vh;margin:0">
<div style="text-align:center;max-width:32rem;padding:1rem">
<h1>Scan with the OpenComs phone app</h1>
<div style="background:#fff;display:inline-block;padding:8px;border-radius:12px">${qrSvg(link)}</div>
<p>One-time code, valid for 10 minutes. If you can't scan, copy this link into the app:</p>
<textarea readonly rows="4" style="width:100%;font-family:monospace" onclick="this.select()">${esc(link)}</textarea>
${o.help ? troubleshoot(link) : ""}
</div>`,
    { mode: 0o600 },
  );
  return file;
}

function troubleshoot(link: string): string {
  let relay = "";
  try {
    relay = new URL(link).searchParams.get("r") ?? "";
  } catch {}
  if (!relay.startsWith("http://")) return "";
  return `<details style="text-align:left;margin-top:1rem"><summary>Phone can't connect?</summary><ol>
<li>Phone and computer on the same Wi-Fi (not mobile data, not a guest network).</li>
<li>On the phone's browser open <code>${esc(relay)}/healthz</code>. If it doesn't load, the phone can't reach this computer.</li>
<li>Windows: allow Node.js through Windows Firewall on Private networks, or run in an admin terminal:<br><code>netsh advfirewall firewall add rule name="OpenComs" dir=in action=allow protocol=TCP localport=${esc(new URL(relay).port || "80")}</code></li>
<li>Wrong address? Rerun with <code>--host &lt;your Wi-Fi IP&gt;</code>, or use <code>--tunnel</code> to pair over the internet.</li></ol></details>`;
}

/** Shows the pairing QR three ways: compact terminal QR, a browser page, and the raw link. */
export function showPairing(link: string, o: { browser?: boolean; help?: boolean } = {}) {
  qrcode.generate(link, { small: true });
  let page = "";
  try {
    page = writePairPage(link, { help: o.help });
    if (o.browser !== false) openBrowser(pathToFileURL(page).href);
  } catch {}
  console.log(
    `\nScan with the OpenComs phone app.${page ? `\nQR cut off? ${o.browser === false ? "Open this page" : "It's also open in your browser"}: ${page}` : ""}\nOr paste this link into the app:\n${link}\n(one-time code, valid 10 minutes)\n`,
  );
}
