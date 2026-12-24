/** A person flagged an answer an AI gave them. It holds only what they chose to send. */
export interface AnswerReport { ts: number; agent: string; reason: ReportReason; text: string; note?: string; app?: string }

export const REPORT_REASONS = ["harmful", "sexual", "hateful", "wrong", "other"] as const;
export type ReportReason = (typeof REPORT_REASONS)[number];

export const REPORT_TTL_MS = 90 * 24 * 60 * 60 * 1000;
export const REPORT_LIMIT = 2000;
export const REPORTS_PER_HOUR = 10;

/** Takes only the known fields, cut to size. Null when it isn't a report. */
export function parseReport(b: unknown, now = Date.now()): AnswerReport | null {
  if (!b || typeof b !== "object") return null;
  const { agent, reason, text, note, app } = b as Record<string, unknown>;
  if (!REPORT_REASONS.includes(reason as ReportReason) || typeof text !== "string" || !text.trim()) return null;
  const short = (v: unknown, max: number) => (typeof v === "string" && v.trim() ? v.trim().slice(0, max) : undefined);
  return { ts: now, agent: short(agent, 40) ?? "unknown", reason: reason as ReportReason, text: text.trim().slice(0, 4000), note: short(note, 1000), app: short(app, 40) };
}

/** At most [REPORTS_PER_HOUR] from one address. Kept in memory only. */
export class ReportGate {
  private seen = new Map<string, number[]>();
  allow(from: string, now = Date.now()): boolean {
    for (const [k, times] of this.seen) if (times.every((t) => now - t >= 3_600_000)) this.seen.delete(k);
    const recent = (this.seen.get(from) ?? []).filter((t) => now - t < 3_600_000);
    if (recent.length >= REPORTS_PER_HOUR) return false;
    this.seen.set(from, [...recent, now]);
    return true;
  }
}
