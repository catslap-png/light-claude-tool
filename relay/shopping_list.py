#!/usr/bin/env python3
"""
Optional shared shopping list for the Ask relay.

A tiny MCP server with four tools: get_shopping_list, add_to_shopping_list,
check_off_shopping_list and remove_from_shopping_list. The list lives in ONE
Google Sheet that you own, so you (and Claude on claude.ai, through its
Google Sheets connector) can see and edit the same list.

The relay never gets a Google login. Instead, a small Google Apps Script
inside that one Sheet (shopping_list.gs) answers the relay, and it can only
touch that Sheet's "List" tab. Every request carries a secret key.

The script's web app address and its key are saved only on the relay
computer, in ~/.claude-relay/shopping_link, with
`python3 claude_relay.py --shopping-link` (it asks for both, hidden).
They are never in this code or the relay's log.

Uses only the Python standard library.
"""

from __future__ import annotations

import json
import re
import sys
import urllib.parse
import urllib.request
from pathlib import Path

LINK_FILE = Path.home() / ".claude-relay" / "shopping_link"
URL_RE = re.compile(r"^https://script\.google\.com/macros/(a/[\w.-]+/)?s/[\w-]+/exec$")
KEY_RE = re.compile(r"^[A-Za-z0-9_-]{20,200}$")
MAX_BYTES = 512 * 1024
TIMEOUT = 30

TOOL_GET = "get_shopping_list"
TOOL_ADD = "add_to_shopping_list"
TOOL_CHECK = "check_off_shopping_list"
TOOL_REMOVE = "remove_from_shopping_list"
TOOL_NAMES = [TOOL_GET, TOOL_ADD, TOOL_CHECK, TOOL_REMOVE]

ITEMS_SCHEMA = {
    "type": "array",
    "items": {"type": "string"},
    "description": "Item names, one per entry, as the user said them "
                   "(e.g. [\"milk\", \"2 dozen eggs\"]).",
}

TOOLS = [
    {
        "name": TOOL_GET,
        "description": "Read the user's shared shopping list. Shows each item "
                       "and whether it's ticked off (got it).",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": TOOL_ADD,
        "description": "Add items to the user's shopping list. Items already "
                       "on the list aren't added twice; a ticked item that's "
                       "added again goes back on the list.",
        "inputSchema": {"type": "object", "properties": {"items": ITEMS_SCHEMA},
                        "required": ["items"]},
    },
    {
        "name": TOOL_CHECK,
        "description": "Tick items off the shopping list (got them), or untick "
                       "them with undo=true. Ticked items stay on the list "
                       "until removed.",
        "inputSchema": {"type": "object", "properties": {
            "items": ITEMS_SCHEMA,
            "undo": {"type": "boolean",
                     "description": "true to untick instead of tick."},
        }, "required": ["items"]},
    },
    {
        "name": TOOL_REMOVE,
        "description": "Remove items from the shopping list completely. Use "
                       "ticked_only=true (and no items) to clear every "
                       "ticked-off item.",
        "inputSchema": {"type": "object", "properties": {
            "items": ITEMS_SCHEMA,
            "ticked_only": {"type": "boolean",
                            "description": "true to remove all ticked items."},
        }},
    },
]


class ListError(Exception):
    pass


def link_problem(url: str, key: str) -> str:
    """Why a web app address or key can't be right ('' if they look fine).
    Never repeats the address or key itself."""
    if not url:
        return "No web app address was pasted."
    if "/dev" in url and url.rstrip("/").endswith("/dev"):
        return ("That's the test (/dev) address. Use the Web app URL from "
                "Deploy > Manage deployments; it ends in /exec.")
    if not URL_RE.match(url):
        return ("That doesn't look like an Apps Script web app address. It "
                "should start with https://script.google.com/macros/s/ and "
                "end with /exec.")
    if not key:
        return "No key was pasted."
    if not KEY_RE.match(key):
        return ("That doesn't look like the Ask key. Copy only the long code "
                "after 'Ask key (paste it on the relay server only):'.")
    return ""


def saved_link() -> "tuple[str, str]":
    try:
        lines = LINK_FILE.read_text().split()
    except OSError:
        return "", ""
    if len(lines) != 2 or link_problem(lines[0], lines[1]):
        return "", ""
    return lines[0], lines[1]


def is_configured() -> bool:
    return bool(saved_link()[0])


def call(action: str, **fields) -> dict:
    url, key = saved_link()
    if not url:
        raise ListError("No shopping list is set up on the relay.")
    body = urllib.parse.urlencode({
        "key": key,
        "request": json.dumps(dict(fields, action=action)),
    }).encode()
    req = urllib.request.Request(url, data=body, headers={
        "Content-Type": "application/x-www-form-urlencoded",
        "User-Agent": "ask-relay-shopping/1.0",
    })
    # Apps Script answers with a redirect to a one-time address; urllib
    # follows it as a GET, which is what Google expects.
    try:
        with urllib.request.urlopen(req, timeout=TIMEOUT) as resp:
            final = resp.geturl()
            raw = resp.read(MAX_BYTES + 1)
    except Exception:
        raise ListError("Couldn't reach the shopping list right now.")
    if final.startswith("https://accounts.google.com"):
        raise ListError("The list script asked for a Google sign-in. In Apps "
                        "Script, deploy it with 'Who has access: Anyone'.")
    try:
        data = json.loads(raw[:MAX_BYTES].decode("utf-8", "replace"))
    except json.JSONDecodeError:
        raise ListError("The shopping list script didn't answer properly. "
                        "Check that it's deployed as a web app.")
    if not isinstance(data, dict):
        raise ListError("The shopping list script didn't answer properly.")
    if data.get("error"):
        raise ListError("Shopping list: " + str(data["error"])[:200])
    return data


def format_list(items: list) -> str:
    need = [i.get("item", "") for i in items if not i.get("got_it")]
    got = [i.get("item", "") for i in items if i.get("got_it")]
    if not need and not got:
        return "The shopping list is empty."
    lines = [f"Still to get ({len(need)}): " + (", ".join(need) or "nothing")]
    if got:
        lines.append(f"Ticked off ({len(got)}): " + ", ".join(got))
    return "\n".join(lines)


def format_result(verb: str, data: dict) -> str:
    out = []
    if data.get("changed"):
        out.append(f"{verb}: " + ", ".join(map(str, data["changed"])))
    if data.get("not_found"):
        out.append("Not on the list: " + ", ".join(map(str, data["not_found"])))
    if data.get("unsure"):
        out.append("More than one match, ask which: " +
                   "; ".join(map(str, data["unsure"])))
    if not out:
        out.append("Nothing changed.")
    out.append(format_list(data.get("items") or []))
    return "\n".join(out)


def clean_items(value) -> "list[str]":
    if isinstance(value, str):
        value = [value]
    if not isinstance(value, list):
        return []
    items = []
    for v in value[:50]:
        if isinstance(v, str) and v.strip():
            items.append(" ".join(v.split())[:100])
    return items


def run_tool(name: str, args: dict) -> str:
    items = clean_items(args.get("items"))
    if name == TOOL_GET:
        return format_list(call("list").get("items") or [])
    if name == TOOL_ADD:
        if not items:
            raise ListError("No items to add.")
        return format_result("Added", call("add", items=items))
    if name == TOOL_CHECK:
        if not items:
            raise ListError("No items to tick off.")
        undo = args.get("undo") is True
        return format_result("Unticked" if undo else "Ticked off",
                             call("uncheck" if undo else "check", items=items))
    if name == TOOL_REMOVE:
        if args.get("ticked_only") is True:
            return format_result("Removed", call("remove", ticked_only=True))
        if not items:
            raise ListError("No items to remove.")
        return format_result("Removed", call("remove", items=items))
    raise ListError("Unknown tool.")


def serve() -> None:
    """Minimal MCP server over stdio (one JSON-RPC message per line)."""
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")

    def send(msg: dict) -> None:
        sys.stdout.write(json.dumps(msg) + "\n")
        sys.stdout.flush()

    for raw in sys.stdin:
        raw = raw.strip()
        if not raw:
            continue
        try:
            msg = json.loads(raw)
        except json.JSONDecodeError:
            continue
        if not isinstance(msg, dict) or "id" not in msg:
            continue
        mid, method = msg["id"], msg.get("method")
        params = msg.get("params") or {}
        if method == "initialize":
            send({"jsonrpc": "2.0", "id": mid, "result": {
                "protocolVersion": params.get("protocolVersion", "2025-06-18"),
                "capabilities": {"tools": {}},
                "serverInfo": {"name": "shopping-list", "version": "1.0"},
            }})
        elif method == "ping":
            send({"jsonrpc": "2.0", "id": mid, "result": {}})
        elif method == "tools/list":
            send({"jsonrpc": "2.0", "id": mid, "result": {"tools": TOOLS}})
        elif method == "tools/call":
            name = params.get("name")
            if name not in TOOL_NAMES:
                send({"jsonrpc": "2.0", "id": mid,
                      "error": {"code": -32602, "message": "Unknown tool"}})
                continue
            args = params.get("arguments")
            args = args if isinstance(args, dict) else {}
            try:
                text, err = run_tool(name, args), False
            except ListError as e:
                text, err = str(e), True
            except Exception:
                text, err = "Couldn't use the shopping list.", True
            send({"jsonrpc": "2.0", "id": mid, "result": {
                "content": [{"type": "text", "text": text}], "isError": err,
            }})
        else:
            send({"jsonrpc": "2.0", "id": mid,
                  "error": {"code": -32601, "message": "Method not found"}})


def main() -> None:
    if "--test" in sys.argv:
        # Read-only check: shows the list without changing it.
        try:
            print(run_tool(TOOL_GET, {}))
        except ListError as e:
            sys.exit(str(e))
        return
    serve()


if __name__ == "__main__":
    main()
