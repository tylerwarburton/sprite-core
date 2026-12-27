# Plan: Old Friends

For the [Checkmate entry](entry.md). Nothing here is built. Read on December 26, 2026.

## Why this idea

| Score | Points | What we have |
|---|---|---|
| Useful to others | 30 | Any project with apps or devices in the field has this problem |
| Easy to reuse | 20 | One settings file and one command that reads a message |
| Well built | 20 | Small, and tested with planted mistakes |
| Original idea | 20 | Tools such as [Buf](https://buf.build/docs/breaking/) compare schemas. This one runs the real old and new code on real messages. Look for similar tools again before claiming more |
| Clear demo | 10 | Green tests, a broken phone, one red line |

The other idea was a check that keeps the bridge from running a command that came in a message. It matters to us, but few other projects have that rule.

## The experiment

On December 26, in a copy of `packages/protocol`, we renamed `replyTo` to `inReplyTo` in the code, schema, samples and tests. All 99 tests passed. Reading the 49 valid samples across the two versions with the JSON Schema failed for one message in each direction, `msg-agent-part.json`, where the field is required. In `msg.agent` the field is optional, so the schema accepted the message and the value would have been lost without a word. That's why the check also compares what goes in with what comes out.

## Smallest version

A settings file:

```yaml
samples: packages/protocol/fixtures/valid
read: node read-message.mjs     # a message on stdin, what was understood on stdout
against: [opencoms-v0.1.12, opencoms-v0.1.13]
```

(The tags are examples. Use releases that exist.)

1. Check out each earlier release next to the pull request.
2. Run both readers on both sets of samples.
3. Compare input and output field by field.
4. Allow a new message type that an old version ignores. Anything else unknown is an error unless the pull request lists it with a reason.
5. Print one line for each problem.

Its own tests: a renamed required field, a renamed optional field, a changed type, a removed message, a new optional field (fine), a new message type (fine).

## Before the event

- [ ] Sign up and look at the [configuration](https://www.chainguard.dev/docs/chainguard/checks/configuration): `.chainguard/ci.yaml` with `version: 1`, `environment` and `checks`
- [ ] Find out if it works on a personal GitHub account, or needs an organization
- [ ] Find out if a check can read the repository's older versions. If not, it downloads them, and `network.egress` has to allow the host
- [ ] Decide where it lives. Better in its own repository, because others should copy it. The owner decides, because the Chainguard app gets access to it

## The four days

| Day | Done |
|---|---|
| Jan 27, afternoon | It runs on one pull request and says hello |
| Jan 28 | New reads old, old reads new |
| Jan 29 | Lost fields, clear messages, its own tests |
| Jan 30 | A second project, the best save, README, video |
| Jan 31, by 10 AM | Submitted, three and a half hours early |

Twilio is due on January 25, so the two don't overlap.

Cost: none expected. The event page says the Starter plan is free, with 30,000 minutes of computing a month and no card.
