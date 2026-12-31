/** The hosted relay with a door for worker.test.ts: look into a pairing's storage, or put something there as an earlier version left it. */
import relay, { PairRoom as Real, ReportBox, type Env } from "../worker/worker.js";

export { ReportBox };

export class PairRoom extends Real {
  async fetch(req: Request): Promise<Response> {
    if (!new URL(req.url).pathname.endsWith("/kv")) return super.fetch(req);
    const sql = this.ctx.storage.sql;
    const put = Object.entries((await req.json()) as object);
    if (put.length) {
      sql.exec("CREATE TABLE IF NOT EXISTS kv (k TEXT PRIMARY KEY, v TEXT NOT NULL)");
      sql.exec("CREATE TABLE IF NOT EXISTS mail (seq INTEGER PRIMARY KEY AUTOINCREMENT, side TEXT NOT NULL, id TEXT NOT NULL, ts INTEGER NOT NULL, json TEXT NOT NULL, UNIQUE (side, id))");
      for (const [k, v] of put) sql.exec("INSERT OR REPLACE INTO kv (k, v) VALUES (?, ?)", k, JSON.stringify(v));
      // As after a deploy: the next visit starts it anew.
      setTimeout(() => this.ctx.abort("again"), 50);
    }
    return Response.json(sql.exec("SELECT k, v FROM kv").toArray());
  }
}

export default relay satisfies ExportedHandler<Env>;
