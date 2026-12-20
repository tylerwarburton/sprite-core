# Instructions for agents working in this repo

- SPEC.md is the contract. Read it before changing anything. Protocol changes (`packages/protocol`) land first, alone, in their own PR.
- Work in one workstream from WORKSTREAMS.md per branch/PR. Keep PRs small.
- Build against the protocol with mocks; do not wait for other components.
- Every change ships with tests. Never skip or disable a test to get green.
- Agents appear under their real product names (Claude, ChatGPT, Gemini...), never invented characters. No vendor logos or marks, and no imitations of official voices.
- No secrets in the repo. Provider keys live on the bridge host or the phone keystore only.
