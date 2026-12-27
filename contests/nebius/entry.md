# Nebius AI Builder Hackathon

[Event](https://nebiusaibuilderhackathon.devpost.com/) · [Rules](https://nebiusaibuilderhackathon.devpost.com/rules) · due March 11, 2027, 3:00 PM Eastern

> **Draft. Second look isn't built.** Parts marked **[not built]** describe the [plan](plan.md). Check each sentence against the finished feature, then remove the marks. Why this idea: [ideas.md](ideas.md).

## Name and tagline

**OpenComs Second look**: before you allow it, three open models read it.

## Description

**The problem.** Coding agents ask before they run a command or change a file. People say yes to almost all of it: Anthropic reports [93%](https://www.anthropic.com/engineering/claude-code-auto-mode), and says they stop reading closely. On a watch, a long command is even harder to judge.

**Who it's for.** People who let coding agents work while they are away from the desk.

**What OpenComs does.** It connects the AI agents on your computer to your Android phone and Wear OS watch. When Claude Code, Codex or GitHub Copilot needs an OK, you read the request on your wrist and allow or deny it.

**What Second look adds. [not built]** Three open models from different makers read the exact request and compare it with what you asked for. Your watch shows one line: what they flag, or that they disagree. Your phone shows what each one said and the words it means. They never decide. The full request stays above the buttons, and "nothing flagged" never means "safe".

**How we use Nebius. [not built]** The OpenComs program on your computer calls Nebius Token Factory directly, with your own key. One key reaches all three models: NVIDIA Nemotron 3.5 Super VL, GLM-5.3-Flash and gpt-oss-120b. They run at the same time and return fixed JSON. If you sent a photo with your message, Nemotron reads it too. Code then checks that the words a model quotes are really in the request, and drops the flag if they aren't.

**Does it help? [not built]** We test it on made-up requests, one model against three. The requests, the script and the results are in the repository. RESULT GOES HERE, good or bad.

**Privacy. [not built]** Second look is off until you turn it on. It sends the request and your message to Nebius, after cutting out the kinds of keys and passwords it knows. It can miss some.

**How it's built.** Kotlin and Compose on phone and watch, TypeScript on the computer and the relay. Messages between phone and computer are encrypted, so the relay can't read them. MIT license.

## What changed since December 18, 2026

OpenComs was written from scratch starting December 19, 2026, after an earlier watch prototype. **[not built]** For this contest we added Second look: the check on the computer, its line on phone and watch, the test, and a demo for the terminal.

## Try it [not built]

1. With only a Nebius key: `npx opencoms second-look demo` runs made-up requests in the terminal.
2. With an Android phone, and a Wear OS watch if you have one: install the test build, pair, and ask the echo agent for a practice request.

## Video, under 3 minutes [not built]

| Time | Picture | Words |
|---|---|---|
| 0:00 | A watch buzzes, away from the desk. A long command | "My agent wants to run this. Would you read it?" |
| 0:15 | The person asks an agent to clear a cache | What OpenComs is, in one sentence |
| 0:35 | The request arrives, then the line: "3 of 3 flag this" | What the models saw. Deny |
| 1:05 | Another request: "They disagree" | The phone shows each model's words |
| 1:35 | A photo sent with the message | What Nemotron read in it |
| 1:55 | A simple drawing of the path | Three models, one Token Factory key, the quote check |
| 2:20 | The test result | What it caught and what it missed |
| 2:40 | The watch | "You still decide." |

Film the real app with neutral agent names and no logos, also in the terminal and on the phone's home screen. Company names are trademarks too, so letters alone aren't enough. No music, or music we may use. Use made-up files.

## To submit

- [ ] Second look works, and all **[not built]** marks are gone
- [ ] Public repository; GitHub shows the MIT license under About
- [ ] A README with setup steps and Second look on the branch judges land on
- [ ] The text above and a public YouTube video
- [ ] Free to try until judging ends on April 9, 2027
- [ ] NVIDIA chosen as partner tool, with the model version and "Nebius Token Factory" as host
- [ ] The feedback questions, answered from notes taken while building
- [ ] The rules read again
