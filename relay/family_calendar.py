#!/usr/bin/env python3
"""
Optional family calendar for the Ask relay. READ-ONLY.

A tiny MCP server with one tool, get_family_calendar. It reads ONE calendar:
the private iCal address saved on the relay computer with
`python3 claude_relay.py --calendar-link URL`. It can't add, change or delete
events, and it can't open any other page or calendar.

The address works like a password, so it lives only in
~/.claude-relay/calendar_link, never in this code or in the relay's log.
In Google Calendar it's "Secret address in iCal format" in the calendar's
settings; resetting it there makes the old one stop working.

Handles the parts of iCalendar that Google Calendar uses: all-day and timed
events, time zones, repeating events (daily, weekly, monthly, yearly, with
the usual options), skipped dates and moved or cancelled single dates.

Uses only the Python standard library.
"""

from __future__ import annotations

import json
import re
import sys
import time
import urllib.error
import urllib.request
from datetime import date, datetime, timedelta, timezone
from pathlib import Path
from zoneinfo import ZoneInfo

LINK_FILE = Path.home() / ".claude-relay" / "calendar_link"
TOOL_NAME = "get_family_calendar"
MAX_BYTES = 10 * 1024 * 1024
CACHE_SECONDS = 600
DEFAULT_TZ = "America/New_York"  # only if the calendar doesn't name its own
MAX_DAYS = 62
SEARCH_DAYS = 366
MAX_LINES = 120
DESC_CHARS = 160

WEEKDAYS = ["MO", "TU", "WE", "TH", "FR", "SA", "SU"]
DAY_NAMES = ["monday", "tuesday", "wednesday", "thursday", "friday",
             "saturday", "sunday"]

TOOL = {
    "name": TOOL_NAME,
    "description": (
        "Read the user's family calendar (read-only). Lists events for a day or "
        "a range of days, or finds events whose title, place or notes contain "
        "some words. Times are in the family's time zone. Prefer words like "
        "'today', 'tomorrow', 'saturday', 'this weekend' or 'next week' for "
        "start; they are worked out in the family's time zone."
    ),
    "inputSchema": {
        "type": "object",
        "properties": {
            "start": {
                "type": "string",
                "description": "Optional. 'today' (default), 'tomorrow', a "
                               "weekday name, 'this weekend', 'next week', "
                               "'this month', or a date YYYY-MM-DD.",
            },
            "days": {
                "type": "integer",
                "description": f"Optional. How many days to list, 1 to {MAX_DAYS}. "
                               "Default 1, or the natural length of 'this "
                               "weekend', 'next week' or 'this month'. With "
                               f"search, default {SEARCH_DAYS}.",
            },
            "search": {
                "type": "string",
                "description": "Optional. Words to look for in event titles, "
                               "places and notes, e.g. 'dentist'.",
            },
        },
    },
}

_cache = {"at": 0.0, "text": ""}


class CalendarError(Exception):
    pass


# ---------------------------------------------------------------- saved link

def clean_link(link: str) -> str:
    # Drop paste markers some consoles add, and any spaces or line breaks.
    link = re.sub(r"\x1b\[20[01]~", "", link)
    link = re.sub(r"\s+", "", link).strip("'\"")
    if link.lower().startswith("webcal://"):
        link = "https://" + link[len("webcal://"):]
    return link


def link_problem(link: str) -> str:
    """Say what's wrong with an address, without repeating it."""
    if not link:
        return "Nothing was pasted."
    if not link.startswith("https://"):
        return f"It starts with {link[:12]!r} instead of https://"
    if "calendar.google.com" not in link:
        return ""  # not Google: can't check its shape
    if "/ical/" not in link:
        return ("That's a Google Calendar address, but not the iCal one. Copy "
                "'Secret address in iCal format' (it ends in basic.ics).")
    if not link.endswith(".ics"):
        return (f"It doesn't end in basic.ics, so part of it may be missing "
                f"({len(link)} characters were pasted).")
    if "/public/" in link:
        return ("That's the PUBLIC address, which only works if the calendar is "
                "public. Copy 'Secret address in iCal format' instead.")
    return ""


def saved_link() -> str:
    try:
        link = clean_link(LINK_FILE.read_text())
    except OSError:
        return ""
    return link if link.startswith("https://") else ""


def is_configured() -> bool:
    return bool(saved_link())


def load_text() -> str:
    if _cache["text"] and time.time() - _cache["at"] < CACHE_SECONDS:
        return _cache["text"]
    link = saved_link()
    if not link:
        raise CalendarError("No family calendar is saved on the relay.")
    req = urllib.request.Request(link, headers={"User-Agent": "ask-relay-calendar/1.0"})
    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            raw = resp.read(MAX_BYTES + 1)
    except urllib.error.HTTPError as e:
        if e.code in (401, 403, 404):
            hint = link_problem(link) or (
                "Check that you copied 'Secret address in iCal format', that "
                "it wasn't reset, and that you own the calendar.")
            raise CalendarError(f"Google said no (error {e.code}). {hint}")
        raise CalendarError(f"Google gave error {e.code}. Try again in a few minutes.")
    except urllib.error.URLError as e:
        raise CalendarError("Couldn't reach Google from the relay "
                            f"({type(e.reason).__name__}: {str(e.reason)[:80]}).")
    except Exception as e:
        raise CalendarError(f"Couldn't load the family calendar ({type(e).__name__}).")
    if len(raw) > MAX_BYTES:
        raise CalendarError("The family calendar is too large to read.")
    text = raw.decode("utf-8", "replace").lstrip("﻿")
    if "BEGIN:VCALENDAR" not in text[:2000]:
        what = "a web page" if "<html" in text[:2000].lower() else "something else"
        if "accounts.google.com" in text[:5000] or "ServiceLogin" in text[:5000]:
            what = "a Google sign-in page"
        hint = link_problem(link) or "Use 'Secret address in iCal format'."
        raise CalendarError(f"The saved address returned {what}, not a calendar. {hint}")
    _cache.update(at=time.time(), text=text)
    return text


# ------------------------------------------------------------------- parsing

def unfold(text: str) -> "list[str]":
    lines: list[str] = []
    for line in text.replace("\r\n", "\n").replace("\r", "\n").split("\n"):
        if line[:1] in (" ", "\t") and lines:
            lines[-1] += line[1:]
        elif line:
            lines.append(line)
    return lines


def split_prop(line: str) -> "tuple[str, dict, str]":
    # NAME;PARAM=VALUE;PARAM="VAL:UE":value
    in_quotes, colon = False, -1
    for i, ch in enumerate(line):
        if ch == '"':
            in_quotes = not in_quotes
        elif ch == ":" and not in_quotes:
            colon = i
            break
    if colon < 0:
        return line.upper(), {}, ""
    head, value = line[:colon], line[colon + 1:]
    parts = head.split(";")
    params = {}
    for p in parts[1:]:
        if "=" in p:
            k, v = p.split("=", 1)
            params[k.upper()] = v.strip('"')
    return parts[0].upper(), params, value


def unescape(value: str) -> str:
    out, i = [], 0
    while i < len(value):
        ch = value[i]
        if ch == "\\" and i + 1 < len(value):
            nxt = value[i + 1]
            out.append("\n" if nxt in "nN" else nxt)
            i += 2
        else:
            out.append(ch)
            i += 1
    return "".join(out)


def get_zone(name: "str | None", fallback: ZoneInfo) -> ZoneInfo:
    if not name:
        return fallback
    try:
        return ZoneInfo(name)
    except Exception:
        return fallback


def parse_when(value: str, params: dict, display: ZoneInfo):
    """Return a date (all-day) or an aware datetime."""
    value = value.strip()
    if params.get("VALUE", "").upper() == "DATE" or re.fullmatch(r"\d{8}", value):
        return datetime.strptime(value[:8], "%Y%m%d").date()
    utc = value.endswith("Z")
    dt = datetime.strptime(value.rstrip("Z")[:15], "%Y%m%dT%H%M%S")
    if utc:
        return dt.replace(tzinfo=timezone.utc)
    return dt.replace(tzinfo=get_zone(params.get("TZID"), display))


def parse_duration(value: str) -> timedelta:
    m = re.fullmatch(r"([+-])?P(?:(\d+)W)?(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?)?",
                     value.strip())
    if not m:
        return timedelta(0)
    sign, w, d, h, mi, s = m.groups()
    td = timedelta(weeks=int(w or 0), days=int(d or 0), hours=int(h or 0),
                   minutes=int(mi or 0), seconds=int(s or 0))
    return -td if sign == "-" else td


def key_of(when) -> str:
    """Comparable key for matching skipped dates and moved instances."""
    if isinstance(when, datetime):
        return when.astimezone(timezone.utc).strftime("%Y%m%dT%H%M%S")
    return when.strftime("%Y%m%d")


def parse_calendar(text: str):
    lines = unfold(text)
    cal_tz = None
    for line in lines[:200]:
        name, _, value = split_prop(line)
        if name == "X-WR-TIMEZONE":
            cal_tz = value.strip()
            break
        if name == "BEGIN" and value.upper() == "VEVENT":
            break
    display = get_zone(cal_tz, ZoneInfo(DEFAULT_TZ))

    events, current, depth = [], None, 0
    for line in lines:
        name, params, value = split_prop(line)
        if name == "BEGIN":
            if value.upper() == "VEVENT":
                current, depth = {"exdates": set(), "rdates": []}, 0
            elif current is not None:
                depth += 1  # e.g. VALARM inside an event
            continue
        if name == "END":
            if value.upper() == "VEVENT" and current is not None:
                if "start" in current:
                    events.append(current)
                current = None
            elif current is not None:
                depth -= 1
            continue
        if current is None or depth > 0:
            continue
        try:
            if name == "DTSTART":
                current["start"] = parse_when(value, params, display)
            elif name == "DTEND":
                current["end"] = parse_when(value, params, display)
            elif name == "DURATION":
                current["duration"] = parse_duration(value)
            elif name == "SUMMARY":
                current["title"] = unescape(value).strip()
            elif name == "LOCATION":
                current["location"] = unescape(value).strip()
            elif name == "DESCRIPTION":
                current["notes"] = unescape(value).strip()
            elif name == "STATUS":
                current["status"] = value.strip().upper()
            elif name == "UID":
                current["uid"] = value.strip()
            elif name == "RRULE":
                current["rrule"] = value.strip()
            elif name == "RECURRENCE-ID":
                current["recurrence_id"] = parse_when(value, params, display)
            elif name == "EXDATE":
                for v in value.split(","):
                    if v.strip():
                        current["exdates"].add(key_of(parse_when(v, params, display)))
            elif name == "RDATE" and params.get("VALUE", "").upper() != "PERIOD":
                for v in value.split(","):
                    if v.strip():
                        current["rdates"].append(parse_when(v, params, display))
        except (ValueError, IndexError):
            continue
    return events, display


# ------------------------------------------------------------- repeat rules

def parse_rrule(rule: str, display: ZoneInfo) -> dict:
    parts = {}
    for item in rule.split(";"):
        if "=" in item:
            k, v = item.split("=", 1)
            parts[k.upper()] = v.upper()
    r = {
        "freq": parts.get("FREQ", ""),
        "interval": max(1, int(parts.get("INTERVAL", "1") or 1)),
        "count": int(parts["COUNT"]) if parts.get("COUNT", "").isdigit() else None,
        "until": None,
        "byday": [],
        "bymonthday": [int(x) for x in parts.get("BYMONTHDAY", "").split(",") if x.strip("-").isdigit()],
        "bymonth": [int(x) for x in parts.get("BYMONTH", "").split(",") if x.isdigit()],
        "bysetpos": [int(x) for x in parts.get("BYSETPOS", "").split(",") if x.strip("-").isdigit()],
        "wkst": WEEKDAYS.index(parts["WKST"]) if parts.get("WKST") in WEEKDAYS else 0,
    }
    for item in parts.get("BYDAY", "").split(","):
        m = re.fullmatch(r"([+-]?\d{1,2})?(MO|TU|WE|TH|FR|SA|SU)", item.strip())
        if m:
            r["byday"].append((int(m.group(1) or 0), WEEKDAYS.index(m.group(2))))
    if parts.get("UNTIL"):
        try:
            r["until"] = parse_when(parts["UNTIL"], {}, display)
        except ValueError:
            pass
    return r


def month_days(year: int, month: int) -> "list[date]":
    first = date(year, month, 1)
    nxt = date(year + (month == 12), month % 12 + 1, 1)
    return [first + timedelta(days=i) for i in range((nxt - first).days)]


def nth_weekdays(days: "list[date]", byday) -> "list[date]":
    out = []
    for n, wd in byday:
        matches = [d for d in days if d.weekday() == wd]
        if n == 0:
            out += matches
        elif 0 < n <= len(matches):
            out.append(matches[n - 1])
        elif n < 0 and -n <= len(matches):
            out.append(matches[n])
    return out


def by_monthday(days: "list[date]", wanted) -> "list[date]":
    out = []
    for n in wanted:
        if 0 < n <= len(days):
            out.append(days[n - 1])
        elif n < 0 and -n <= len(days):
            out.append(days[n])
    return out


def candidates(r: dict, base: date, i: int) -> "list[date]":
    freq, step = r["freq"], r["interval"] * i
    if freq == "DAILY":
        days = [base + timedelta(days=step)]
    elif freq == "WEEKLY":
        week = base - timedelta(days=(base.weekday() - r["wkst"]) % 7) + timedelta(weeks=step)
        wanted = [wd for _, wd in r["byday"]] or [base.weekday()]
        days = [week + timedelta(days=k) for k in range(7)
                if (week + timedelta(days=k)).weekday() in wanted]
    elif freq == "MONTHLY":
        m = base.month - 1 + step
        all_days = month_days(base.year + m // 12, m % 12 + 1)
        if r["byday"] and r["bymonthday"]:
            days = [d for d in by_monthday(all_days, r["bymonthday"])
                    if d.weekday() in [wd for _, wd in r["byday"]]]
        elif r["byday"]:
            days = nth_weekdays(all_days, r["byday"])
        elif r["bymonthday"]:
            days = by_monthday(all_days, r["bymonthday"])
        else:
            days = [d for d in all_days if d.day == base.day]
    elif freq == "YEARLY":
        year = base.year + step
        days = []
        for month in (r["bymonth"] or [base.month]):
            all_days = month_days(year, month)
            if r["byday"]:
                days += nth_weekdays(all_days, r["byday"])
            elif r["bymonthday"]:
                days += by_monthday(all_days, r["bymonthday"])
            else:
                days += [d for d in all_days if d.day == base.day]
    else:
        return []
    if r["bymonth"] and freq in ("DAILY", "WEEKLY", "MONTHLY"):
        days = [d for d in days if d.month in r["bymonth"]]
    if freq == "DAILY" and r["byday"]:
        days = [d for d in days if d.weekday() in [wd for _, wd in r["byday"]]]
    if freq == "DAILY" and r["bymonthday"]:
        days = [d for d in days if d in by_monthday(month_days(d.year, d.month), r["bymonthday"])]
    days = sorted(set(days))
    if r["bysetpos"] and days:
        days = sorted({days[p - 1] if p > 0 else days[p]
                       for p in r["bysetpos"] if 0 < abs(p) <= len(days)})
    return days


def period_days(r: dict) -> int:
    return {"DAILY": 1, "WEEKLY": 7}.get(r["freq"], 0) * r["interval"]


def expand(ev: dict, win_start: datetime, win_end: datetime, display: ZoneInfo):
    """Yield start times of an event that may fall in the window."""
    start = ev["start"]
    if "rrule" not in ev:
        yield start
        for extra in ev["rdates"]:
            yield extra
        return
    r = parse_rrule(ev["rrule"], display)
    if not r["freq"]:
        yield start
        return
    all_day = not isinstance(start, datetime)
    base = start if all_day else start.date()
    tz = None if all_day else start.tzinfo
    clock = None if all_day else start.timetz().replace(tzinfo=None)

    def make(d: date):
        return d if all_day else datetime.combine(d, clock, tzinfo=tz)

    def before_until(occ) -> bool:
        u = r["until"]
        if u is None:
            return True
        if all_day or not isinstance(u, datetime):
            return (occ if all_day else occ.astimezone(display).date()) <= \
                   (u if not isinstance(u, datetime) else u.astimezone(display).date())
        return occ <= u

    # Skip ahead for long-running daily/weekly repeats without a count.
    i = 0
    if r["count"] is None and period_days(r):
        lead = (win_start.date() - base).days - 40
        if lead > 0:
            i = lead // period_days(r)
    # The first start always happens, even if it doesn't fit the rule; it
    # counts toward COUNT only if it fits (as in other calendar programs).
    emitted, loops = 0, 0
    if before_until(start):
        yield start
    while loops < 20000:
        loops += 1
        days = candidates(r, base, i)
        i += 1
        if not days:
            if r["freq"] in ("DAILY", "WEEKLY"):
                continue
            # Months or years without a match (e.g. the 31st) still advance.
            if i > 5000:
                break
            continue
        stop = False
        for d in days:
            if d < base:
                continue
            if d == base:
                emitted += 1  # the first start, already listed
                continue
            occ = make(d)
            if not before_until(occ):
                stop = True
                break
            emitted += 1
            if r["count"] is not None and emitted > r["count"]:
                stop = True
                break
            yield occ
        if stop:
            break
        last = days[-1]
        if (last - win_end.date()).days > 1:
            break
    for extra in ev["rdates"]:
        yield extra


# --------------------------------------------------------------- listing

def as_range(start, ev: dict, display: ZoneInfo):
    """(first day, last day, start dt or None, end dt or None) in display time."""
    if isinstance(start, datetime):
        if "end" in ev and isinstance(ev["end"], datetime):
            length = ev["end"] - ev["start"]
        else:
            length = ev.get("duration", timedelta(0))
        s = start.astimezone(display)
        e = (start + length).astimezone(display)
        last = e.date()
        if e > s and e.time() == datetime.min.time():
            last -= timedelta(days=1)  # ends at midnight
        return s.date(), max(s.date(), last), s, e
    if "end" in ev and not isinstance(ev["end"], datetime):
        length = ev["end"] - ev["start"]
    else:
        length = ev.get("duration", timedelta(days=1))
    days = max(1, length.days)
    return start, start + timedelta(days=days - 1), None, None


def fmt_time(t: datetime) -> str:
    h = t.hour % 12 or 12
    return f"{h}:{t.minute:02d} {'AM' if t.hour < 12 else 'PM'}"


def fmt_day(d: date) -> str:
    return f"{d.strftime('%a %b')} {d.day}"


def clean_notes(text: str) -> str:
    text = text.split("-::~")[0]  # Google Meet boilerplate
    text = re.sub(r"<[^>]+>", " ", text)
    text = re.sub(r"\s+", " ", text).strip()
    return text[:DESC_CHARS] + ("..." if len(text) > DESC_CHARS else "")


def collect(events, display: ZoneInfo, first: date, last: date, search: str = ""):
    win_start = datetime.combine(first, datetime.min.time(), tzinfo=display)
    win_end = datetime.combine(last + timedelta(days=1), datetime.min.time(), tzinfo=display)
    moved = {(ev.get("uid"), key_of(ev["recurrence_id"]))
             for ev in events if "recurrence_id" in ev}
    words = [w for w in re.findall(r"\w+", search.lower()) if len(w) > 1]
    found = []
    for ev in events:
        if ev.get("status") == "CANCELLED":
            continue
        if words:
            hay = " ".join([ev.get("title", ""), ev.get("location", ""),
                            ev.get("notes", "")]).lower()
            if not all(w in hay for w in words):
                continue
        for occ in expand(ev, win_start, win_end, display):
            if "rrule" in ev:
                k = key_of(occ)
                if k in ev["exdates"] or (ev.get("uid"), k) in moved:
                    continue
            d1, d2, s, e = as_range(occ, ev, display)
            if d2 < first or d1 > last:
                continue
            found.append((d1, d2, s, e, ev))
    found.sort(key=lambda x: (x[0], x[2] is not None,
                              x[2] or datetime.min.replace(tzinfo=display)))
    return found


def describe(item) -> str:
    d1, d2, s, e, ev = item
    title = ev.get("title") or "(no title)"
    if s is None:
        when = "All day"
        if d2 > d1:
            when += f" ({fmt_day(d1)} to {fmt_day(d2)})"
    elif d2 > d1:
        when = f"{fmt_day(d1)} {fmt_time(s)} to {fmt_day(d2)} {fmt_time(e)}"
    elif e and e > s:
        when = f"{fmt_time(s)} to {fmt_time(e)}"
    else:
        when = fmt_time(s)
    line = f"{when}: {title}"
    place = re.sub(r"\s+", " ", ev.get("location", ""))[:100]
    if place:
        line += f" at {place}"
    notes = clean_notes(ev.get("notes", ""))
    if notes:
        line += f". Notes: {notes}"
    return line


def resolve_start(word: str, today: date) -> "tuple[date, int | None]":
    """Turn 'tomorrow', 'saturday', 'next week', '2026-12-12' into a date and
    an optional natural length in days."""
    w = (word or "today").strip().lower()
    w = re.sub(r"\s+", " ", w)
    if re.fullmatch(r"\d{4}-\d{2}-\d{2}", w):
        return datetime.strptime(w, "%Y-%m-%d").date(), None
    if w in ("", "today", "now", "tonight"):
        return today, None
    if w == "tomorrow":
        return today + timedelta(days=1), None
    if w == "yesterday":
        return today - timedelta(days=1), None
    if w in ("weekend", "this weekend", "the weekend", "next weekend"):
        sat = today + timedelta(days=(5 - today.weekday()) % 7)
        if today.weekday() == 6:  # Sunday: this weekend is today
            sat = today - timedelta(days=1)
        if w == "next weekend":
            sat += timedelta(days=7)
        return sat, 2
    if w in ("this week", "week"):
        return today, 7 - today.weekday()
    if w == "next week":
        return today + timedelta(days=7 - today.weekday()), 7
    if w in ("this month", "month"):
        nxt = date(today.year + (today.month == 12), today.month % 12 + 1, 1)
        return today, (nxt - today).days
    if w == "next month":
        first = date(today.year + (today.month == 12), today.month % 12 + 1, 1)
        return first, len(month_days(first.year, first.month))
    name = w.replace("this ", "").replace("next ", "").rstrip("s")
    for idx, day in enumerate(DAY_NAMES):
        if name in (day, day[:3]):
            ahead = (idx - today.weekday()) % 7
            if w.startswith("next ") and ahead == 0:
                ahead = 7
            return today + timedelta(days=ahead), None
    raise CalendarError(f"Couldn't understand the date {word!r}. Use YYYY-MM-DD "
                        "or a word like today, tomorrow or saturday.")


def get_calendar(start: str = "", days: "int | None" = None, search: str = "") -> str:
    events, display = parse_calendar(load_text())
    now = datetime.now(display)
    today = now.date()
    search = (search or "").strip()
    first, natural = resolve_start(start, today)
    limit = SEARCH_DAYS if search else MAX_DAYS
    n = days if isinstance(days, int) and days > 0 else (
        natural or (SEARCH_DAYS if search else 1))
    n = min(n, limit)
    last = first + timedelta(days=n - 1)
    found = collect(events, display, first, last, search)

    head = (f"Family calendar, read-only. Times in {display.key}. "
            f"Now: {now.strftime('%A')} {now.strftime('%b')} {today.day}, {today.year}, "
            f"{fmt_time(now)}.")
    span = fmt_day(first) if n == 1 else f"{fmt_day(first)} to {fmt_day(last)}, {last.year}"
    out = [head]
    if search:
        out.append(f"Events matching {search!r} from {span}:")
        if not found:
            out.append("None found.")
        for item in found[:MAX_LINES]:
            out.append(f"{fmt_day(item[0])} {item[0].year}, {describe(item)}")
        if len(found) > MAX_LINES:
            out.append(f"...and {len(found) - MAX_LINES} more.")
        return "\n".join(out)

    out.append(f"Events {span}:")
    shown = 0
    day = first
    while day <= last:
        todays = [it for it in found if it[0] <= day <= it[1]]
        if todays:
            out.append(f"{day.strftime('%A %b')} {day.day}:")
            for it in todays:
                if shown >= MAX_LINES:
                    break
                out.append("  " + describe(it))
                shown += 1
        elif n <= 14:
            out.append(f"{day.strftime('%A %b')} {day.day}: nothing on the calendar.")
        if shown >= MAX_LINES:
            out.append("...more not shown; ask about fewer days.")
            break
        day += timedelta(days=1)
    if not found and n > 14:
        out.append("Nothing on the calendar.")
    return "\n".join(out)


# ---------------------------------------------------------------- MCP server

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
                "serverInfo": {"name": "family-calendar", "version": "1.0"},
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
            start = args.get("start")
            start = start[:40] if isinstance(start, str) else ""
            search = args.get("search")
            search = search[:80] if isinstance(search, str) else ""
            days = args.get("days")
            if isinstance(days, str) and days.strip().isdigit():
                days = int(days)
            days = days if isinstance(days, int) and not isinstance(days, bool) else None
            try:
                text, err = get_calendar(start, days, search), False
            except CalendarError as e:
                text, err = str(e), True
            except Exception:
                text, err = "Couldn't read the family calendar.", True
            send({"jsonrpc": "2.0", "id": mid, "result": {
                "content": [{"type": "text", "text": text}], "isError": err,
            }})
        else:
            send({"jsonrpc": "2.0", "id": mid,
                  "error": {"code": -32601, "message": "Method not found"}})


def main() -> None:
    if "--test" in sys.argv:
        rest = sys.argv[sys.argv.index("--test") + 1:]
        start = rest[0] if rest else ""
        days = int(rest[1]) if len(rest) > 1 and rest[1].isdigit() else None
        search = ""
        if "--search" in sys.argv:
            search = " ".join(sys.argv[sys.argv.index("--search") + 1:])
            start, days = "", None
        try:
            print(get_calendar(start, days, search)[:4000])
        except CalendarError as e:
            sys.exit(str(e))
        return
    serve()


if __name__ == "__main__":
    main()
