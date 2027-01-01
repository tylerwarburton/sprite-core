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
SQLite storage. Idle WebSockets hibernate, so quiet users cost almost nothing.

Same-Wi-Fi mode (`npx opencoms --local`) and self-hosting (`--relay <url>`,
see `packages/relay/README.md`) stay available for people who want them.

## Cost

On the Cloudflare Workers **free plan** the first limit to run out is storage
writes: 100,000 rows a day for the whole account. A stored message costs 4
(counted in the local Workers runtime). So the relay stores only what must not
get lost, such as questions and answers. Progress, the first sentences of a
reply and the lists a phone asks for when it connects go straight through, and
are stored only if the other side doesn't confirm them within 4 seconds.

Estimates, for a person who asks 20 questions a day (a guess, not measured use):

| | people a day |
|---|---|
| free plan | about 600 |
| paid plan, $5 a month | several thousand; around 10,000 it is about $70 a month |

Check the real numbers in the Cloudflare dashboard under Durable Objects. The
other free limits are further away: 100,000 requests a day (WebSocket messages
count 20 to 1), 13,000 GB-seconds of running time a day (hibernated sockets
don't count) and 5 GB of storage.

When a limit is reached, the relay stops for everyone until midnight UTC. It
says so (`503`, `{"reason":"full","until":...}`), the phone shows it in plain
words, and phones and computers wait minutes before asking again. On the paid
plan, set a spending limit in the dashboard. It isn't reset at midnight, so the
relay then gives no time.

One pairing can send 3,000 messages a minute, of which 300 stored, and 20 MB
can wait for each side. Asking for a pairing that doesn't exist writes nothing.

An agent's address takes about 120 calls a minute from one network, then answers
`429` before the pairing's object is asked. That saves running time and storage,
and most programs give up on it. The calls still count toward the 100,000
requests a day, because the Worker has to run to refuse them. Only the paid plan
lifts that.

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
4. Put that URL in `HOSTED_RELAY_URL` in `packages/bridge/src/relay-choice.ts` and `PROJECT_RELAY` in the phone's `Privacy.kt`, which hold the live one now,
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

1. Create a Firebase project on the free Spark plan, without a billing account
   and with Google Analytics off. Add two Android apps: `dev.opencoms` (the
   GitHub build) and `io.github.tylerwarburton.app` (the Google Play build).
   With your own app ID, add that one instead.
2. Put four values of `dev.opencoms` from `google-services.json` in
   `apps/android/firebase.properties` and build the app. They are part of every
   app that uses Firebase, so they aren't secret:

   ```
   project=<project_id>
   app=<mobilesdk_app_id>
   key=<current_key>
   sender=<project_number>
   ```

   Only the GitHub build uses them. The Google Play build stays without push
   until the privacy policy and Google's data form cover it.
3. In Firebase, open Project settings > Service accounts and generate a private
   key. This one is secret: it goes only into the relay, never into the repo.
   In the Cloudflare dashboard, open the Worker, then Settings > Variables and
   Secrets > Add, choose Secret, name it `FCM_SERVICE_ACCOUNT`, paste the whole
   JSON and press Deploy. Or run
   `npx wrangler secret put FCM_SERVICE_ACCOUNT --config worker/wrangler.toml`.
   Both put it live at once. Then delete the downloaded file.

A push is the same for everyone and every message. It holds no words, no id, no type and no agent. Without these steps
messages arrive while the app is connected, and otherwise when it is opened.

### Push notifications on iPhone and iPad

The relay sends these to Apple itself, without Firebase. They need the paid Apple Developer membership:

1. On https://developer.apple.com/account, open "Keys" and create one with "Apple Push Notifications service (APNs)",
   for production and for this app only. Apple lets you download it once.
2. Put three secrets into the relay, with `npx wrangler secret put <name> --config worker/wrangler.toml` or in
   Cloudflare's dashboard. They never go into the repo:

   | Name | What |
   |---|---|
   | `APNS_KEY` | the whole text of the `.p8` file |
   | `APNS_KEY_ID` | the key's ID |
   | `APNS_TEAM_ID` | the team ID of the membership |
3. `APNS_TOPIC` in `wrangler.toml` is the app's ID. Change it if you build the app under your own.

Without all four the relay sends nothing to Apple, and Android works as before.

### Logs

`wrangler.toml` turns Cloudflare's logs off, and they should stay off: the address of a request can hold a key, and
its headers hold the sender's internet address. To look for a fault, use `npx wrangler tail`, which keeps nothing.

## Local testing

```bash
pnpm --filter @opencoms/relay worker:dev     # runs the Worker locally on :8787
OPENCOMS_RELAY=http://127.0.0.1:8787 npx opencoms
```

`packages/relay/test/worker.test.ts` runs the real Workers runtime and checks
pairing, routing, long-poll, mailbox flush, token checks, unlink and the
remote MCP tools.
