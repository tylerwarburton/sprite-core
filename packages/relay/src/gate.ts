/** Lets one address do something at most [max] times in [windowMs]. Kept in memory only. */
export class Gate {
  private seen = new Map<string, number[]>();
  constructor(private max: number, private windowMs: number) {}

  allow(from: string, now = Date.now()): boolean {
    for (const [k, times] of this.seen) if (times.every((t) => now - t >= this.windowMs)) this.seen.delete(k);
    const recent = (this.seen.get(from) ?? []).filter((t) => now - t < this.windowMs);
    if (recent.length >= this.max) return false;
    this.seen.set(from, [...recent, now]);
    return true;
  }
}

/** One home or phone gets a whole IPv6 /64, so that counts as one address. */
export function network(ip: string): string {
  if (!ip.includes(":") || ip.includes(".")) return ip;
  const [head = "", tail] = ip.split("::");
  const front = head ? head.split(":") : [];
  const back = tail ? tail.split(":") : [];
  const all = tail === undefined ? front : [...front, ...Array<string>(Math.max(0, 8 - front.length - back.length)).fill("0"), ...back];
  return all.slice(0, 4).map((g) => parseInt(g, 16).toString(16)).join(":");
}
