# Ask: a Claude client for the Light Phone III

"Ask" is a small LightOS Tool for sending questions to Claude, Anthropic's AI assistant, from a Light Phone III. It works through a relay running on your own laptop or server and uses your own Claude account. It's an independent personal project, not made or endorsed by Anthropic or Light.

It's built on Light's SDK (https://github.com/lightphone/light-sdk), which is MIT licensed. The SDK's original README is in `README-light-sdk.md`.

- `tool/` is the "Ask" Tool. You type a question and the answer shows on the phone.
- `relay/claude_relay.py` runs on your laptop or your own server. It passes questions to Claude Code, which is signed in with your own Claude plan. The phone reaches it over a private HTTPS address from Tailscale Funnel, protected by a secret key.

## Privacy

- **What leaves the phone:** only the questions you type, plus a conversation ID. They go to the relay on your own laptop or server, which sends them to Anthropic through Claude Code under your Claude account. See Anthropic's privacy policy: https://www.anthropic.com/legal/privacy
- **What stays on the phone:** the relay address, your secret key, and your last 20 exchanges, all in the Tool's private storage.
- **What isn't collected:** there are no analytics, tracking, ads or third-party servers. The developer of this Tool never sees your questions.
- **No keys in this repo:** no keys or addresses are stored here. You enter them in the Tool's settings.
- **Limits on Claude:** on the relay, Claude can use web search only. It can't run commands or read your files. If you turn on ESPN fantasy scores (below), Claude also gets one read-only tool that reads your league's scoreboard; your ESPN login stays in a file on the relay computer that Claude can't read, and is only sent to ESPN.

## Laptop relay

1. Install Claude Code and sign in to your Claude account: run `claude` once.
2. Run `python3 relay/claude_relay.py`. Run it with `--show-key` to print your secret key.
3. Run `tailscale funnel --bg 8787` and note the `https://….ts.net` address it gives you.

### Optional: ESPN fantasy football scores

Keep `espn_scores.py` in the same folder as `claude_relay.py`, then run `python3 relay/espn_scores.py --setup` once. It asks for your league ID, and for a private league your `espn_s2` and `SWID` cookies, and saves them to `~/.claude-relay/espn.json` on the relay computer. If you set it up before on another computer, the values are in that computer's `espn.json` (on Windows, open it with `notepad %USERPROFILE%\.claude-relay\espn.json`). ESPN cookies expire now and then; run `--setup` again when fantasy questions stop working. Run `--test` to see what Claude will see, or `--remove` to turn it off. Ask things like "How's my fantasy matchup?"

## Phone

Install the Tool. In Ask's settings, enter the relay address and secret key, then tap Test connection.

## Optional: run the relay on a server instead of a laptop

`relay/server/setup.sh` sets up the relay on a fresh Ubuntu server (for example a small DigitalOcean droplet) so it runs all the time and starts on every reboot. Run it as root, then sign in to Tailscale (`tailscale up --hostname=ask-relay`) and Claude (`sudo -iu relay claude`), save your key with `ask-relay-set-key`, and turn on Funnel with `tailscale funnel --bg 8787`. The script stores no keys or addresses; you enter those yourself on the server.

Tips from a real setup on a DigitalOcean droplet:

- On a new droplet created without an SSH key, the web console first asks for the root password DigitalOcean emailed you, then makes you set a new one.
- To keep your current phone settings, reuse the key from your old relay: run `python claude_relay.py --show-key` there and paste it into `ask-relay-set-key` on the server. Then only the address changes in Ask.
- In Ask's settings, enter only the base `https://….ts.net` address, with nothing after it.
- Don't run two relays behind the same Funnel address at once. A new server gets its own Tailscale name, so it's safe to keep the old relay running until the new one passes Test connection.
- Check the relay with `systemctl status ask-relay` (press q or Ctrl+C to leave) and its log with `journalctl -u ask-relay -n 30`.
- To update the relay later: `sudo -u relay git -C /home/relay/light-claude-tool pull`, then `systemctl restart ask-relay`.

## Optional: swim team notes

Ask can't open web pages, but you can give it ONE page of swim team notes to read (for example a Google Doc with your team's schedule and best times). The relay adds a read-only tool, `get_swim_notes`, that reads only that page. The link is saved only on the relay computer, not in this code:

    sudo -u relay python3 /home/relay/light-claude-tool/relay/claude_relay.py --swim-link https://…

Use `--swim-link off` to remove it, and `python3 swim_notes.py --test` (or `--test Name`) to check it. For a Google Doc, paste its normal link and share the Doc as "Anyone with the link" (Viewer); the relay reads its plain-text version. claude.ai artifact pages don't work (they need a browser). To let Ask find best times, put a line "Best times by swimmer" after the team info, then start each swimmer's part with a line "Swimmer: Name".

## Optional: family calendar (read-only)

Ask can answer questions like "what's on Saturday?" from ONE Google Calendar. The relay adds a read-only tool, `get_family_calendar`, that reads only that calendar through its private iCal address. It can't add, move or delete events, and it can't see your other calendars.

In Google Calendar on a computer: Settings (gear) > Settings > pick the calendar under "Settings for my calendars" > Integrate calendar > copy "Secret address in iCal format". That address works like a password, so it's saved only on the relay computer, never in this code or the relay's log:

    sudo -u relay python3 /home/relay/light-claude-tool/relay/claude_relay.py --calendar-link

It asks you to paste the address and doesn't show it on screen or keep it in your command history.

Check it with `sudo -u relay python3 /home/relay/light-claude-tool/relay/family_calendar.py --test` (or `--test saturday`, `--test "next week"`, `--test --search dentist`). Use `--calendar-link off` to remove it. If the address ever leaks, click Reset next to it in Google Calendar and save the new one. Times are shown in the calendar's own time zone.

## Optional: shared shopping list

Ask can read and change ONE shopping list kept in a Google Sheet you own, so the same list also works from Google Sheets and from Claude on claude.ai (through its Google Sheets connector). The relay adds four tools: `get_shopping_list`, `add_to_shopping_list`, `check_off_shopping_list` and `remove_from_shopping_list`. This is the only thing Ask can change.

The relay never gets a Google sign-in. Instead, a small Google Apps Script inside that one Sheet ([relay/shopping_list.gs](relay/shopping_list.gs)) answers the relay, and it can only touch that Sheet's "List" tab (column A "Item", column B "Got it" checkboxes). Every request must carry a secret key.

1. In the Sheet: Extensions > Apps Script. Replace the code with `shopping_list.gs`, save, choose `setUpAskKey` and click Run. Allow access when Google asks. The key appears in the Execution log.
2. Deploy > New deployment > type Web app. Execute as: Me. Who has access: Anyone. Deploy and copy the Web app URL (it ends in `/exec`).
3. On the relay computer, save both (they don't show on screen or in your command history), then restart:

       sudo -u relay python3 /home/relay/light-claude-tool/relay/claude_relay.py --shopping-link
       systemctl restart ask-relay

Check it with `sudo -u relay python3 /home/relay/light-claude-tool/relay/shopping_list.py --test` (read-only). Use `--shopping-link off` to remove it. If the key ever leaks, run `newAskKey` in Apps Script, then `setUpAskKey` to see the new key, and save it again with `--shopping-link`. If you change the script's code later, use Deploy > Manage deployments > edit (pencil) > Version: New version, so the web address stays the same.

## Optional: draft replies to texts

Light doesn't let added Tools read your messages, but you can forward a text to your own Gmail from the phone. With this on, Ask can read those forwarded texts and draft a reply: forward the text, then ask "Draft a reply to Mom, tell her 6 works." Ask answers with only the words to send. It can't send texts or emails; you do that.

The relay adds one read-only tool, `get_forwarded_texts`. It never gets a Google sign-in. A small Google Apps Script in your account ([relay/forwarded_texts.gs](relay/forwarded_texts.gs)) looks only for emails from `no-reply@thelightphone.com` titled "Light - Message from …" from the last 7 days. Texts from 3-6 digit numbers (banks, alerts), texts that look like login codes, and pictures are left out.

Good to know: Google has no permission for "only these emails", so it will say the script can read all your mail. The script's own code is what limits it to forwarded texts; the permission is read-only. The texts Ask reads go to Anthropic like your questions do, and Claude Code keeps its conversation history on the relay computer.

1. At https://script.google.com choose New project. Replace the code with `forwarded_texts.gs`. In Project Settings (gear), tick "Show appsscript.json manifest file in editor", then replace that file's contents with [relay/forwarded_texts.appsscript.json](relay/forwarded_texts.appsscript.json). Save both.
2. Choose `setUpAskKey` and click Run. Allow access when Google asks. The key appears in the Execution log.
3. Deploy > New deployment > type Web app. Execute as: Me. Who has access: Anyone. Copy the Web app URL (it ends in `/exec`).
4. On the relay computer, save both (they don't show on screen):

       sudo -u relay python3 /home/relay/light-claude-tool/relay/claude_relay.py --texts-link

Check it with `sudo -u relay python3 /home/relay/light-claude-tool/relay/forwarded_texts.py --test`, which lists senders and times but not the messages. Use `--texts-link off` to remove it. If the key ever leaks, run `newAskKey`, then `setUpAskKey`, and save the new key.
