# Ask: a Claude client for the Light Phone III

"Ask" is a small LightOS Tool for sending questions to Claude, Anthropic's AI assistant, from a Light Phone III. It works through a relay running on your own laptop and uses your own Claude account. It's an independent personal project, not made or endorsed by Anthropic or Light.

It's built on Light's SDK (https://github.com/lightphone/light-sdk), which is MIT licensed. The SDK's original README is in `README-light-sdk.md`.

- `tool/` is the "Ask" Tool. You type a question and the answer shows on the phone.
- `relay/claude_relay.py` runs on your laptop. It passes questions to Claude Code, which is signed in with your own Claude plan. The phone reaches it over a private HTTPS address from Tailscale Funnel, protected by a secret key.

## Privacy

- **What leaves the phone:** only the questions you type, plus a conversation ID. They go to the relay on your own laptop, which sends them to Anthropic through Claude Code under your Claude account. See Anthropic's privacy policy: https://www.anthropic.com/legal/privacy
- **What stays on the phone:** the relay address, your secret key, and your last 20 exchanges, all in the Tool's private storage.
- **What isn't collected:** there are no analytics, tracking, ads or third-party servers. The developer of this Tool never sees your questions.
- **No keys in this repo:** no keys or addresses are stored here. You enter them in the Tool's settings.
- **Limits on Claude:** on the laptop, Claude can use web search only. It can't run commands or read your files. If you turn on ESPN fantasy scores (below), Claude also gets one read-only tool that reads your league's scoreboard; your ESPN login stays in a file on the laptop that Claude can't read, and is only sent to ESPN.

## Laptop relay

1. Install Claude Code and sign in to your Claude account: run `claude` once.
2. Run `python3 relay/claude_relay.py`. Run it with `--show-key` to print your secret key.
3. Run `tailscale funnel --bg 8787` and note the `https://….ts.net` address it gives you.

### Optional: ESPN fantasy football scores

Keep `espn_scores.py` in the same folder as `claude_relay.py`, then run `python3 relay/espn_scores.py --setup` once. It asks for your league ID, and for a private league your `espn_s2` and `SWID` cookies, and saves them to `~/.claude-relay/espn.json` on the laptop. Run `--test` to see what Claude will see, or `--remove` to turn it off. Ask things like "How's my fantasy matchup?"

## Phone

Install the Tool. In Ask's settings, enter the relay address and secret key, then tap Test connection.

## Optional: run the relay on a server instead of a laptop

`relay/server/setup.sh` sets up the relay on a fresh Ubuntu server (for example a small DigitalOcean droplet) so it runs all the time and starts on every reboot. Run it as root, then sign in to Tailscale (`tailscale up --hostname=ask-relay`) and Claude (`sudo -iu relay claude`), save your key with `ask-relay-set-key`, and turn on Funnel with `tailscale funnel --bg 8787`. The script stores no keys or addresses; you enter those yourself on the server.
