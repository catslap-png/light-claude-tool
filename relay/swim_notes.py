#!/usr/bin/env python3
"""
Optional swim team notes for the Ask relay.

A tiny read-only MCP server with one tool, get_swim_notes. It reads ONE page:
the swim link saved on the relay computer with
`python3 claude_relay.py --swim-link URL`. Claude can't open any other page
through it. The link lives only in ~/.claude-relay/swim_link, never in this
code, because the page may name swimmers.

For a Google Doc, save its normal link; the Doc must be shared as
"Anyone with the link" (Viewer). The relay reads its plain-text version.

Doc layout this tool understands (anything else is returned as plain text):
team info first, then a line "Best times by swimmer", then one block per
swimmer, each starting with a line "Swimmer: <name>".

Uses only the Python standard library.
"""

from __future__ import annotations

import json
import re
import sys
import time
import urllib.request
from pathlib import Path

LINK_FILE = Path.home() / ".claude-relay" / "swim_link"
TOOL_NAME = "get_swim_notes"
MAX_BYTES = 2 * 1024 * 1024
CACHE_SECONDS = 600
BEST_MARK = "best times by swimmer"
SWIMMER_PREFIX = "swimmer:"

TOOL = {
    "name": TOOL_NAME,
    "description": (
        "Read the user's swim team notes: meets, schedule, practice times, "
        "volunteering, team contacts and links. Give a swimmer's first name "
        "to get that swimmer's best times and progress instead."
    ),
    "inputSchema": {
        "type": "object",
        "properties": {
            "swimmer": {
                "type": "string",
                "description": "Optional. A swimmer's first name (and last "
                               "initial if the notes use one).",
            }
        },
    },
}

_cache = {"at": 0.0, "text": ""}


class SwimError(Exception):
    pass


def saved_link() -> str:
    try:
        link = LINK_FILE.read_text().strip()
    except OSError:
        return ""
    return link if link.startswith("https://") else ""


def is_configured() -> bool:
    return bool(saved_link())


def fetch_url(link: str) -> str:
    """A Google Doc's normal link loads its text with JavaScript; its
    plain-text export link gives the text directly."""
    m = re.match(r"https://docs\.google\.com/document/d/([\w-]+)", link)
    if m:
        return f"https://docs.google.com/document/d/{m.group(1)}/export?format=txt"
    return link


def load_text() -> str:
    if _cache["text"] and time.time() - _cache["at"] < CACHE_SECONDS:
        return _cache["text"]
    link = saved_link()
    if not link:
        raise SwimError("No swim page is saved on the relay.")
    req = urllib.request.Request(fetch_url(link),
                                 headers={"User-Agent": "ask-relay-swim/1.0"})
    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            if resp.geturl().startswith("https://accounts.google.com"):
                raise SwimError("The swim page isn't shared. Share the Doc as "
                                "'Anyone with the link'.")
            raw = resp.read(MAX_BYTES + 1)
    except SwimError:
        raise
    except Exception:
        raise SwimError("Couldn't load the swim page right now.")
    text = raw[:MAX_BYTES].decode("utf-8", "replace").lstrip("﻿")
    if "<html" in text[:500].lower():
        raise SwimError("The swim page came back as a web page, not text. "
                        "If it's a Google Doc, share it as 'Anyone with the link'.")
    _cache.update(at=time.time(), text=text)
    return text


def split_notes(text: str) -> "tuple[str, dict]":
    lines = text.splitlines()
    team, blocks, current = [], {}, None
    in_best = False
    for line in lines:
        # Ignore list bullets and heading marks a text export may add.
        low = re.sub(r"^[\s*#•\\-]+", "", line).strip().lower()
        if low.startswith(BEST_MARK):
            in_best = True
            continue
        if in_best and low.startswith(SWIMMER_PREFIX):
            current = line[line.lower().index(SWIMMER_PREFIX) + len(SWIMMER_PREFIX):].strip()
            blocks[current] = []
            continue
        if in_best and current:
            blocks[current].append(line)
        elif not in_best:
            team.append(line)
    return "\n".join(team).strip(), {k: "\n".join(v).strip() for k, v in blocks.items()}


def header(team: str) -> str:
    for line in team.splitlines():
        if "last updated" in line.lower():
            return line.strip()
    return ""


def get_notes(swimmer: str = "") -> str:
    team, blocks = split_notes(load_text())
    swimmer = swimmer.strip()
    if not swimmer:
        if blocks:
            team += ("\n\nBest times are available for these swimmers "
                     "(ask by name): " + ", ".join(blocks))
        return team
    q = swimmer.lower().rstrip(".")
    hits = [k for k in blocks if k.lower().rstrip(".") == q] or \
           [k for k in blocks if k.lower().startswith(q.split()[0])]
    top = header(team)
    if not hits:
        names = ", ".join(blocks) or "none"
        return f"{top}\nNo swimmer named {swimmer!r} in the notes. Names: {names}"
    return top + "\n\n" + "\n\n".join(f"Swimmer: {k}\n{blocks[k]}" for k in hits)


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
                "serverInfo": {"name": "swim-notes", "version": "1.0"},
            }})
        elif method == "ping":
            send({"jsonrpc": "2.0", "id": mid, "result": {}})
        elif method == "tools/list":
            send({"jsonrpc": "2.0", "id": mid, "result": {"tools": [TOOL]}})
        elif method == "tools/call":
            if params.get("name") != TOOL_NAME:
                send({"jsonrpc": "2.0", "id": mid,
                      "error": {"code": -32602, "message": "Unknown tool"}})
                continue
            args = params.get("arguments") or {}
            swimmer = args.get("swimmer")
            swimmer = swimmer[:60] if isinstance(swimmer, str) else ""
            try:
                text, err = get_notes(swimmer), False
            except SwimError as e:
                text, err = str(e), True
            except Exception:
                text, err = "Couldn't read the swim notes.", True
            send({"jsonrpc": "2.0", "id": mid, "result": {
                "content": [{"type": "text", "text": text}], "isError": err,
            }})
        else:
            send({"jsonrpc": "2.0", "id": mid,
                  "error": {"code": -32601, "message": "Method not found"}})


def main() -> None:
    if "--test" in sys.argv:
        name = sys.argv[sys.argv.index("--test") + 1] if len(sys.argv) > sys.argv.index("--test") + 1 else ""
        try:
            print(get_notes(name)[:3000])
        except SwimError as e:
            sys.exit(str(e))
        return
    serve()


if __name__ == "__main__":
    main()
