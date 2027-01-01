import { connect } from "node:http2";

/** `fetch` over HTTP/2 for one request with a text body: Node's own speaks HTTP/1.1, which Apple's push service refuses. */
export const http2Fetch = ((input: string, init: { method: string; headers: Record<string, string>; body: string }) =>
  new Promise<Response>((resolve, reject) => {
    const url = new URL(input);
    const session = connect(url.origin);
    session.on("error", reject);
    const req = session.request({ ...init.headers, ":method": init.method, ":path": url.pathname });
    let status = 0;
    let text = "";
    req.setEncoding("utf8");
    req.setTimeout(10_000, () => req.destroy(new Error("no answer in time")));
    req.on("response", (h) => (status = Number(h[":status"])));
    req.on("data", (d: string) => (text += d));
    req.on("end", () => resolve(new Response(text, { status })));
    req.on("error", reject);
    req.on("close", () => {
      session.close();
      reject(new Error("the connection was closed"));
    });
    req.end(init.body);
  })) as unknown as typeof fetch;
