// Turns an article into text to paste: <name>.medium.html and <name>.dev.md.
// Run: node marketing/articles/make-posts.mjs [--without-gaps] <article.md> <commit with its pictures> <folder>
// A comment in an article marks a gap to fill in. --without-gaps leaves it out instead of stopping.
// The pictures are linked at that commit, so they keep working when the files change here.
// Medium has no tables, only two sizes of heading, and wants AI help named in the first two paragraphs and under pictures.
import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { basename, join } from "node:path";

const skip = process.argv.includes("--without-gaps");
const [file, commit, out] = process.argv.slice(2).filter((a) => a !== "--without-gaps");
if (!out) { console.error("make-posts.mjs <article.md> <commit> <folder>"); process.exit(1); }
const REPO = "tylerwarburton/OpenComs";
const pictures = `https://raw.githubusercontent.com/${REPO}/${commit}/marketing/articles/images/`;
const articles = `https://github.com/${REPO}/blob/main/marketing/articles/`;

const [, front, whole] = /^---\n([\s\S]*?)\n---\n([\s\S]*)$/.exec(readFileSync(file, "utf8").replaceAll("images/", pictures).replace(/\]\(([a-z-]+\.md)\)/g, `](${articles}$1)`));
const text = skip ? whole.replace(/<!--[\s\S]*?-->\n*/g, "") : whole;
if (text.includes("<!--")) throw new Error("There is still a comment in it. Fill in the gap or delete it first.");
const field = (name) => new RegExp(`^${name}: "?(.*?)"?$`, "m").exec(front)[1];
const name = basename(file, ".md");
mkdirSync(out, { recursive: true });

// DEV reads Markdown, tables too, and has a field of its own for AI help.
writeFileSync(join(out, `${name}.dev.md`), `---\n${front}\nai_disclosure_level: some_ai\n---\n${text}`);

const escape = (s) => s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;");
const inline = (s) => s.split(/(`[^`]+`)/).map((part) => (part.startsWith("`") ? `<code>${escape(part.slice(1, -1))}</code>` : escape(part)
  .replace(/\[([^\]]*)\]\(([^)\s]+)\)/g, '<a href="$2">$1</a>').replace(/\*\*(.+?)\*\*/g, "<strong>$1</strong>").replace(/(?<!\*)\*([^*]+)\*(?!\*)/g, "<em>$1</em>"))).join("")
  .replace(/\[(<code>.*?<\/code>)\]\(([^)\s]+)\)/g, '<a href="$2">$1</a>');
const picture = (src, alt) => `<figure><img src="${src}" alt="${escape(alt)}"><figcaption>${escape(alt)} (Made with the help of AI.)</figcaption></figure>`;
const list = (tag, items) => `<${tag}>${items.map((i) => `<li>${inline(i)}</li>`).join("")}</${tag}>`;
const table = (lines) => {
  const [head, , ...rows] = lines.map((l) => l.split("|").slice(1, -1).map((c) => c.trim()));
  const end = (s) => (/[.!?]$/.test(s) ? s : `${s}.`);
  return list("ul", rows.map(([first, ...cells]) => `**${first.replaceAll("**", "")}:** ${cells.map((c, i) => end(head[0] && i === 0 ? c : head[i + 1].endsWith(" by") ? `${head[i + 1]} ${c[0].toLowerCase()}${c.slice(1)}` : `${head[i + 1]}: ${c}`)).join(" ")}`));
};
const block = (b) => {
  const lines = b.split("\n"), first = lines[0];
  if (first.startsWith("```")) return `<pre>${escape(lines.slice(1, -1).join("\n"))}</pre>`;
  if (first.startsWith("|")) return table(lines);
  if (first === "---") return "<hr>";
  const md = /^!\[(.*?)\]\((.*?)\)$/.exec(b), img = /^<img src="(.*?)".*alt="(.*?)">$/.exec(b);
  if (md) return picture(md[2], md[1]);
  if (img) return picture(img[1], img[2]);
  const h = /^(##+) (.*)$/.exec(b);
  if (h) return h[1].length === 2 ? `<h3>${inline(h[2])}</h3>` : `<h4>${inline(h[2])}</h4>`;
  if (first.startsWith("> ")) return `<blockquote>${inline(lines.map((l) => l.slice(2)).join(" "))}</blockquote>`;
  if (first.startsWith("- ")) return list("ul", lines.map((l) => l.slice(2)));
  if (/^\d+\. /.test(first)) return list("ol", lines.map((l) => l.replace(/^\d+\. /, "")));
  return `<p>${inline(lines.join(" "))}</p>`;
};
// A code block may have empty lines in it.
const blocks = text.trim().split(/\n\n+(?=(?:[^`]|`(?!``))*(?:```(?:[^`]|`(?!``))*```(?:[^`]|`(?!``))*)*$)/).map(block);
const made = "<p><em>This article and its pictures were made with the help of AI, and checked against the project's code.</em></p>";
const html = [`<h1>${escape(field("title"))}</h1>`, `<figure><img src="${field("cover_image")}" alt="OpenComs"><figcaption>Made with the help of AI.</figcaption></figure>`, made, ...blocks].join("\n");
writeFileSync(join(out, `${name}.medium.html`), `<!doctype html><meta charset="utf-8"><title>${escape(field("title"))}</title>\n<article>\n${html}\n</article>\n`);
