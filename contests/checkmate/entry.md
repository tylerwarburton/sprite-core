# Checkmate

[Event](https://www.wemakedevs.org/hackathons/checkmate) · [Rules](https://www.wemakedevs.org/hackathons/checkmate/rules) · build January 27, 1:30 PM to January 31, 2027, 1:30 PM Eastern · main track, "Build Your Own Check"

> **Draft. The check isn't built.** The text describes it as planned in [plan.md](plan.md). Only work done during the event is judged, so the code gets written then.

## Name and tagline

**Old Friends**: can last month's app still read today's messages?

## Description

**The problem.** An app on a phone, a program on a computer and a server get updated on different days. For a while, old and new versions talk to each other. Change a message in all your code and all your test data at once, and every test passes. The old app on somebody's phone still breaks.

**It's our own problem.** OpenComs connects AI agents on a computer to a phone and watch. Its messages exist in TypeScript, Kotlin and a JSON Schema. We renamed one field everywhere at once as an experiment. All 99 tests of the message package passed, and the previous version could no longer read one of our 49 sample messages.

**What it does.** On every pull request, the check runs your own readers against your own sample messages, across versions:

- **New reads old.** The code in the pull request reads the samples from earlier releases.
- **Old reads new.** The code of earlier releases reads the samples in the pull request.
- **Nothing gets lost quietly.** A reader can accept a message and still drop a field it no longer knows. The check compares what went in with what came out, and names the field.

If something breaks, it says which message, which field and which version, in one line each.

**Use it in your project.** You tell it where your sample messages are and which command reads one. It doesn't care about the language. RESULT GOES HERE: the other open project we tried it on, and what it said.

**What it can't do.** It only knows the messages you have samples of.

**How we use Chainguard Checks.** The check is defined in `.chainguard/` and runs on every pull request that touches messages. LINK TO THE RUN GOES HERE.

## Best save

The pull request that renames `replyTo` to `inReplyTo` in the code, the schema and the samples. The normal tests are green. Old Friends is red: "msg-agent-part: version X needs `replyTo`". The fix keeps the old field and adds the new one. Green.

This is a planted mistake, as the event asks for, and the text has to say so.

## Video, under 3 minutes

| Time | Picture |
|---|---|
| 0:00 | A phone with an old app version. A message arrives and can't be read. |
| 0:20 | The pull request that caused it: all tests green |
| 0:45 | The same pull request with the check: red, one line that says why |
| 1:20 | The fix, and green |
| 1:45 | Adding it to another project: one file, one command |
| 2:30 | What it can't do, and where to get it |

## What to submit

- [ ] Public repository on github.com with an open source license and a README
- [ ] At least one check in `.chainguard/`, running on Chainguard Checks
- [ ] The best save pull request
- [ ] Video of at most 3 minutes
- [ ] What existed before the event: OpenComs and its messages. What is new: the check
- [ ] The owner signs up for Chainguard Checks through the event page and registers with the organisation ID
