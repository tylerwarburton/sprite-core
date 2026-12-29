# Security

Found a way to read someone's messages, run something on their computer, or get at their keys? Please tell us privately, not in an issue or a pull request.

**[Report it privately](https://github.com/tylerwarburton/sprite-core/security/advisories/new)** (needs a GitHub account). Only you and the people who run OpenComs can see it. No GitHub account? Write to [contact@opencoms.app](mailto:contact@opencoms.app). Useful to know:

- what someone could do with it, and what they need first
- the steps to make it happen
- the versions of the phone app, the watch app and `npx opencoms`

Leave out real keys, tokens, pairing links and private messages. We answer you there, tell you when it's fixed, and name you as the finder if you like.

## What gets fixed

Only the newest version. The phone app and `npx opencoms` update themselves.

## What counts

- **Yes:** the phone and watch apps, `npx opencoms`, the relay, the messages between them, and how updates are built and checked.
- **Known:** until version 1, the test apps are signed with a key that is public in this repo, so install them only from [this repo's releases](https://github.com/tylerwarburton/sprite-core/releases).
- **Not ours:** Claude, ChatGPT, Grok and the other AIs. Report those to the company behind them.

Please test only with your own devices, accounts and pairings, and don't flood the shared relay. It serves everyone. To try harder things, [run your own](packages/relay/README.md).
