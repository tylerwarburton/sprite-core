/**
 * What the person switched on for an agent that can't ask, as saved and as sent by the phone:
 * - "kb__kb_get": this one tool
 * - "kb__*": the whole server, also tools it adds later
 * - "!kb__kb_note": not this one, although its server is on
 */

/** "server__tool", as Grok names it. Anything else could change what a pattern means. */
export const isToolName = (s: unknown): s is string => typeof s === "string" && s.length <= 128 && /^[A-Za-z0-9][A-Za-z0-9-]*(_[A-Za-z0-9-]+)*__[A-Za-z0-9_-]+$/.test(s);

/** A server's own name never has two underscores in a row. */
export const serverOf = (tool: string) => tool.slice(0, tool.indexOf("__"));

/** "kb__*", for the server kb. */
export const isWhole = (s: unknown): s is string => typeof s === "string" && s.endsWith("__*") && isToolName(`${s.slice(0, -1)}x`) && !s.slice(0, -3).includes("__");

export const isRule = (s: unknown): s is string => isToolName(s) || isWhole(s) || (typeof s === "string" && s.startsWith("!") && isToolName(s.slice(1)));

export interface Opened { /** servers that are open as a whole */ servers: string[]; /** single tools of other servers */ tools: string[]; /** tools of `servers` that stay closed */ but: string[] }

export function opened(rules: string[]): Opened {
  const ok = [...new Set(rules.filter(isRule))].sort();
  const servers = ok.filter(isWhole).map((r) => r.slice(0, -3));
  const inside = (t: string) => servers.includes(serverOf(t));
  return { servers, tools: ok.filter((r) => isToolName(r) && !inside(r)), but: ok.filter((r) => r.startsWith("!")).map((r) => r.slice(1)).filter(inside) };
}

export const isOpen = (o: Opened, tool: string) => (o.servers.includes(serverOf(tool)) ? !o.but.includes(tool) : o.tools.includes(tool));

/** The rules after switching one tool or a whole server ("kb__*"). `known`: the tools the agent has. */
export function switched(rules: string[], what: string, on: boolean, known: string[] = []): string[] {
  const server = serverOf(what);
  const its = (r: string) => serverOf(r.replace(/^!/, "")) === server;
  const others = rules.filter((r) => isRule(r) && !its(r));
  const mine = rules.filter((r) => isRule(r) && its(r));
  if (isWhole(what)) return on ? [...others, what].sort() : others;
  const whole = `${server}__*`;
  if (!mine.includes(whole)) return [...others, ...mine.filter((r) => r !== what), ...(on ? [what] : [])].sort();
  const now = [...mine.filter((r) => r !== `!${what}`), ...(on ? [] : [`!${what}`])];
  // With every one of them closed the server isn't on any more, or the next tool it adds would be.
  const all = known.filter(its);
  return all.length && all.every((t) => now.includes(`!${t}`)) ? others : [...others, ...now].sort();
}

/** Grok 2.0.30 compares its rules with names in which every dash is an underscore, 1.0.121 with the names as they are. */
export const spelled = (name: string) => name.replaceAll("-", "_");

/** Names that Grok can't tell apart, such as the servers "my-mail" and "my_mail". Opening one would open the other. */
export function twins(names: string[]): string[] {
  const all = [...new Set(names)];
  return all.filter((n) => all.some((o) => o !== n && spelled(o) === spelled(n)));
}

/** For people and for the agent: "all of kb except kb__kb_note", "crm__list". */
export const inWords = (o: Opened): string[] => [
  ...o.servers.map((s) => {
    const but = o.but.filter((t) => serverOf(t) === s);
    return `all of ${s}${but.length ? ` except ${but.join(" and ")}` : ""}`;
  }),
  ...o.tools,
];
