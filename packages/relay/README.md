# @opencoms/relay

The small always-on server between the phone and the bridge (SPEC.md §2). It is
dumb on purpose: a per-pairing mailbox, FCM "wake up" pushes, and the remote MCP
endpoint. For end-to-end encrypted pairings it only ever stores ciphertext.

```
phone/watch ──HTTP or WS──▶ relay ◀──WS── bridge (npx opencoms)
                              ▲
             Claude app / ChatGPT / Cursor ── remote MCP (/mcp/<pair>/<secret>)
```

## Run it

```bash
pnpm --filter @opencoms/relay dev                 # localhost:8787
PUBLIC_URL=https://relay.example.com DATA_FILE=/data/relay.json node dist/cli.js
docker build -f packages/relay/Dockerfile -t opencoms-relay . && docker run -p 8787:8787 opencoms-relay
fly launch --config packages/relay/fly.toml       # Fly.io
```

Most people never run this by hand: `npx opencoms` with no relay set uses the
project's hosted relay, and `--local` starts one inside the bridge on your LAN.

### Getting a public relay today

| option | cost | good for |
|---|---|---|
| **Cloudflare Workers** (`worker/`, the project's hosted relay) | $0 on the free plan at hobby scale; idle sockets hibernate and cost nothing | The default for everyone: phone and bridge both dial out, so no firewall, VPN or Wi-Fi setup. One Durable Object (SQLite) per pairing. Deploy with `pnpm --filter @opencoms/relay worker:deploy`; see [docs/HOSTED_RELAY.md](../../docs/HOSTED_RELAY.md). |
| `npx opencoms --tunnel` | free, no account | Relay runs on your computer, published over HTTPS by a Cloudflare quick tunnel (`cloudflared` must be installed). Phone works off Wi-Fi, and the MCP URL works in the Claude/ChatGPT apps. URL changes every run, so you re-scan the QR after a restart. |
| Fly.io (`fly.toml` here) | about $2-3/month for one always-on small machine | A permanent `https://<app>.fly.dev` relay with a volume for `DATA_FILE`. Set `PUBLIC_URL` and the FCM secret with `fly secrets set`. |
| Any VPS / home server with Docker | your box | `docker run -p 8787:8787 -e PUBLIC_URL=https://... -v relay:/data -e DATA_FILE=/data/relay.json opencoms-relay` behind any HTTPS reverse proxy. |

Avoid hosts that sleep idle services (e.g. free web tiers that spin down): the
bridge keeps a WebSocket open and a sleeping relay can't send pushes.

| env | meaning |
|---|---|
| `PORT`, `HOST` | listen address (default `0.0.0.0:8787`) |
| `PUBLIC_URL` | URL advertised in pairing links and MCP URLs (https in production) |
| `DATA_FILE` | JSON file for pairings + mailboxes; omit for memory only |
| `ALLOW_INSECURE=1` | allow plaintext (non-E2E) pairings. Never on a public relay. |
| `FCM_SERVICE_ACCOUNT` or `GOOGLE_APPLICATION_CREDENTIALS` | Firebase service account JSON for push |

## Wire contract (v0)

Envelopes are exactly SPEC.md §3. Binary values are base64url without padding.

### Pairing

1. Bridge: `POST /v0/pairs` `{bridgePub}` (or `{secure:false}` on a dev relay)
   → `{pair, bridgeToken, code, codeExpiresAt, mcpUrl, secure}`.
2. Bridge shows a QR whose text is
   `opencoms://pair?r=<relayUrl>&p=<pair>&c=<code>&e=<1|0>&k=<bridgePub>&s=<secret>`.
   `s` is made by the bridge and is never sent to the relay.
   The code is single use and expires after 10 minutes. `POST /v0/pairs/:pair/code`
   (bridge token) issues a new one.
   One address can make 10 new pairings a minute, then gets a `429`. A pairing no phone
   joined goes after a day, or after 30 days without its computer once that has connected.
   A pairing a phone has joined never expires, even when that phone leaves.
3. Phone: `POST /v0/pairs/:pair/claim` `{code, deviceName, devicePub}` → `{deviceToken, secure, bridgePub}`.
   `devicePub` is required when `e=1`.
4. The relay sends the bridge a cleartext `pair.done` envelope (`from: "relay"`) `{deviceName, devicePub}`.
5. Phone: sends `pair.accept` `{devicePub, proof}` in the clear, where `proof` is an
   HMAC keyed with `s` (SPEC.md §6). The bridge doesn't trust the `devicePub` the relay
   reported until this checks out.

After a re-scan the relay seals MCP messages to the newest device key.

Tokens are opaque to clients. They happen to start with the pair id
(`b_<pair>.<secret>`, `d_<pair>.<secret>`) so the Cloudflare front Worker can
route a socket to its pairing without a lookup table.

Every later call sends `Authorization: Bearer <token>`. The token decides the side
(bridge or device). Devices must send `from: "phone"|"watch"`, the bridge `from: "bridge"`.

### Moving envelopes

| call | who | what |
|---|---|---|
| `POST /v0/pairs/:pair/envelopes` | both | one envelope or an array → `{accepted, rejected, bridgeOnline \| deviceOnline}` |
| `GET /v0/pairs/:pair/envelopes?wait=25` | both | long poll (max 55 s) → `{envelopes}` |
| `POST /v0/pairs/:pair/ack` `{ids}` | both | remove handled envelopes from your mailbox |
| `GET /v0/ws?token=…` | both | WebSocket: every frame you receive is an envelope; send envelopes as frames; send `{"ctl":"ack","ids":[…]}` after handling. Replies: `{"ctl":"accepted","id"}` / `{"ctl":"nack","id","error"}`. `{"ctl":"ping"}` → `{"ctl":"pong","otherOnline"}` |
| `POST /v0/pairs/:pair/push-token` `{token}` | device | register an FCM token (last 5 kept) |
| `GET /v0/pairs/:pair` | both | status, devices, online flags (bridge also gets `mcpUrl`) |
| `GET /v0/pairs/:pair/mcp-url` | both | the address for agents → `{mcpUrl}` |
| `POST /v0/pairs/:pair/mcp-url` | both | replace that address → `{mcpUrl}`; the old one stops working at once |
| `POST /v0/pairs/:pair/leave` `{pushToken?}` | device | this phone unlinked itself: its name, key, token and waiting messages go. The pairing stays, so the bridge can show a new code |
| `DELETE /v0/pairs/:pair` | both | unlink: revokes every token and drops the mailbox |

Unacked envelopes stay queued (24 h TTL, 500 per side) and are re-sent when a
socket connects. `bridgeOnline: false` on a send means the device should show
"agent offline"; the message stays queued and is delivered when the bridge returns.

**Push.** When a `msg.agent` or `ask` arrives for a device with no open socket,
the relay sends an FCM high-priority *data* message
`{pair, id, type, agent, summary?}`. It only means "fetch your mailbox now".
`summary` is included only on plaintext (dev) pairings.

### Encryption (suite `x1`)

```
key  = HKDF-SHA256(ikm = X25519(myPriv, peerPub), salt = utf8(pairId), info = "opencoms/x1", 32 bytes)
body = {"$enc":"x1","n":<24-byte nonce>,"c":XChaCha20-Poly1305(key, nonce, utf8(JSON(body)), aad = "v|id|pair|from|type")}
```

Envelopes from the remote MCP endpoint use `{"$enc":"x1s","e":<ephemeral pub>,"n","c"}`:
the same construction with a fresh ephemeral key, so only the device can read it.
On Android this is libsodium (`crypto_scalarmult`, `crypto_aead_xchacha20poly1305_ietf_*`) plus HKDF.

Two deliberate cleartext cases in a pairing, because the relay itself must read them:
an `answer` to a question that came `from: "mcp"`, and a `msg.user` to an agent id
starting with `mcp` (a connector agent that picks it up with `check_inbox`).
The agent on the other end sees that text anyway. The hosted relay drops such a message after a week if no agent fetches it.

### Reported answers (hosted relay only)

`POST /v0/reports` `{agent, reason, text, note?, app?}` takes an answer that a person
chose to report in the app, in clear text and without who they are. It takes 10 an hour from one address
and deletes each report after 90 days. `reason` is `harmful`, `sexual`, `hateful`, `wrong` or `other`.
The project owner reads them:

```bash
npx wrangler secret put REPORTS_TOKEN --config worker/wrangler.toml   # once: a long random text
curl -H "Authorization: Bearer <that text>" https://<relay>/v0/reports
```

### Remote MCP

`<PUBLIC_URL>/mcp/<pair>/<secret>` (Streamable HTTP, stateless) serves
`notify_me`, `ask_me`, `get_answer`, `check_inbox`, `reply`, `set_mood`
(SPEC.md §4). The secret in the path works in clients that can't set headers;
`Authorization: Bearer <secret>` on `/mcp/<pair>` also works. Each pairing has a
daily reach-out budget (default 10) shared by `notify_me` and `ask_me`.

`status.ref` and `msg.agent.replyTo` hold the id of the `msg.user` being answered.
