# Claude for the Light Phone III

A small LightOS Tool that sends questions to Claude through a relay running on your own laptop. It's built on Light's SDK (https://github.com/lightphone/light-sdk), which is MIT licensed. The SDK's original README is in `README-light-sdk.md`.

- `tool/` is the "Claude" Tool. You type a question and the answer shows on the phone.
- `relay/claude_relay.py` runs on the laptop. It passes questions to Claude Code (your Claude Pro/Max plan) over a private HTTPS address from Tailscale Funnel, protected by a secret key.

No keys or addresses are stored in this repo. You enter them in the Tool's settings on the phone.

## Laptop relay

1. Install Claude Code and sign in: run `claude` once.
2. Run `python3 relay/claude_relay.py`. Run it with `--show-key` to print your secret key.
3. Run `tailscale funnel --bg 8787` and note the `https://….ts.net` address it gives you.

## Phone

Build the Tool with Light's developer dashboard, install it, then in Claude's settings enter the relay address and secret key, and tap Test connection.
