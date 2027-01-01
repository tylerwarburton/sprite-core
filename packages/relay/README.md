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
| **Cloudflare Workers** (`worker/`, the project's hosted relay) | $0 for a few hundred people a day; see the numbers in [docs/HOSTED_RELAY.md](../../docs/HOSTED_RELAY.md#cost) | The default for everyone: phone and bridge both dial out, so no firewall, VPN or Wi-Fi setup. One Durable Object (SQLite) per pairing. Deploy with `pnpm --filter @opencoms/relay worker:deploy`; see [docs/HOSTED_RELAY.md](../../docs/HOSTED_RELAY.md). |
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
| `APNS_KEY`, `APNS_KEY_ID`, `APNS_TEAM_ID`, `APNS_TOPIC` | Apple push for an iPhone app you signed yourself: the text of the `.p8` file, its ID, your team's ID and the app's ID |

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
   When its phone leaves, those 30 days start too. A pairing with a phone goes after 90 days in which
   neither the phone nor the computer came back. One from before this rule gets it at its next visit.
3. Phone: `POST /v0/pairs/:pair/claim` `{code, devicePub}` → `{deviceToken, secure, bridgePub}`.
   Older apps also send `deviceName`; the relay drops it.
   `devicePub` is required when `e=1`.
4. The relay sends the bridge a cleartext `pair.done` envelope (`from: "relay"`) `{deviceName: "phone", devicePub}`.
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
| `GET /v0/ws` | both | WebSocket, with the token in the `Authorization` header (`?token=…` works too, for older versions): every frame you receive is an envelope; send envelopes as frames; send `{"ctl":"ack","ids":[…]}` after handling. Replies: `{"ctl":"accepted","id"}` / `{"ctl":"nack","id","error"}`. `{"ctl":"ping"}` → `{"ctl":"pong","otherOnline"}`. A device also gets `{"ctl":"connect"}` when an agent asks to be let in: `GET …/sign-ins` |
| `POST /v0/pairs/:pair/push-token` `{token}` | device | register an FCM token, or `apns:` and Apple's token in hex (last 5 kept) |
| `GET /v0/pairs/:pair` | both | status, devices, online flags (bridge also gets `mcpUrl`) |
| `GET /v0/pairs/:pair/mcp-url` | both | the address for agents → `{mcpUrl}` |
| `POST /v0/pairs/:pair/mcp-url` | both | replace that address → `{mcpUrl}`; the old one stops working at once |
| `GET /v0/pairs/:pair/sign-ins` | device | agents that signed in without a key → `{url, requests: [{id, name, host, expiresAt}], connections: [{id, name, host, createdAt, lastAt}]}` (times in ms). `url` is the address to give to an agent. A relay from before this answers `404` |
| `POST /v0/pairs/:pair/sign-ins` `{id, allow: true, number}`, `{id, allow: false}` or `{id, remove: true}` | device | allow a request with the number from the browser, refuse it, or remove an agent → the same list; `403` for a wrong number (the third one is a no), `404` when there is no such one any more |
| `POST /v0/pairs/:pair/leave` `{pushToken?}` | device | this phone unlinked itself: its key, token and waiting messages go. The pairing stays, so the bridge can show a new code |
| `DELETE /v0/pairs/:pair` | both | unlink: revokes every token and drops the mailbox |

Unacked envelopes stay queued (24 h TTL, 500 per side, on the hosted relay also 20 MB) and are re-sent when a
socket connects. Progress and lists (`PASSING` in `src/hub.ts`) are queued only when the other side
isn't connected or doesn't ack within 4 seconds. More than 3,000 envelopes a minute from one side, or
300 that must be queued, get a `nack` ("too many messages"). `bridgeOnline: false` on a send means the device should show
"agent offline"; the message stays queued and is delivered when the bridge returns.

**Full.** When the hosted relay's Cloudflare account has used up its allowance, every call gets a `503`
with `{error, reason: "full", until?}` (`until` in ms, when known). Wait minutes, not seconds, before
trying again. Other failures are `500` with `reason: "down"`.

**Push.** When a `msg.agent` or `ask` arrives for a device with no open socket,
the relay sends an FCM high-priority *data* message
`{wake: "1"}`, the same for everyone. It only means "fetch your mailbox now".
iPhones and iPads get theirs from Apple, without Google: a visible "You have a new message.", also the same for
everyone, because Apple holds silent ones back. The app replaces the words on the device. An address that Apple says
is gone is forgotten.

### Encryption (suite `x1`)

```
key  = HKDF-SHA256(ikm = X25519(myPriv, peerPub), salt = utf8(pairId), info = "opencoms/x1", 32 bytes)
body = {"$enc":"x1","n":<24-byte nonce>,"c":XChaCha20-Poly1305(key, nonce, utf8(JSON(body) + "\n"), aad = "v|id|pair|from|type"),
        "h":HMAC-SHA256(HKDF-SHA256(ikm = key, no salt, info = "opencoms/x1h", 32 bytes), f(agent) f(thread) f(ts) f(n) f(c))}
f(x) = <length of x in UTF-8 bytes>:x, or - when the envelope has no x. ts is written as a whole number, n and c as in the body.
```

`h` locks the rest of the header to the body, so a relay can't hand a question to another
agent or show an answer as another agent's. Messages from before `h` don't have it, and
older versions pass over it. The line break at the end of the encrypted text says that the
message was sent with `h`: with the line break and without `h`, somebody took the proof off, and
the message is dropped, even if it is the first one. The first versions with `h` (phone app
0.1.685, computer 0.1.17) didn't send the line break. For them and for older ones, a side that has received one valid `h` drops later messages
without it (except `setup.*`), and remembers that until the next pairing. The relay needs no
change for it. `packages/protocol/fixtures/valid/encrypted-proof.json` is a test message
from such a first version, and `encrypted-proof-marked.json` one with the line break (receiver's private key: 32 bytes of 2, sender's: 32 bytes of 1). `wake` stays open to change:
it only decides whether to push.

What this doesn't stop: the relay can hold messages back, and it can write as a connector agent
(`x1s`), which the phone shows with the agent of that name. The ids that catch a repeated message
are kept in memory, so an old question to the same agent could be repeated after the computer restarts.

Envelopes from the remote MCP endpoint use `{"$enc":"x1s","e":<ephemeral pub>,"n","c"}`:
the same construction without `h` and the line break, with a fresh ephemeral key, so only the device can read it.
On Android this is libsodium (`crypto_scalarmult`, `crypto_aead_xchacha20poly1305_ietf_*`) plus HKDF.

Two deliberate cleartext cases in a pairing, because the relay itself must read them:
an `answer` to a question that came `from: "mcp"`, and a `msg.user` to an agent id
starting with `mcp` (a connector agent that picks it up with `check_inbox`).
The agent on the other end sees that text anyway. The relay reads it in passing and locks it at once (below). It drops such a message after a week if no agent fetches it.

### What is stored, and how

What the relay has to read in passing is never stored readable, because a host can bring back deleted
storage: Cloudflare can for 30 days. `src/lock.ts` does it. Each pairing has an X25519 key pair. The public half locks
answers for connectors, messages to them, the names of agents that signed in, and the agents' address.
The private half is stored only wrapped, once for each secret that may open it: the tokens of the computer and
the phone, the pairing code, the key in the agents' address and each signed-in agent's tokens. Those secrets are
stored as hashes. So the relay can open something only while somebody with one of them is asking.

This protects what is stored, also from whoever runs the relay. It can't protect from a relay whose code
was changed to keep what passes through.

Stored openly: random ids, public keys, times, counters, push addresses, one of 256 numbers for the network an agent asked
from (for an hour or so), the site a waiting sign-in came from only as a hash, and the header of each waiting message (agent, conversation, type).

A pairing from before this is locked at its first visit. Its old record stays for three days, so that the relay
can go back a version, or until its phone leaves or its address is replaced. Agents that had signed in must do it again. The ids they registered with stay good (kept as hashes, `oldClients`), because Claude and ChatGPT use theirs again.

### Reported answers (hosted relay only)

`POST /v0/reports` `{agent, reason, text, note?, app?}` takes an answer that a person
chose to report in the app, in clear text and without who they are. It takes 10 an hour from one address
and deletes each report after 30 days. `reason` is `harmful`, `sexual`, `hateful`, `wrong` or `other`.
The project owner reads them:

```bash
npx wrangler secret put REPORTS_TOKEN --config worker/wrangler.toml   # once: a long random text
curl -H "Authorization: Bearer <that text>" https://<relay>/v0/reports
```

### Remote MCP

`<PUBLIC_URL>/mcp/<pair>/<secret>` (Streamable HTTP, stateless) serves
`notify_me`, `ask_me`, `get_answer`, `check_inbox`, `reply`, `set_mood`
(SPEC.md §4). The secret in the path works in clients that can't set headers;
`Authorization: Bearer <secret>` on `/mcp/<pair>` also works.

`<PUBLIC_URL>/mcp/<pair>`, with no key in it, is the better address for clients
that can sign in (OAuth 2.1 with PKCE and dynamic client registration; the `401`
points to the metadata). The browser shows a number, and the person types it on
the phone. Only the phone can allow an agent, only with that number, and the
bridge's token can't. The agent's name and site are what it says about itself,
so they prove nothing. The pairing's id is hard to guess but no secret, so
asking is limited: four wait at once (two from one network), a waiting one is
never pushed out, 15 an hour (five from one network), and none for an hour after
three refusals. A refresh token that turns up after it was replaced ends that
connection. Each agent has its own tokens (an hour, then
renewed; kept as hashes), gone after 90 days without use. Up to 20 per pairing.

Each pairing has a
daily reach-out budget (default 10) shared by `notify_me` and `ask_me`.

`status.ref` and `msg.agent.replyTo` hold the id of the `msg.user` being answered.
