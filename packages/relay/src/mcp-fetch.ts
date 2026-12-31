import { WebStandardStreamableHTTPServerTransport } from "@modelcontextprotocol/sdk/server/webStandardStreamableHttp.js";
import { buildMcpServer, onlyPost } from "./mcp.js";
import type { Hub } from "./hub.js";
import type { PairRecord } from "./store.js";

/** Fetch-style (Workers) version of handleMcpRequest: stateless, one server per request. */
export async function handleMcpFetch(hub: Hub, pair: PairRecord, key: string, request: Request, body: unknown, opts?: { askWaitMs?: number }): Promise<Response> {
  const no = onlyPost(request.method);
  if (no) return Response.json(no.body, { status: no.status, headers: no.headers });
  const server = buildMcpServer(hub, pair, key, opts);
  const transport = new WebStandardStreamableHTTPServerTransport({ sessionIdGenerator: undefined, enableJsonResponse: true });
  await server.connect(transport);
  try {
    return await transport.handleRequest(request, { parsedBody: body });
  } finally {
    void transport.close();
    void server.close();
  }
}
