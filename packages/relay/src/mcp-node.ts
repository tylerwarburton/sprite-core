import type { IncomingMessage, ServerResponse } from "node:http";
import { StreamableHTTPServerTransport } from "@modelcontextprotocol/sdk/server/streamableHttp.js";
import { buildMcpServer, onlyPost } from "./mcp.js";
import type { Hub } from "./hub.js";
import type { PairRecord } from "./store.js";

/** Handle one Streamable HTTP MCP request (stateless mode: a fresh server per request). */
export async function handleMcpRequest(hub: Hub, pair: PairRecord, key: string, req: IncomingMessage, res: ServerResponse, body: unknown, opts?: { askWaitMs?: number }) {
  const no = onlyPost(req.method);
  if (no) return void res.writeHead(no.status, { ...no.headers, "content-type": "application/json" }).end(JSON.stringify(no.body));
  const server = buildMcpServer(hub, pair, key, opts);
  const transport = new StreamableHTTPServerTransport({ sessionIdGenerator: undefined, enableJsonResponse: true });
  res.on("close", () => {
    void transport.close();
    void server.close();
  });
  await server.connect(transport);
  await transport.handleRequest(req, res, body);
}
