# Callin.io hackathon

[Event and rules](https://callin.io/hackathon) · register by January 7, 2027, 5:59 PM Eastern · build January 8, noon to January 10, noon Eastern · track "Safe actions"

> **Draft. Not built.** The text describes the [plan](plan.md). The work happens in the 48 hours. Check every sentence against what works before submitting.

## Name and tagline

**Ask the Boss**: the phone agent takes the call, and a person's watch says yes.

## Description

**The problem.** A phone agent can answer questions well and still do one expensive thing wrong. A caller talks it into a refund, or it mishears fifteen as fifty. So businesses don't let it do anything that matters.

**What it does.** A customer calls a small repair shop. The agent, made with Callin.io, answers and says it is an AI. The customer asks for a refund. The agent says it will check with the owner. The owner's watch buzzes and shows exactly what would happen: "Refund $80 for order 1042?" The owner taps Yes. Our server makes the refund, and the agent tells the customer, still on the same call.

**What makes it safe.**

- **The caller can't approve.** The yes comes from a different person on a different device.
- **The agent can't approve either.** It can only ask. Our server looks up the order and does the refund itself.
- **What was shown is what is done.** The amount comes from the order, not from what the agent heard.
- **No answer means no.** After 60 seconds the agent offers a call back.
- **Once.** Asking twice for the same order doesn't refund it twice.

**How we use Callin.io.** The agent, its voice and its phone number run on Callin.io. During the call it uses a custom tool that calls our server, plays a sound while it waits, and tells the caller what happened.

**What existed before.** OpenComs, our open source app, which already shows an agent's question on a phone and watch. New in these 48 hours: LIST GOES HERE.

**Tested on real calls.** NUMBER of calls, NUMBER worked, and what went wrong in the others.

## To hand in

- [ ] Repository, with the older code declared
- [ ] Video of at most 3 minutes
- [ ] One-page summary: the text above
- [ ] If possible, a number to call. For judges, the approval comes from a demo owner, and the page says so
