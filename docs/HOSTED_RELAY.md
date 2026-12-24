# The hosted relay

OpenComs users never set up a server. The phone and `npx opencoms` both
connect **out** to one shared relay, the same way chat apps do, so pairing
works through home routers, Windows Firewall, VPNs and mobile data with no
troubleshooting. Message bodies are end-to-end encrypted (suite x1), so the
relay only ever stores ciphertext.

```
phone ──HTTPS──▶  OpenComs relay  ◀──WSS── npx opencoms (your computer)
                 (Cloudflare Workers)
```

The project hosts that relay once, on Cloudflare Workers with Durable Objects
(code in `packages/relay/worker`). Each pairing is its own small object with
SQLite storage. Idle WebSockets hibernate, so quiet users cost nothing.

Same-Wi-Fi mode (`npx opencoms --local`) and self-hosting (`--relay <url>`,
see `packages/relay/README.md`) stay available for people who want them.

## Cost

The Cloudflare Workers **free plan** covers it at hobby scale: 100,000
requests a day, 13,000 GB-seconds of Durable Object time a day, 5 GB of
SQLite storage. WebSocket messages count 20 to 1 against requests, and
hibernated sockets don't count as time. If usage ever passes that, the paid
plan starts at $5 a month.

One thing does cost Durable Object time: an open HTTP long-poll keeps its
object awake. Phones should long-poll only while the app is on screen, and
otherwise rely on WebSocket or the FCM push.

## One-time setup (project owner only)

1. Create a free Cloudflare account at https://dash.cloudflare.com/sign-up.
2. On your computer, in the repo:
   ```bash
   pnpm install
   cd packages/relay
   npx wrangler login          # opens the browser, click Allow
   pnpm worker:deploy          # prints https://opencoms-relay.<you>.workers.dev
   ```
3. Check it: open `https://opencoms-relay.<you>.workers.dev/healthz`. It
   should say `"service":"opencoms-relay"`.
4. Put that URL in `HOSTED_RELAY_URL` in `packages/bridge/src/relay-choice.ts`
   (live since Dec 20, 2026: `https://opencoms-relay.tylerw9954.workers.dev`)
   and release the bridge (docs/RELEASING.md). From then on, `npx opencoms`
   uses it by default.

### Deploy from GitHub instead (optional)

Copy `ci/deploy-relay.yml` to `.github/workflows/`. In the Cloudflare
dashboard, create an API token from the "Edit Cloudflare Workers" template,
then add the repository secrets `CLOUDFLARE_API_TOKEN` and
`CLOUDFLARE_ACCOUNT_ID`. The workflow tests and redeploys the relay whenever
`packages/relay` changes on the base branch.

### Push notifications

To wake the phone when Android has put the app to sleep:

1. Create a free Firebase project and add an Android app named `io.github.tylerwarburton.app`.
2. Put four values from its `google-services.json` in
   `apps/android/firebase.properties` and build the app. They are part of every
   app that uses Firebase, so they aren't secret:

   ```
   project=<project_id>
   app=<mobilesdk_app_id>
   key=<current_key>
   sender=<project_number>
   ```
3. Create a service-account key. This one is secret: it goes only into the
   relay, never into the repo. Run
   `npx wrangler secret put FCM_SERVICE_ACCOUNT --config worker/wrangler.toml`
   and paste the JSON, then redeploy the relay.

A push says which message to fetch, never what is in it. Without these steps
messages arrive while the app is connected, and otherwise when it is opened.

## Local testing

```bash
pnpm --filter @opencoms/relay worker:dev     # runs the Worker locally on :8787
OPENCOMS_RELAY=http://127.0.0.1:8787 npx opencoms
```

`packages/relay/test/worker.test.ts` runs the real Workers runtime and checks
pairing, routing, long-poll, mailbox flush, token checks, unlink and the
remote MCP tools.
