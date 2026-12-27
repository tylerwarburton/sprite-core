// Counts every post against its site's limit and looks for things we don't say. Run: node marketing/social/check.mjs
import { readdirSync, readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";

// Checked December 2026: https://charcount.app/blog/social-media-character-limits/
const LIMITS = {
  x: 280, bluesky: 300, threads: 500, mastodon: 500, linkedin: 3000, facebook: 63206,
  instagram: 2200, tiktok: 2200, "youtube-title": 100, youtube: 5000,
  "reddit-title": 300, reddit: 40000, discord: 2000,
};
const CREDIT = "Music: Favorite by Alexander Nakarada (shortened, volume changed)\nhttps://creatorchords.com\nLicensed under Creative Commons Attribution 4.0 International (CC BY 4.0)\nhttps://creativecommons.org/licenses/by/4.0";
const MAX_HASHTAGS = { instagram: 5, tiktok: 5 };
const NEVER = [
  [/open\s?comms/i, "the name has one m"],
  [/fully private|never leaves your/i, "not true in every case"],
  [/\bon Google Play\b|download now/i, "there's no store release"],
  [/the (first|only) (app|way|one)\b|\bthe best\b|world's/i, "no first, only or best"],
  [/fully encrypted/i, "say which messages are encrypted"],
  [/\bit's free\b/i, "say open source: the AI plans cost money"],
  [/—/, "long dash"],
];
// Posts that name a thing in order to deny or explain it.
const FINE = [/^Yes, with two m's/];

const dir = fileURLToPath(new URL(".", import.meta.url));
const cards = JSON.parse(readFileSync(`${dir}cards/cards.json`, "utf8"));
const problems = [];
let count = 0;

for (const file of readdirSync(dir).filter((f) => f.endsWith(".md"))) {
  const text = readFileSync(dir + file, "utf8");
  for (const [, site, post] of text.matchAll(/^```([\w-]+)\n([\s\S]*?)\n```$/gm)) {
    if (site === "bash") continue;
    const where = `${file}: "${post.split("\n")[0].slice(0, 50)}"`;
    if (!(site in LIMITS)) { problems.push(`${where}: no limit known for "${site}"`); continue; }
    count++;
    // X counts any link as 23. Elsewhere allow for an address of 60.
    const length = [...post.replaceAll("{link}", "x".repeat(site === "x" ? 23 : 60))].length;
    if (length > LIMITS[site]) problems.push(`${where}: ${length} characters, ${site} allows ${LIMITS[site]}`);
    const tags = post.match(/#\w+/g)?.length ?? 0;
    if (tags > (MAX_HASHTAGS[site] ?? Infinity)) problems.push(`${where}: ${tags} hashtags, ${site} allows ${MAX_HASHTAGS[site]}`);
    if (FINE.some((ok) => ok.test(post))) continue;
    for (const [bad, why] of NEVER) if (bad.test(post)) problems.push(`${where}: ${why}`);
  }
  // A post with a finished video has to credit its music, somewhere before the next heading.
  for (const part of text.split(/^#{2,3} /m))
    if (/^(\d+ · )?.*(video|clip): `/m.test(part) && !part.startsWith("Pictures and videos") && !part.includes(CREDIT))
      problems.push(`${file}: "${part.split("\n")[0]}" has a finished video but no music credit`);
  for (const [line] of text.matchAll(/^.*\bcards?: `.*$/gm))
    for (const [, name] of line.matchAll(/`([\w-]+)`/g))
      if (!cards.some((c) => c.name === name)) problems.push(`${file}: no card "${name}"`);
}

if (problems.length) { console.error(problems.join("\n")); process.exit(1); }
console.log(`${count} posts, all within their limits.`);
