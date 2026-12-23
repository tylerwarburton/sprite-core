# OpenComs voice, an OpenClaw plugin

Lets the OpenComs phone app use an ElevenLabs key that stays on the OpenClaw server.

- Adds one route, `POST /opencoms/voice`, behind OpenClaw's normal gateway sign-in.
- Trades the key for [single-use passes](https://elevenlabs.io/docs/api-reference/tokens/create) that die after 15 minutes, and lists the account's voices.
- Never returns the key or writes it to a log. Adds no tools, so agents can't use it.
- At most 30 requests a minute.

The OpenComs bridge calls it with the gateway address and token it already has.

## Install

Copy this folder to the server, then add to `~/.openclaw/openclaw.json` and restart the gateway:

```json
{
  "plugins": {
    "load": { "paths": ["/path/to/openclaw-voice"] },
    "entries": { "opencoms-voice": { "enabled": true, "config": { "keyFile": "/path/to/file.env" } } }
  }
}
```

`keyFile` is an env file with `ELEVENLABS_API_KEY=...`. Leave it out to use OpenClaw's own environment. If `plugins.allow` is set, add `opencoms-voice` to it.

To remove it, delete those two entries and restart.

Tested with OpenClaw 2026.12.18. Tests: `node --test`
