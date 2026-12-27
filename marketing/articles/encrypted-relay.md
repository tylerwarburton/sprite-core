---
title: "How a relay can deliver your agent's messages without reading them"
published: false
description: "The pairing, the encryption and the honest limits of the relay between an Android phone and the AI agents on your computer."
tags: security, cryptography, opensource, ai
cover_image: images/cover-relay.jpg
---

Your AI agent runs on your computer. Your phone is on mobile data, behind a carrier's network. Your computer is behind a home router, maybe a VPN and a firewall. Neither can call the other.

The usual fix is a server in the middle that both sides connect out to. That server then carries your calendar, your code and the commands you allow on your own machine, so it had better not be able to read them.

[OpenComs](https://github.com/tylerwarburton/sprite-core/tree/claude/project-thread-wgjjcl) is an open source app that connects AI agents to an Android phone and a Wear OS watch. Its server is called the relay. This article shows how the relay is kept out of your messages, which ones it can still read, and a hole we found while writing it.

## Three programs and a mailbox

- **The phone app.** The watch talks to it, and it talks to the relay.
- **The bridge**, a Node program you start with `npx opencoms` on the computer where your agents run.
- **The relay**, a small service on Cloudflare Workers.

The phone and the bridge both connect out to the relay, so there is no port to open. The relay keeps a mailbox for each side. A message stays there until the other side confirms that it has it, for 24 hours at most.

Each pairing of a phone and a computer gets its own Durable Object, which is Cloudflare's name for a small server with its own storage.

## Pairing: the secret goes through the camera

Suppose the phone and the computer simply sent each other their public keys through the relay. A dishonest relay could hand each of them its own key instead, decrypt everything, encrypt it again and pass it on. Both sides would see a working, "encrypted" connection.

OpenComs gets around this with your phone's camera, which the relay has no part in. The bridge shows a QR code that holds this link:

```
opencoms://pair?r=<relay>&p=<pairing>&c=<code>&e=1&k=<bridge public key>&s=<secret>
```

![The QR code carries the computer's key and a secret straight to the phone. The relay only passes the phone's key and a proof.](images/pairing.jpg)

- `k` is the computer's public key. The phone reads it from the screen, so the relay can't replace it.
- `s` is 32 random bytes. **It is never sent to the relay.**

The phone makes its own key pair and claims the pairing at the relay with the one-time code `c`. Then it proves to the computer that it saw the QR code:

```
proof = HMAC-SHA256(s, "opencoms/pair1|<pairing>|<bridge key>|<phone key>")
```

The bridge knows `s`, so it can check the proof. The relay doesn't know `s`, so it can't make a proof for a key of its own. Until a proof checks out, the bridge won't use the key that the relay reported. The secret works once and expires with the code after 10 minutes.

## What a message looks like

Both sides now have each other's public key. They turn that into one shared key:

```
shared = X25519(my private key, their public key)
key    = HKDF-SHA256(shared, salt = pairing id, info = "opencoms/x1")
```

Every message body is encrypted with XChaCha20-Poly1305 and a fresh random 24-byte nonce. A nonce that long can be picked at random for every message without worrying about a repeat.

Here is a real one, made by running the project's own code. The question was "What's left on my calendar today?"

```json
{
  "v": 0,
  "id": "01MATDBZC8B2DYFFX6J06FX2FF",
  "ts": 1798330252680,
  "pair": "p_demo",
  "from": "phone",
  "type": "msg.user",
  "agent": "claude-code",
  "thread": "t_1",
  "body": {
    "$enc": "x1",
    "n": "hM-FZY0D9joDx8VmRUmpeift31FBLIuY",
    "c": "gLVTsHOe9TSpvRH1D8i_5kErO1B1bqL6VCfLkPFbO6N0IIV71_Hkb5sqxwNkfJ01KWNxXqrrFa5yNN-7Lw",
    "h": "TCnn1ECslmXicY_pIYNnWOIF8kO854rltXPDZKv9_6k"
  }
}
```

The relay reads the outside to know where the message goes. It can't read the body.

It can't change the outside unnoticed either. The version, message id, pairing, sender and type are bound to the encrypted body (`c`), so changing one makes decryption fail. The agent, the conversation and the time are covered by `h`, a second check made with a key that only the two ends can derive:

```
h = HMAC-SHA256(HKDF-SHA256(key, info = "opencoms/x1h"), agent, thread, ts, n, c)
```

Each field goes in with its length in front, so that the end of one can't pass as the start of the next. The encrypted text also ends with a line break, which says "this was sent with `h`". The relay can delete `h`, but it can't delete the line break. We changed the message above in different ways and gave it to the bridge's own code:

| Changed | Result |
|---|---|
| `type`, `id`, `from` or `pair` | Refused: `invalid tag` |
| `agent`, `thread` or `ts` | Refused: `the agent, conversation or time was changed on the way` |
| Body replaced with plain text | Refused: `refusing plaintext msg.user on an encrypted pairing` |
| `h` removed and `agent` changed | Refused: `the proof of its agent was taken off on the way` |

`wake`, which tells the relay whether to push, isn't covered. Nothing else depends on it.

### The check that was missing

`h` is new. While checking an earlier draft of this article against the code, we ran the same test, and a message with a changed `agent` was accepted. Whoever took over the relay couldn't have read your question, but could have handed it to another of your agents, or shown an answer under another agent's name. We fixed that before publishing.

The first fix had a hole as well. A message without `h` had to be accepted, because older versions don't send it, so a relay could have deleted `h` from every message and passed one side off as an older version. The line break closes that hole. JSON allows it at the end, so older versions read the message as before, and nobody has to pair again.

Both sides need the fix: `opencoms` 0.1.18 or later on the computer, and app 0.1.900 or later on the phone. Both came out on December 27, 2026.

## Pushing without telling Google

A sleeping phone can't hold a connection open, so something has to wake it. On Android that is Google's Firebase Cloud Messaging.

The relay is built to send a push with two values: the pairing id and the id of the message to fetch. It leaves out the words, the type and the agent's name. The app wakes up, fetches the message from the relay and decrypts it on the phone.

Push isn't switched on in the current test builds. For now, a message that arrives while the app is asleep waits at the relay until the app connects again.

## What the relay can see

Even when every message is encrypted, the relay knows:

- When you send messages, how many, and how big they are.
- Which agent a message is for, and which conversation it belongs to.
- What kind of message it is: a question, an answer, a request for your OK.
- Your phone's model, both public keys and the phone's push address, if it has one.
- Like any server you connect to, your IP address.

![Left: what the relay can read, such as time, size and agent. Right: what it can't read, such as your words, files and commands.](images/what-the-relay-sees.jpg)

## Where the relay does read text

**Agents that connect over the internet.** An agent that doesn't run on your computer can still reach you through your personal OpenComs address, using the Model Context Protocol (MCP). The relay itself answers those calls, so **it handles their text in readable form**. That covers what the agent sends you, your answers to its questions, and messages you send to it. The relay encrypts what goes to your phone before it stores it. A message you send to such an agent is stored readable until the agent fetches it, for a week at most.

**Reports.** If you report an answer in the app, that text goes to the project in readable form, without saying who you are, and is deleted after 90 days.

**Pairings without encryption.** You can switch encryption off for testing on your own network. The hosted relay refuses such pairings.

The relay isn't the only place your words pass through. The company behind your agent still sees what you ask it. Speech recognition may use an online service, depending on the one you choose. Between the watch and the phone, OpenComs uses Google's Data Layer, with the [encryption Google describes](https://developer.android.com/training/wearables/data/overview).

## Known limits

**Older versions aren't fully covered.** Until both the phone and the computer have the fix, a relay that was taken over could still misdirect messages, though not read or rewrite them.

**It could deliver an old message again.** The bridge ignores an id it has already handled, but keeps that list in memory. After a restart, it would accept a stored copy, though only for the same agent as before.

**It could hold messages back.** Encryption can't make anyone deliver the mail.

**It could write to your phone as an internet agent.** The relay runs the address those agents use, so it can also create such messages, and the phone shows them with the agent of that name. It can't create requests for your OK this way: the phone accepts those only from your computer's key.

**There is no forward secrecy.** The shared key stays the same until you pair again. Someone who recorded the traffic and later stole the private key from your phone or computer could read it. On the phone, that key is wrapped by a key in the Android Keystore. On the computer, it's in a file in your user folder, so programs running as you can read it.

**Nobody outside the project has audited it.** The building blocks are well-known libraries, but we chose how to combine them, and we could have made another mistake. If you want to look for one, start with [`crypto.ts`](https://github.com/tylerwarburton/sprite-core/blob/claude/project-thread-wgjjcl/packages/relay/src/crypto.ts) and [`pair-proof.ts`](https://github.com/tylerwarburton/sprite-core/blob/claude/project-thread-wgjjcl/packages/bridge/src/pair-proof.ts). Both are short.

## Running your own

If you'd rather not trust ours, the relay is in the same repository. It also runs as a plain Node program or in Docker:

```bash
npx opencoms --relay https://relay.example.com   # your own relay
npx opencoms --local                             # no server: the relay runs inside the bridge, on your Wi-Fi
```

Encryption stays on in both cases.

You can also watch the whole thing work without a phone. [CONTRIBUTING.md](https://github.com/tylerwarburton/sprite-core/blob/claude/project-thread-wgjjcl/CONTRIBUTING.md) has two commands: one starts the bridge with an agent that repeats what you say, the other plays the phone.

---

*Drafted with AI and checked against the code of OpenComs 0.1.18 on December 27, 2026. OpenComs is MIT licensed and isn't affiliated with the companies whose products it connects to.*
